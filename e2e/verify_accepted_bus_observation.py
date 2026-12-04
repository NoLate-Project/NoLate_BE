#!/usr/bin/env python3
"""Compare the selected bus forecast to public stop-state intervals without HTTP calls."""
import argparse
import json
from pathlib import Path

from train_arrival_replay import instant


def stop_arrival(records, stop, prediction, *, maximum_late_seconds=150):
    expected = instant(prediction)
    by_source = {}
    for record in records:
        for row in record['matchedVehicleStates']:
            source, received = instant(row['sourceUpdatedAt']), instant(row['receivedAt'])
            if (not -150 <= (source - expected).total_seconds() <= maximum_late_seconds
                    or not 0 <= (received - source).total_seconds() < 45
                    or type(row['order']) is not int or type(row['atStop']) is not bool):
                continue
            point = (row['order'], row['stationId'], row['atStop'])
            if source in by_source and by_source[source] != point:
                return {'result': 'CONFLICTING_PROVIDER_STATES'}
            by_source[source] = point
    timeline = sorted(by_source.items())
    if any(a[1][0] > b[1][0] for a, b in zip(timeline, timeline[1:])):
        return {'result': 'NONMONOTONIC_STOP_ORDER'}
    lower = None
    for source, (order, station, at_stop) in timeline:
        if order < stop['order']:
            lower = source
        elif order > stop['order'] or order == stop['order'] and station == stop['stationId'] and at_stop:
            if lower is None:
                return {'result': 'UPPER_BOUND_ONLY', 'upper': source.isoformat()}
            if (source - lower).total_seconds() > 150:
                return {'result': 'OBSERVATION_GAP_TOO_WIDE'}
            return {'result': 'BOUNDED_PROVIDER_STOP_TRANSITION', 'lower': lower.isoformat(),
                    'upper': source.isoformat(), 'predictedAt': prediction,
                    'observedMinusPredictionSeconds': [(point - expected).total_seconds() for point in (lower, source)]}
    return {'result': 'LOWER_BOUND_ONLY', 'lower': lower.isoformat()} if lower else {'result': 'NO_MATCHED_STOP_STATE'}


def stop_to_stop_comparison(boarding, alighting):
    if any(event['result'] != 'BOUNDED_PROVIDER_STOP_TRANSITION' for event in (boarding, alighting)):
        return None
    lower = max(0, (instant(alighting['lower']) - instant(boarding['upper'])).total_seconds())
    upper = (instant(alighting['upper']) - instant(boarding['lower'])).total_seconds()
    forecast = (instant(alighting['predictedAt']) - instant(boarding['predictedAt'])).total_seconds()
    if upper <= 0 or forecast <= 0:
        return None
    return {'observedStopArrivalGapSeconds': [lower, upper], 'forecastStopArrivalGapSeconds': forecast,
            'observedMinusForecastSeconds': [lower - forecast, upper - forecast]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, required=True)
    args = parser.parse_args()
    root = args.root.resolve(strict=True)
    assert str(root).startswith('/private/tmp/nolate-accepted-bus-observation.')
    plan = json.loads((root / 'plan.json').read_text())
    collection = json.loads((root / 'collection-report.json').read_text())
    assert collection['physicalHttpCalls'] <= collection['maximumHttpCalls'] == plan['maximumHttpCalls']
    positions = root / 'positions.jsonl'
    records = [json.loads(line) for line in positions.read_text().splitlines()] if positions.exists() else []
    assert collection['completedSnapshots'] == len(records)
    late_window = plan.get('observationLateSeconds', {'boarding': 150, 'alighting': 150})
    assert late_window in ({'boarding': 150, 'alighting': 150}, {'boarding': 120, 'alighting': 360})
    boarding = stop_arrival(records, plan['boardingStop'], plan['boardingPredictionAt'],
                            maximum_late_seconds=late_window['boarding'])
    alighting = stop_arrival(records, plan['alightingStop'], plan['alightingPredictionAt'],
                             maximum_late_seconds=late_window['alighting'])
    print(json.dumps({'classification': 'PROVIDER_STOP_STATE_INTERVALS_NOT_PASSENGER_MEASUREMENTS',
                      'collection': collection, 'busNumber': plan['busNumber'], 'routeId': plan['routeId'],
                      'boarding': boarding, 'alighting': alighting,
                      'stopToStopComparison': stop_to_stop_comparison(boarding, alighting),
                      'physicalPassengerTripVerified': False}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()

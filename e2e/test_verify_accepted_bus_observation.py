import unittest

from verify_accepted_bus_observation import stop_arrival, stop_to_stop_comparison


class BusObservationTest(unittest.TestCase):
    expected = '2026-11-30T02:20:30Z'
    stop = {'stationId': '120000421', 'order': 35}

    def sample(self, second, order, station, *, stopped=True, receipt_second=None):
        return {'matchedVehicleStates': [dict(order=order, stationId=station, atStop=stopped,
            sourceUpdatedAt=f'2026-11-30T02:20:{second:02d}Z',
            receivedAt=f'2026-11-30T02:20:{(second if receipt_second is None else receipt_second):02d}Z')]}

    def test_pair_brackets_the_selected_stop(self):
        samples = [self.sample(20, 34, '120000420'), self.sample(43, 35, '120000421')]
        result = stop_arrival(samples, self.stop, self.expected)
        self.assertEqual(result['result'], 'BOUNDED_PROVIDER_STOP_TRANSITION')
        self.assertEqual(result['observedMinusPredictionSeconds'], [-10, 13])

    def test_stop_gap_uses_interval_endpoints_and_requires_both_observations(self):
        result = 'BOUNDED_PROVIDER_STOP_TRANSITION'
        boarding = dict(result=result, lower='2026-11-30T02:20:20Z', upper='2026-11-30T02:20:43Z',
                        predictedAt='2026-11-30T02:20:30Z')
        alighting = dict(result=result, lower='2026-11-30T02:21:00Z', upper='2026-11-30T02:21:25Z',
                         predictedAt='2026-11-30T02:21:10Z')
        self.assertEqual(stop_to_stop_comparison(boarding, alighting), {
            'observedStopArrivalGapSeconds': [17, 65], 'forecastStopArrivalGapSeconds': 40,
            'observedMinusForecastSeconds': [-23, 25],
        })
        self.assertIsNone(stop_to_stop_comparison(boarding, {'result': 'UPPER_BOUND_ONLY'}))
        self.assertIsNone(stop_to_stop_comparison(alighting, boarding))

    def test_expired_states_and_ambiguous_order_do_not_score(self):
        upstream = self.sample(5, 34, '120000420', receipt_second=50)
        target = self.sample(51, 35, '120000421')
        self.assertEqual(stop_arrival([upstream, target], self.stop, self.expected)['result'], 'UPPER_BOUND_ONLY')
        backward = self.sample(56, 34, '120000420')
        self.assertEqual(stop_arrival([target, backward], self.stop, self.expected)['result'], 'NONMONOTONIC_STOP_ORDER')

    def test_a_late_same_bus_arrival_is_scored_without_using_another_lap(self):
        upstream = self.sample(5, 34, '120000420')
        target = self.sample(25, 35, '120000421')
        for timestamp in ('sourceUpdatedAt', 'receivedAt'):
            upstream['matchedVehicleStates'][0][timestamp] = '2026-11-30T02:24:05Z'
            target['matchedVehicleStates'][0][timestamp] = '2026-11-30T02:25:25Z'
        result = stop_arrival([upstream, target], self.stop, self.expected, maximum_late_seconds=360)
        self.assertEqual(result['observedMinusPredictionSeconds'], [215, 295])
        for timestamp in ('sourceUpdatedAt', 'receivedAt'):
            target['matchedVehicleStates'][0][timestamp] = '2026-11-30T02:27:30Z'
        self.assertEqual(stop_arrival([upstream, target], self.stop, self.expected,
                                     maximum_late_seconds=360)['result'], 'LOWER_BOUND_ONLY')

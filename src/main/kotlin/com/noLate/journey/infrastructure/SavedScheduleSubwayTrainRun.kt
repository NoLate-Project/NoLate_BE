package com.noLate.journey.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.JsonNode
import com.noLate.eta.domain.TransitLegTimetable
import com.noLate.eta.domain.SeoulSubwayLine
import com.noLate.eta.domain.TransitServiceClass
import com.noLate.eta.application.port.TransitTimetableProvider
import com.noLate.eta.application.port.TransitTimetableQuery
import com.noLate.eta.infrastructure.seoul.SeoulTimetableServiceDay
import com.noLate.journey.application.JourneyRouteSnapshot
import com.noLate.journey.application.JourneySubwaySavedLegEvidence
import com.noLate.journey.application.SavedSubwayOfficialPathComparison
import com.noLate.schedule.application.service.ScheduleDepartureEtaService
import com.noLate.transit.infrastructure.SeoulMetroTrainRun
import com.noLate.transit.infrastructure.SeoulMetroTrainRunClient
import java.time.Instant
import java.time.DayOfWeek

/** Look up the train named by the same personal schedule that the app opened. */
internal class SavedScheduleSubwayTrainRun(
    private val statuses: ScheduleDepartureEtaService,
    private val day: SeoulTimetableServiceDay,
    private val client: SeoulMetroTrainRunClient,
    private val mapper: ObjectMapper,
) {
    fun resolve(route: JourneyRouteSnapshot, index: Int, now: Instant): SeoulMetroTrainRun? {
        val owner = route.owner ?: return null
        val status = statuses.getDepartureStatus(owner.memberId, owner.scheduleId)
        if (status.routeChanged || status.plannedJourneyTimingFailureReason != null) return null
        val current = status.plannedJourneyArrivalPrediction?.effectiveTransitRoute ?: status.effectiveTransitRoute
            ?: status.futureTimetablePrediction
        val saved = mapper.readTree(route.legsJson).path(index)
        val ride = if (current == null) {
            // A newly saved preview can name a candidate before the worker has reported.
            // Its client fields are only lookup hints. The complete official run must match.
            if (status.originReplanDiagnostic != null) return null
            val steps = mapper.readTree(route.json).path("routeInfo").path("steps")
            if (!steps.isArray) return null
            val movement = steps.filter { it.path("type").asText() !in setOf("ORIGIN", "DESTINATION") }.getOrNull(index)
            if (movement?.path("type")?.asText() != "SUBWAY" || movement.path("title") != saved.path("startName")) return null
            val hint = movement.path("scheduledRide").takeIf(JsonNode::isObject) ?: return null
            runCatching { mapper.treeToValue(hint, TransitLegTimetable::class.java) }.getOrNull() ?: return null
        } else {
            // A replacement train with only a live vehicle ID has no matching published run yet.
            val segment = current.segments.singleOrNull { it.sequence == index } ?: return null
            val timing = segment.rideTiming ?: return null
            val selected = timing.selectedTrainNumber()
            if ((selected != timing.timetable.trainNumber && selected != timing.timetable.realtimeTrainNumber) ||
                current.provider != "odsay" || segment.fromName != saved.path("startName").asText() ||
                segment.toName != saved.path("endName").asText()) return null
            timing.timetable
        }
        return lookup(ride, now)
    }

    fun resolveStationOrder(route: JourneyRouteSnapshot, index: Int, now: Instant, timetable: TransitTimetableProvider): SeoulMetroTrainRun? {
        if (route.owner == null) return null
        val raw = JourneySubwaySavedLegEvidence.resolve(route, index).evidence ?: return null
        val leg = mapper.readTree(route.legsJson).path(index)
        val name = SavedSubwayOfficialPathComparison.canonicalLine(raw.routingLine, leg.path("lineName").asText())
        val line = SeoulSubwayLine.entries.singleOrNull { it.displayName == name } ?: return null
        val service = TransitServiceClass.entries.singleOrNull { it.name == leg.path("serviceClass").asText() }
            ?.takeUnless { it == TransitServiceClass.UNKNOWN } ?: return null
        val stops = leg.path("passStops").map { it.path("name").asText() }
        if (stops.size != raw.stations.size || stops.size < 2 || stops.any { it.isBlank() } ||
            stops.first() != leg.path("startName").asText() || stops.last() != leg.path("endName").asText()) return null
        val direction = seoulTimetableDirection(line, raw.routingWayCode.toIntOrNull())
        val query = TransitTimetableQuery(line, stops.first(), stops.last(), stops[1], service, now, direction)
        val ride = timetable.findRides(query).minByOrNull { it.boardingAt } ?: return null
        return lookup(ride, now)
    }

    private fun lookup(ride: TransitLegTimetable, now: Instant): SeoulMetroTrainRun? {
        if (!ride.isObservableServiceDay(ride.boardingAt, now)) return null
        val week = when (day.weekTag(ride.serviceDate)) {
            "1" -> "평일"
            "2" -> "주말"
            // The train-run endpoint documents 주말, but no holiday-only schedule label.
            "3" -> if (ride.serviceDate.dayOfWeek == DayOfWeek.SUNDAY) "주말" else return null
            else -> return null
        }
        return client.lookup(ride, week)
    }
}

/** On Line 2 only the timetable's sequence of stops can establish the Seoul direction. */
internal fun seoulTimetableDirection(line: SeoulSubwayLine?, savedWayCode: Int?): String? =
    if (line == SeoulSubwayLine.LINE_2) null else when (savedWayCode) {
        1 -> "UP"
        2 -> "DOWN"
        else -> null
    }

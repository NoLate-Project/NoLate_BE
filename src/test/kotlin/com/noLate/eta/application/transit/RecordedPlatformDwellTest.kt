package com.noLate.eta.application.transit

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.eta.application.port.TransitTimetableProvider
import com.noLate.eta.application.port.TransitTimetableQuery
import com.noLate.eta.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant

class RecordedPlatformDwellTest {
    private val mapper = jacksonObjectMapper().findAndRegisterModules()
    private val capture = requireNotNull(javaClass.getResourceAsStream("/eta/nowon-platform-dwell-20261203.json")).use(mapper::readTree)
    private val segments = capture["route"]["segments"]
    private val trains = segments.filter { it["kind"].asText() == "SUBWAY" }
        .map { mapper.treeToValue(it["rideTiming"]["timetable"], TransitLegTimetable::class.java) }
    private val evaluated = Instant.parse(capture["evaluatedAt"].asText())
    private val departure = Instant.parse(capture["route"]["departureAt"].asText())
    private val target = Instant.parse(capture["target"].asText())
    private val walks = segments.filter { it["kind"].asText() == "WALK" }.map { it["durationSeconds"].asLong() }
    private val provider = object : TransitTimetableProvider {
        override fun findRides(query: TransitTimetableQuery) = trains.filter { it.line == query.line && it.boardingAt >= query.notBefore }
    }
    private val enricher = TransitJourneyTimetableEnricher(listOf(provider))
    private fun walk(index: Int, seconds: Long) =
        TransitJourneyLeg(index, TransitLegMode.WALK, ((seconds + 59) / 60).toInt(), durationSeconds = seconds)
    private fun ride(index: Int, train: TransitLegTimetable, from: String, to: String) =
        TransitJourneyLeg(index, TransitLegMode.SUBWAY, 1, from = TransitStop(name = from), to = TransitStop(name = to),
            line = TransitLine(name = train.line.displayName, serviceClass = train.serviceClass, seoulSubwayLine = train.line),
            directionCode = train.directionCode)
    private val journey = TransitJourney(provider = "odsay", requestedDepartureAt = departure, departureAt = departure,
        arrivalAt = target, totalMinutes = 79, fetchedAt = evaluated, legs = listOf(walk(0, walks[0]),
            ride(1, trains[0], "노원", "사당"), walk(2, walks[1]), ride(3, trains[1], "사당", "신림"), walk(4, walks[2])))

    @Test
    fun `fixed departure rejects a timetable when the boarding margin ends during the first station dwell`() {
        assertNull(enricher.planDepartingAt(journey, departure, evaluated, 180)?.rides?.firstOrNull()?.trainNumber)
        val boundary = requireNotNull(trains.first().boardingStationArrivalAt).minusSeconds(walks.first() + 60)
        assertEquals("4195", enricher.planDepartingAt(journey, boundary, evaluated, 180)?.rides?.first()?.trainNumber)
    }

    @Test
    fun `arrival by preserves both train clocks and puts the boarding margin before the first platform arrival`() {
        val plan = requireNotNull(enricher.planArrivalBy(journey, target, evaluated, 180))
        assertEquals(Instant.parse("2026-12-03T12:13:43Z"), plan.departureAt)
        assertEquals(Instant.parse("2026-12-03T13:20:13Z"), plan.arrivalAt)
        assertEquals(listOf("4195", "2470"), plan.rides.map { it.trainNumber })
    }
}

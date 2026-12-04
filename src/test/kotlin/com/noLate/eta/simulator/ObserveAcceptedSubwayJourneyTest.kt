package com.noLate.eta.simulator

import com.noLate.eta.domain.SeoulSubwayLine
import com.noLate.eta.domain.SeoulSubwayServiceDay
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ObserveAcceptedSubwayJourneyTest {
    @Test
    fun `allows train 2200's recorded delay within the same 24 read budget`() {
        val finalPrediction = Instant.parse("2026-11-20T02:58:30Z")
        val windows = listOf(
            window(SeoulSubwayLine.LINE_4, "BOARDING", "2026-11-20T01:57:00Z"),
            window(SeoulSubwayLine.LINE_4, "ALIGHTING", "2026-11-20T02:45:00Z"),
            window(SeoulSubwayLine.LINE_2, "BOARDING", "2026-11-20T02:51:00Z"),
            window(SeoulSubwayLine.LINE_2, "ALIGHTING", finalPrediction.toString()),
        )

        val plan = ObserveAcceptedSubwayJourney.positionReadPlan(windows, Instant.parse("2026-11-20T01:54:00Z"))
        assertTrue(plan.size <= 24)
        assertEquals(plan.distinct().sortedBy { it.first }, plan)
        assertTrue(Instant.parse("2026-11-20T03:03:00Z") to SeoulSubwayLine.LINE_2 in plan)
        assertTrue(Instant.parse("2026-11-20T03:05:00Z") to SeoulSubwayLine.LINE_2 in plan)
        assertTrue(windows.all { event -> plan.any { (at, line) -> line == event.line && at < event.predictedAt && at >= event.from } })
    }

    @Test
    fun `shares nearby same line reads and skips slots before collection begins`() {
        val windows = listOf(
            window(SeoulSubwayLine.LINE_4, "BOARDING", "2026-11-30T01:31:00Z"),
            window(SeoulSubwayLine.LINE_4, "ALIGHTING", "2026-11-30T01:32:00Z"),
            window(SeoulSubwayLine.LINE_2, "BOARDING", "2026-11-30T01:35:00Z"),
            window(SeoulSubwayLine.LINE_2, "ALIGHTING", "2026-11-30T01:39:00Z"),
        )
        val now = Instant.parse("2026-11-30T01:30:59Z")
        val plan = ObserveAcceptedSubwayJourney.positionReadPlan(windows, now)
        assertTrue(plan.all { (at, _) -> at > now && at <= now.plusSeconds(90 * 60L) })
        assertEquals(1, plan.count { it == Instant.parse("2026-11-30T01:32:00Z") to SeoulSubwayLine.LINE_4 })
        assertTrue(plan.size <= 24)
    }

    @Test
    fun `continues after Seoul midnight but stops before the next service day begins`() {
        val midnight = window(SeoulSubwayLine.LINE_2, "ALIGHTING", "2026-11-30T14:58:00Z")
        val midnightReads = ObserveAcceptedSubwayJourney.positionReadPlan(listOf(midnight), Instant.parse("2026-11-30T14:55:00Z"))
        assertTrue(midnightReads.any { it.first >= Instant.parse("2026-11-30T15:00:00Z") })

        val lastTrain = window(SeoulSubwayLine.LINE_2, "ALIGHTING", "2026-11-30T17:58:00Z")
        val lastReads = ObserveAcceptedSubwayJourney.positionReadPlan(listOf(lastTrain), Instant.parse("2026-11-30T17:55:00Z"))
        assertTrue(lastReads.isNotEmpty() && lastReads.all { it.first < Instant.parse("2026-11-30T18:00:00Z") })
    }

    private fun window(line: SeoulSubwayLine, event: String, value: String): ObserveAcceptedSubwayJourney.Window {
        val at = Instant.parse(value)
        return ObserveAcceptedSubwayJourney.Window(event, line, listOf("2200"), "UP", "LOCAL", "종착역", "대상역",
            SeoulSubwayServiceDay.dateAt(at), at, at, at.minusSeconds(60), at.plusSeconds(if (event == "BOARDING") 120 else 480))
    }
}

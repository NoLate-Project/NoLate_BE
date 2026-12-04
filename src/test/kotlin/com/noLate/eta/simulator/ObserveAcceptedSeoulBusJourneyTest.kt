package com.noLate.eta.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class ObserveAcceptedSeoulBusJourneyTest {
    @Test
    fun `승하차 주변을 확인하고 기존 상한 안에서 늦은 하차를 여섯 분까지 관측한다`() {
        val boarding = Instant.parse("2026-11-30T04:40:00Z")
        val alighting = boarding.plusSeconds(600)
        val plan = ObserveAcceptedSeoulBusJourney.positionReadPlan(boarding, alighting, boarding.minusSeconds(180))

        assertEquals(20, plan.size + 1) // 노선 카탈로그 한 회 포함
        assertTrue(listOf(boarding, alighting).all { target ->
            target.minusSeconds(10) in plan && target.plusSeconds(15) in plan
        })
        assertEquals(alighting.plusSeconds(360), plan.last())
    }

    @Test
    fun `이미 지난 시각과 같은 날짜가 아닌 위치 조회를 제외한다`() {
        val boarding = Instant.parse("2026-11-30T14:57:30Z")
        val alighting = Instant.parse("2026-11-30T14:59:30Z")
        val now = boarding.plusSeconds(25)
        val midnight = Instant.parse("2026-11-30T15:00:00Z")
        val plan = ObserveAcceptedSeoulBusJourney.positionReadPlan(boarding, alighting, now)

        assertTrue(plan.isNotEmpty())
        assertTrue(plan.all { it > now && it < midnight })
        assertEquals(plan.distinct().sorted(), plan)
    }
}

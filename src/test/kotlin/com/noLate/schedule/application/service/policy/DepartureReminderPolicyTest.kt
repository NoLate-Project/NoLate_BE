package com.noLate.schedule.application.service.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

class DepartureReminderPolicyTest {
    private val recommendedDepartureAt = Instant.parse("2026-06-12T02:00:00Z")
    private val scheduleAt = Instant.parse("2026-06-12T03:00:00Z")
    private val policy = DepartureReminderPolicy()
    private val checkAt = recommendedDepartureAt.minusSeconds(300)

    @Test
    fun `조회 시각은 조용히 지나가고 지도 확인과 출발은 한 번씩 안내한다`() {
        for (lead in listOf(60L, 30L, 15L, 10L)) {
            val now = recommendedDepartureAt.minusSeconds(lead * 60)
            assertEquals(DepartureReminderDecision.NONE, decide(now))
            assertEquals(checkAt, policy.nextReminderBoundary(now, recommendedDepartureAt, scheduleAt, null, null, null))
        }
        assertEquals(DepartureReminderDecision.NONE, decide(checkAt.minusSeconds(1)))
        assertEquals(DepartureReminderDecision.ADVANCE_NOTICE, decide(checkAt))
        for (now in listOf(checkAt, checkAt.plusSeconds(60), recommendedDepartureAt.minusSeconds(1))) {
            assertEquals(DepartureReminderDecision.NONE, decide(now, lastNotifiedDepartureAt = recommendedDepartureAt,
                lastReminderBoundaryAt = checkAt))
            assertEquals(recommendedDepartureAt, policy.nextReminderBoundary(
                now, recommendedDepartureAt, scheduleAt, recommendedDepartureAt, null, null, checkAt))
        }
        assertEquals(DepartureReminderDecision.DEPART_NOW, decide(recommendedDepartureAt,
            lastNotifiedDepartureAt = recommendedDepartureAt, lastReminderBoundaryAt = checkAt))
        assertEquals(DepartureReminderDecision.DEPART_NOW, decide(recommendedDepartureAt.plusSeconds(1)))
    }

    @Test
    fun `이전 15분과 10분 전 준비 알림이 있어도 5분 전 확인을 건너뛰지 않는다`() {
        for (lead in listOf(15L, 10L)) {
            val old = recommendedDepartureAt.minusSeconds(lead * 60)
            assertEquals(checkAt, policy.nextReminderBoundary(
                old, recommendedDepartureAt, scheduleAt, recommendedDepartureAt, null, null, old))
            assertEquals(DepartureReminderDecision.ADVANCE_NOTICE, decide(checkAt,
                lastNotifiedDepartureAt = recommendedDepartureAt, lastReminderBoundaryAt = old))
        }
    }

    @Test
    fun `재조회가 출발을 앞당기면 실제로 남은 시간을 알린다`() {
        val now = recommendedDepartureAt.minusSeconds(121)
        assertEquals(DepartureReminderDecision.ADVANCE_NOTICE, decide(now))
        assertEquals("출발 3분 전이에요", TrafficChangePolicy().mapCheckReminder(now, recommendedDepartureAt).title)
        assertEquals("곧 출발할 시간이에요", TrafficChangePolicy().mapCheckReminder(
            recommendedDepartureAt.minusSeconds(30), recommendedDepartureAt).title)
    }

    @Test
    fun `출발 시각을 이미 알린 일정은 출발 후나 약속 직전에 다시 묻지 않는다`() {
        for (minute in listOf(3L, 7L, 57L, 59L, 60L)) {
            val now = recommendedDepartureAt.plus(minute, ChronoUnit.MINUTES)
            assertEquals(DepartureReminderDecision.NONE, decide(now, departureNoticeSentAt = recommendedDepartureAt))
            assertEquals(null, policy.nextReminderBoundary(
                now, recommendedDepartureAt, scheduleAt, recommendedDepartureAt, recommendedDepartureAt, null,
            ))
        }
        assertEquals(DepartureReminderDecision.NONE, decide(now = scheduleAt))
    }

    @Test
    fun `출발 알림을 직접 미루면 선택한 시각에만 다시 알린다`() {
        val snooze = recommendedDepartureAt.plus(5, ChronoUnit.MINUTES)
        assertEquals(snooze, policy.nextReminderBoundary(
            recommendedDepartureAt, recommendedDepartureAt, scheduleAt, recommendedDepartureAt, recommendedDepartureAt,
            snooze,
        ))
        assertEquals(DepartureReminderDecision.NONE, decide(snooze.minusSeconds(1),
            departureNoticeSentAt = recommendedDepartureAt, snoozedUntil = snooze))
        assertEquals(DepartureReminderDecision.SNOOZE, decide(snooze,
            departureNoticeSentAt = recommendedDepartureAt, snoozedUntil = snooze))
    }

    private fun decide(
        now: Instant,
        recommendedDepartureAt: Instant = this.recommendedDepartureAt,
        scheduleAt: Instant = this.scheduleAt,
        lastNotifiedDepartureAt: Instant? = null,
        lastReminderBoundaryAt: Instant? = null,
        departureNoticeSentAt: Instant? = null,
        snoozedUntil: Instant? = null,
    ): DepartureReminderDecision =
        policy.decide(
            now = now,
            recommendedDepartureAt = recommendedDepartureAt,
            scheduleAt = scheduleAt,
            lastNotifiedDepartureAt = lastNotifiedDepartureAt,
            lastReminderBoundaryAt = lastReminderBoundaryAt,
            departureNoticeSentAt = departureNoticeSentAt,
            snoozedUntil = snoozedUntil,
        )
}

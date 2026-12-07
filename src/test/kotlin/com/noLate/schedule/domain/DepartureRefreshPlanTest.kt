package com.noLate.schedule.domain

import com.noLate.subscription.domain.SubscriptionPlan
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant

class DepartureRefreshPlanTest {
    private val departure = Instant.parse("2026-12-14T04:10:00Z")
    private fun before(minutes: Int) = departure.minusSeconds(minutes * 60L)
    private fun job(stage: Int) = SchedulePushJob.create(1, 2, departure.plusSeconds(3000), departure, before(60), 10)
        .apply { configureDepartureRefresh(stage) }

    @Test
    fun `registration skips elapsed windows and the server plan controls car checks`() {
        fun first(mode: ScheduleTravelMode, plan: SubscriptionPlan, lead: Int) =
            DepartureRefreshPlan.first(mode, plan, departure, before(lead))
        for (plan in SubscriptionPlan.entries) {
            assertEquals(15, first(ScheduleTravelMode.TRANSIT, plan, 60))
            assertEquals(0, first(ScheduleTravelMode.TRANSIT, plan, 15))
        }
        assertEquals(0, first(ScheduleTravelMode.CAR, SubscriptionPlan.FREE, 120))
        for ((lead, stage) in listOf(90 to 60, 60 to 30, 29 to 10, 9 to 0))
            assertEquals(stage, first(ScheduleTravelMode.CAR, SubscriptionPlan.PREMIUM, lead))
    }

    @Test
    fun `retries and reminders cannot spend an already claimed lookup`() {
        val job = job(60)
        for ((lead, due) in listOf(60 to true, 60 to false, 59 to false, 30 to true, 15 to false, 10 to true, 5 to false, 0 to false)) {
            job.startProcessing("worker", before(lead), premium = true)
            assertEquals(due, job.departureRefreshReserved, "lead $lead")
        }
        assertNull(job.pendingRefreshAt())
    }

    @Test
    fun `late claims coalesce and subscription expiry prevents additional checks`() {
        val job = job(60)
        job.startProcessing("late", before(25), premium = true)
        assertTrue(job.departureRefreshReserved)
        assertEquals(before(10), job.pendingRefreshAt())
        job.startProcessing("expired", before(10), premium = false)
        assertFalse(job.departureRefreshReserved)
        assertNull(job.pendingRefreshAt())
        val transit = job(15)
        transit.startProcessing("worker", before(15))
        assertTrue(transit.departureRefreshReserved)
        transit.startProcessing("retry", before(14))
        assertFalse(transit.departureRefreshReserved)
    }
}

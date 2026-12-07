package com.noLate.schedule.application.service

import com.noLate.schedule.application.service.policy.DepartureReminderDecision
import com.noLate.schedule.application.service.policy.TrafficChangePolicy
import com.noLate.schedule.domain.DepartureAlarmOccurrence
import com.noLate.schedule.domain.DepartureAlarmPlan
import com.noLate.schedule.domain.departureAlarmActionEventKey
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The map check is a standard push in both modes. Only departure may ring on the device. */
@Component
class DepartureAlarmPlanFactory(
    private val trafficChangePolicy: TrafficChangePolicy = TrafficChangePolicy(),
) {
    fun create(
        memberId: Long,
        scheduleId: Long,
        recommendedDepartureAt: Instant,
        scheduleTitle: String?,
    ): DepartureAlarmPlan {
        val canonicalDepartureAt = recommendedDepartureAt.truncatedTo(ChronoUnit.MILLIS)
        val message = trafficChangePolicy.createCanonicalDepartureReminderMessage(
            scheduleTitle = scheduleTitle.orEmpty(),
            recommendedDepartureAt = canonicalDepartureAt,
            decision = DepartureReminderDecision.DEPART_NOW,
            minutesBeforeDeparture = 0,
        )
        val departure = DepartureAlarmOccurrence(
            occurrenceId = "M0",
            triggerAt = canonicalDepartureAt.toString(),
            title = message.title.take(100),
            body = message.body.take(500),
            decision = DepartureReminderDecision.DEPART_NOW.name,
            minutesBeforeDeparture = 0,
            actionEventKey = departureAlarmActionEventKey(memberId, scheduleId, "M0", canonicalDepartureAt),
        )
        return DepartureAlarmPlan(listOf(departure))
    }
}

package com.noLate.notification.application.service

import com.noLate.schedule.domain.DepartureAlarmOccurrence
import com.noLate.schedule.domain.DepartureAlarmPlan
import com.noLate.schedule.domain.departureAlarmActionEventKey
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Old devices can still upload the four original receipts after an update. */
internal fun legacyDepartureAlarmPlan(
    memberId: Long,
    scheduleId: Long,
    recommendedDepartureAt: Instant,
    scheduleTitle: String?,
): DepartureAlarmPlan {
    val departure = recommendedDepartureAt.truncatedTo(ChronoUnit.MILLIS)
    return DepartureAlarmPlan(listOf(15, 10, 5, 0).map { minutes ->
        val trigger = departure.minusSeconds(minutes * 60L)
        val id = "M$minutes"
        DepartureAlarmOccurrence(
            id, trigger.toString(), if (minutes == 0) "지금 출발하세요" else "출발 준비하세요",
            scheduleTitle ?: "일정", if (minutes == 0) "DEPART_NOW" else "ADVANCE_NOTICE", minutes,
            departureAlarmActionEventKey(memberId, scheduleId, id, trigger),
        )
    })
}

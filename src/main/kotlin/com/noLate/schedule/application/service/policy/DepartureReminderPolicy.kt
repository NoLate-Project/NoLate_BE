package com.noLate.schedule.application.service.policy

import com.noLate.schedule.domain.ScheduleDepartureReminderStage
import org.springframework.stereotype.Component
import java.time.Instant

/** Travel provider refreshes run independently of the single pre-departure map push. */
internal const val MAP_CHECK_MINUTES = 5

internal fun mapCheckAt(departureAt: Instant): Instant = departureAt.minusSeconds(MAP_CHECK_MINUTES * 60L)

@Component
class DepartureReminderPolicy {

    fun decide(
        now: Instant,
        recommendedDepartureAt: Instant,
        scheduleAt: Instant = Instant.MAX,
        lastNotifiedDepartureAt: Instant? = null,
        lastReminderBoundaryAt: Instant? = null,
        departureNoticeSentAt: Instant? = null,
        snoozedUntil: Instant? = null,
    ): DepartureReminderDecision {
        if (!now.isBefore(scheduleAt)) return DepartureReminderDecision.NONE
        if (snoozedUntil != null && !now.isBefore(snoozedUntil)) return DepartureReminderDecision.SNOOZE
        if (departureNoticeSentAt != null) return DepartureReminderDecision.NONE
        if (!now.isBefore(recommendedDepartureAt)) return DepartureReminderDecision.DEPART_NOW

        val reminderBoundaryAt = mapCheckAt(recommendedDepartureAt)
        if (now < reminderBoundaryAt) return DepartureReminderDecision.NONE
        val sameDeparture = lastNotifiedDepartureAt == recommendedDepartureAt
        val currentBoundaryAlreadyNotified = sameDeparture &&
            lastReminderBoundaryAt?.let { !it.isBefore(reminderBoundaryAt) } == true

        return if (!currentBoundaryAlreadyNotified) {
            DepartureReminderDecision.ADVANCE_NOTICE
        } else {
            DepartureReminderDecision.NONE
        }
    }

    fun nextReminderBoundary(
        now: Instant,
        recommendedDepartureAt: Instant,
        scheduleAt: Instant,
        lastNotifiedDepartureAt: Instant?,
        departureNoticeSentAt: Instant?,
        snoozedUntil: Instant?,
        lastReminderBoundaryAt: Instant? = null,
    ): Instant? {
        if (!now.isBefore(scheduleAt)) {
            return null
        }

        val candidates = mutableListOf<Instant>()

        snoozedUntil
            ?.takeIf { it.isAfter(now) && it.isBefore(scheduleAt) }
            ?.let(candidates::add)

        if (departureNoticeSentAt == null) {
            val alertAt = mapCheckAt(recommendedDepartureAt)
            // An earlier app version may have sent a 15- or 10-minute preparation notice.
            val currentDepartureAlreadyNotified = lastNotifiedDepartureAt == recommendedDepartureAt &&
                lastReminderBoundaryAt?.let { it >= alertAt } == true

            if (!currentDepartureAlreadyNotified && alertAt.isAfter(now) && alertAt.isBefore(scheduleAt)) {
                candidates += alertAt
            }
            if (recommendedDepartureAt.isAfter(now) && recommendedDepartureAt.isBefore(scheduleAt)) {
                candidates += recommendedDepartureAt
            }
        }

        return candidates.minOrNull()
    }
}

enum class DepartureReminderDecision {
    NONE,
    ADVANCE_NOTICE,
    DEPART_NOW,
    SNOOZE;

    val stage: ScheduleDepartureReminderStage?
        get() = if (this == DEPART_NOW) ScheduleDepartureReminderStage.DEPART_NOW else null

    val departNowAction: Boolean
        get() = this == DEPART_NOW || this == SNOOZE
}

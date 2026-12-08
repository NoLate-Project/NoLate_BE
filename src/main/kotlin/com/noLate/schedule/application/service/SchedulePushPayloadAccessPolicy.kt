package com.noLate.schedule.application.service

import com.noLate.schedule.domain.DEPARTURE_ALARM_SYNC_PAYLOAD_TYPE

/**
 * Schedule-bound notification payloads use the same access rule at dispatch and cleanup time.
 *
 * Personal reminders are bound to the recipient's own job. Nudges, participant events and
 * untyped legacy payloads still require travel collaboration.
 */
internal object SchedulePushPayloadAccessPolicy {
    const val SCHEDULE_PUSH_PAYLOAD_TYPE = "SCHEDULE_PUSH"

    private val viewSafePayloadTypes = setOf(
        "SCHEDULE_SHARE_RECEIVED",
        "SCHEDULE_DETAIL",
    )

    private val personalPayloadTypes = setOf(
        SCHEDULE_PUSH_PAYLOAD_TYPE, "SCHEDULE_DEPARTURE_REMINDER", "SCHEDULE_TRAFFIC",
    )

    fun canDispatch(
        access: ScheduleAccessDecision,
        payloadType: String?,
    ): Boolean =
        access.canView &&
            (payloadType in viewSafePayloadTypes || access.travelEnabled ||
                (access.personalTravelEnabled && payloadType in personalPayloadTypes))

    fun shouldDelete(
        access: ScheduleAccessDecision,
        payloadType: String?,
    ): Boolean =
        payloadType != DEPARTURE_ALARM_SYNC_PAYLOAD_TYPE &&
            !canDispatch(access, payloadType)
}

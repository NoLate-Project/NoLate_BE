package com.noLate.schedule.application.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.schedule.domain.*
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleStartReminderRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Service
class ScheduleStartReminderService(
    private val settings: ScheduleStartReminderRepository,
    private val schedules: ScheduleRepository,
    private val access: ScheduleAccessPolicy,
    private val travel: ScheduleTravelPlanService,
    private val mapper: ObjectMapper,
    private val clock: Clock = Clock.systemUTC(),
    private val events: org.springframework.context.ApplicationEventPublisher = org.springframework.context.ApplicationEventPublisher { _ -> },
) {
    /** Caller holds the member -> schedule mutation fence. Omitted old-client fields are no-ops. */
    fun save(memberId: Long, scheduleId: Long, command: ScheduleStartReminderDto?) {
        if (command == null) return
        if (command.leadMinutes !in LEADS) throw BusinessException(ErrorCode.INVALID_INPUT, "Invalid reminder leadMinutes")
        val row = settings.findByScheduleIdAndMemberId(scheduleId, memberId)
            ?: ScheduleStartReminder(scheduleId = scheduleId, memberId = memberId)
        row.enabled = command.enabled
        row.leadMinutes = command.leadMinutes
        row.updatedAt = Instant.now(clock)
        settings.saveAndFlush(row)
        events.publishEvent(com.noLate.schedule.application.cache.ScheduleCalendarCacheInvalidationEvent(
            memberIds = setOf(memberId), reason = "start-reminder-updated"))
    }

    fun attach(memberId: Long, dto: ScheduleDto): ScheduleDto {
        val id = dto.id ?: return dto
        return dto.copy(startReminder = evaluate(dto, settings.findByScheduleIdAndMemberId(id, memberId), Instant.now(clock)))
    }

    fun attachAll(memberId: Long, values: List<ScheduleDto>): List<ScheduleDto> {
        if (values.isEmpty()) return values
        val rows = settings.findAllByMemberId(memberId).associateBy { it.scheduleId }
        val now = Instant.now(clock)
        return values.map { it.copy(startReminder = evaluate(it, rows[it.id], now)) }
    }

    fun lockVisible(memberId: Long, scheduleId: Long) {
        val schedule = schedules.findAllActiveByIdsForUpdate(listOf(scheduleId)).singleOrNull()
            ?: throw BusinessException(ErrorCode.SCHEDULE_NOT_FOUND)
        if (!access.resolve(memberId, schedule).canView) throw BusinessException(ErrorCode.SCHEDULE_NOT_FOUND)
    }

    @Transactional(readOnly = true)
    fun snapshot(memberId: Long): ScheduleStartReminderSnapshot {
        val rows = settings.findAllByMemberId(memberId).associateBy { it.scheduleId }
        val entities = schedules.findAllById(rows.keys).filter { !it.deleted }
        val decisions = access.resolveAll(memberId, entities)
        val plans = travel.loadMyPlans(memberId, entities.mapNotNull { it.id })
        val now = Instant.now(clock)
        return ScheduleStartReminderSnapshot(memberId = memberId, items = entities.mapNotNull { schedule ->
            val id = schedule.id!!
            val decision = decisions[id] ?: return@mapNotNull null
            if (!decision.canView) return@mapNotNull null
            val dto = travel.personalizeScheduleDto(memberId, schedule, schedule.toDto(mapper), plans[id], decision)
            // Expired preferences remain on the server, but do not consume device cache/capacity.
            if (!schedule.startAt.isAfter(now)) return@mapNotNull null
            ScheduleStartReminderEntry(id, dto.title, dto.startAt, evaluate(dto, rows[id], now))
        })
    }

    companion object {
        val LEADS = setOf(0, 5, 10, 30, 60, 1440)

        /** Route presence is independent of whether departure notifications are enabled. */
        internal fun hasSavedRoute(dto: ScheduleDto): Boolean {
            fun coordinate(place: SchedulePlaceDto?): Boolean = place?.lat?.let { it in -90.0..90.0 } == true &&
                place.lng?.let { it in -180.0..180.0 } == true
            // Older owner plans predate route JSON. Complete personal travel inputs still drive
            // departure jobs, so enabling a general reminder must not create a second alarm.
            val route = dto.route ?: return (dto.travelMinutes ?: 0) > 0 && dto.travelMode != null &&
                coordinate(dto.origin) && coordinate(dto.destination)
            if (route.path("departureAlarmOnly").asBoolean(false)) {
                return coordinate(dto.origin) && coordinate(dto.destination)
            }
            // Saved paths have a positive duration; metadata-only ticket envelopes do not.
            return (dto.travelMinutes ?: 0) > 0 && !route.isNull &&
                !(route.has("importedTicket") && route.size() == 1)
        }

        internal fun evaluate(dto: ScheduleDto, setting: ScheduleStartReminder?, now: Instant): ScheduleStartReminderDto {
            val enabled = setting?.enabled == true
            val lead = setting?.leadMinutes ?: 10
            val trigger = Instant.parse(dto.startAt).minusSeconds(lead * 60L)
            val reason = when {
                !enabled -> "DISABLED"
                dto.allDay == true -> "ALL_DAY"
                hasSavedRoute(dto) -> "HAS_ROUTE"
                !trigger.isAfter(now) -> "EXPIRED"
                else -> null
            }
            return ScheduleStartReminderDto(enabled, lead, setting?.version ?: 0, reason == null, reason,
                trigger.toString().takeIf { reason == null })
        }
    }
}

package com.noLate.schedule.controller

import com.noLate.global.common.ApiResponse
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.global.security.MemberPrincipal
import com.noLate.member.application.service.MemberService
import com.noLate.schedule.application.service.ScheduleService
import com.noLate.schedule.application.service.ScheduleStartReminderService
import com.noLate.schedule.domain.ScheduleStartReminderDto
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*

@RestController
class ScheduleStartReminderController(
    private val reminders: ScheduleStartReminderService,
    private val schedules: ScheduleService,
    private val members: MemberService,
) {
    @GetMapping("/api/schedule-start-reminders/snapshot")
    fun snapshot(@AuthenticationPrincipal principal: MemberPrincipal?) =
        ApiResponse.success(reminders.snapshot(principal?.id ?: throw BusinessException(ErrorCode.UNAUTHORIZED)))

    /** A viewer can change their own reminder without editing shared event content. */
    @PutMapping("/api/schedules/{id}/my-start-reminder")
    @Transactional
    fun update(@AuthenticationPrincipal principal: MemberPrincipal?, @PathVariable id: Long,
               @RequestBody command: ScheduleStartReminderDto): ApiResponse<ScheduleStartReminderDto> {
        val actor = principal ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        members.getActiveMemberForUpdate(actor.id, actor.accessTokenSessionGeneration
            ?: throw BusinessException(ErrorCode.INVALID_TOKEN))
        reminders.lockVisible(actor.id, id)
        val schedule = schedules.getScheduleDetail(actor.id, id) // also checks current visibility
        reminders.save(actor.id, id, command)
        return ApiResponse.success(reminders.attach(actor.id, schedule).startReminder!!)
    }
}

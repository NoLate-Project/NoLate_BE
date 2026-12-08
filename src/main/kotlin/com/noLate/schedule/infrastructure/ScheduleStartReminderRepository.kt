package com.noLate.schedule.infrastructure

import com.noLate.schedule.domain.ScheduleStartReminder
import org.springframework.data.jpa.repository.JpaRepository

interface ScheduleStartReminderRepository : JpaRepository<ScheduleStartReminder, Long> {
    fun findByScheduleIdAndMemberId(scheduleId: Long, memberId: Long): ScheduleStartReminder?
    fun findAllByMemberId(memberId: Long): List<ScheduleStartReminder>
    fun deleteAllByMemberId(memberId: Long)
    fun deleteAllByScheduleIdIn(scheduleIds: Collection<Long>)
}

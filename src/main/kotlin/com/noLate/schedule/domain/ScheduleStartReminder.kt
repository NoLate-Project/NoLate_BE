package com.noLate.schedule.domain

import jakarta.persistence.*
import java.time.Instant

/** Personal preference only. Delivery is owned by the device, never the departure push jobs. */
@Entity
@Table(name = "schedule_start_reminder_setting", uniqueConstraints = [
    UniqueConstraint(name = "uk_start_reminder_schedule_member", columnNames = ["schedule_id", "member_id"])
], indexes = [Index(name = "idx_start_reminder_member", columnList = "member_id")])
class ScheduleStartReminder(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(name = "schedule_id", nullable = false) var scheduleId: Long = 0,
    @Column(name = "member_id", nullable = false) var memberId: Long = 0,
    @Column(nullable = false) var enabled: Boolean = false,
    @Column(name = "lead_minutes", nullable = false) var leadMinutes: Int = 10,
    @Version var version: Long = 0,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant = Instant.EPOCH,
)

data class ScheduleStartReminderDto(
    val enabled: Boolean = false,
    val leadMinutes: Int = 10,
    val version: Long = 0,
    val active: Boolean = false,
    val inactiveReason: String? = "DISABLED",
    val triggerAt: String? = null,
)

data class ScheduleStartReminderEntry(
    val scheduleId: Long,
    val title: String,
    val startAt: String,
    val reminder: ScheduleStartReminderDto,
)

/** Only a complete successful snapshot may remove absent device reservations. */
data class ScheduleStartReminderSnapshot(
    val memberId: Long,
    val complete: Boolean = true,
    val items: List<ScheduleStartReminderEntry>,
)

package com.noLate.schedule.application.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.global.error.BusinessException
import com.noLate.schedule.domain.*
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleStartReminderRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class ScheduleStartReminderServiceTest {
    private val now = Instant.parse("2026-12-08T00:00:00Z")
    private val mapper = jacksonObjectMapper()
    private val settings = mock<ScheduleStartReminderRepository>()
    private val schedules = mock<ScheduleRepository>()
    private val access = mock<ScheduleAccessPolicy>()
    private val travel = mock<ScheduleTravelPlanService>()
    private val service = ScheduleStartReminderService(settings, schedules, access, travel, mapper, Clock.fixed(now, ZoneOffset.UTC))
    private fun dto() = ScheduleDto(id = 1, title = "위클리 리포트 준비", startAt = "2026-12-10T06:00:00Z", category = ScheduleCategoryDto())
    private fun setting() = ScheduleStartReminder(scheduleId = 1, memberId = 7, enabled = true, leadMinutes = 10)

    @Test fun `Korean 15 oclock reminder is 14 50 and does not require a location`() {
        val result = ScheduleStartReminderService.evaluate(dto(), setting(), now)
        assertTrue(result.active)
        assertEquals("2026-12-10T05:50:00Z", result.triggerAt)
    }
    @Test fun `location without a route is still eligible`() {
        assertTrue(ScheduleStartReminderService.evaluate(dto().copy(destination = SchedulePlaceDto(name = "회사")), setting(), now).active)
    }
    @Test fun `a route disables the general reminder even when departure alerts are off`() {
        val route = dto().copy(route = mapper.readTree("""{"departureAlarmOnly":true}"""),
            origin = SchedulePlaceDto(lat = 37.0, lng = 127.0), destination = SchedulePlaceDto(lat = 38.0, lng = 127.0), notificationEnabled = false)
        val result = ScheduleStartReminderService.evaluate(route, setting(), now)
        assertFalse(result.active)
        assertTrue(result.enabled) // preserve the user's preference without making another OS request
        assertEquals("HAS_ROUTE", result.inactiveReason)
    }
    @Test fun `metadata ticket is not a saved route`() {
        assertTrue(ScheduleStartReminderService.evaluate(dto().copy(route = mapper.readTree("""{"importedTicket":{}}""")), setting(), now).active)
    }
    @Test fun `complete legacy personal travel plan also suspends the general reminder`() {
        val legacy = dto().copy(travelMinutes = 30, travelMode = ScheduleTravelMode.CAR,
            origin = SchedulePlaceDto(lat = 37.0, lng = 127.0), destination = SchedulePlaceDto(lat = 38.0, lng = 127.0))
        assertEquals("HAS_ROUTE", ScheduleStartReminderService.evaluate(legacy, setting(), now).inactiveReason)
    }
    @Test fun `all day and past triggers never produce a delivery instant`() {
        assertEquals("ALL_DAY", ScheduleStartReminderService.evaluate(dto().copy(allDay = true), setting(), now).inactiveReason)
        assertEquals("EXPIRED", ScheduleStartReminderService.evaluate(dto().copy(startAt = now.toString()), setting(), now).inactiveReason)
    }
    @Test fun `old clients never erase preferences and invalid leads are rejected`() {
        service.save(7, 1, null)
        verifyNoInteractions(settings)
        assertThrows(BusinessException::class.java) { service.save(7, 1, ScheduleStartReminderDto(true, -1)) }
        verifyNoInteractions(settings)
    }
    @Test fun `off by default and zero lead is valid`() {
        assertFalse(ScheduleStartReminderService.evaluate(dto(), null, now).enabled)
        service.save(7, 1, ScheduleStartReminderDto(true, 0))
        verify(settings).saveAndFlush(check { assertEquals(0, it.leadMinutes); assertEquals(7L, it.memberId) })
    }
    @Test fun `snapshot excludes deleted expired and inaccessible schedules`() {
        val visible = Schedule(id = 1, memberId = 7, title = "정상", startAt = Instant.parse(dto().startAt))
        val revoked = Schedule(id = 2, memberId = 8, startAt = visible.startAt)
        val deleted = Schedule(id = 3, memberId = 7, startAt = visible.startAt).apply { softDelete() }
        val past = Schedule(id = 4, memberId = 7, startAt = now)
        whenever(settings.findAllByMemberId(7)).thenReturn(listOf(1L, 2L, 3L, 4L).map { setting().apply { scheduleId = it } })
        whenever(schedules.findAllById(any())).thenReturn(listOf(visible, revoked, deleted, past))
        whenever(access.resolveAll(eq(7), any())).thenReturn(mapOf(1L to ScheduleAccessDecision(true, true, true, true),
            2L to ScheduleAccessDecision(false, false, false, false), 4L to ScheduleAccessDecision(true, true, true, true)))
        whenever(travel.loadMyPlans(eq(7), any())).thenReturn(emptyMap())
        whenever(travel.personalizeScheduleDto(eq(7), any(), any(), anyOrNull(), anyOrNull())).thenAnswer { it.getArgument<ScheduleDto>(2) }
        val result = service.snapshot(7)
        assertTrue(result.complete)
        assertEquals(listOf(1L), result.items.map { it.scheduleId })
    }
    @Test fun `shared viewer preference cannot read another members setting`() {
        whenever(settings.findByScheduleIdAndMemberId(1, 9)).thenReturn(null)
        assertFalse(service.attach(9, dto()).startReminder!!.enabled)
        verify(settings).findByScheduleIdAndMemberId(1, 9)
    }
}

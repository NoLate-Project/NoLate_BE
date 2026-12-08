package com.noLate.schedule.application.useCase

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.favorite.application.service.FavoritePlaceService
import com.noLate.global.error.BusinessException
import com.noLate.member.application.service.MemberService
import com.noLate.schedule.application.service.*
import com.noLate.schedule.domain.*
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleStartReminderRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@DataJpaTest
@Import(ScheduleUseCase::class, ScheduleStartReminderService::class, StartReminderTransactionConfig::class)
@TestPropertySource(properties = [
    "spring.datasource.url=jdbc:h2:mem:start-reminder-transaction;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.sql.init.mode=never",
])
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ScheduleStartReminderTransactionTest @Autowired constructor(
    private val useCase: ScheduleUseCase,
    private val schedules: ScheduleRepository,
    private val settings: ScheduleStartReminderRepository,
) {
    @MockBean lateinit var scheduleService: ScheduleService
    @MockBean lateinit var schedulePushJobService: SchedulePushJobService
    @MockBean lateinit var parser: ScheduleHybridParserService
    @MockBean lateinit var departure: ScheduleDepartureStatusService
    @MockBean lateinit var favorites: FavoritePlaceService
    @MockBean lateinit var actions: ScheduleNotificationActionIdempotencyService
    @MockBean lateinit var members: MemberService
    @MockBean lateinit var access: ScheduleAccessPolicy
    @MockBean lateinit var travel: ScheduleTravelPlanService

    private fun request(lead: Int) = ScheduleDto(title = "알림 원자성", startAt = "2036-12-10T06:00:00Z",
        category = ScheduleCategoryDto(), startReminder = ScheduleStartReminderDto(enabled = true, leadMinutes = lead))

    private fun installScheduleWrite() {
        whenever(scheduleService.addSchedule(eq(7), any())).thenAnswer {
            val command = it.getArgument<ScheduleDto>(1)
            schedules.saveAndFlush(Schedule(memberId = 7, title = command.title, startAt = Instant.parse(command.startAt))).toDto(jacksonObjectMapper())
        }
    }
    @Test fun `invalid personal setting rolls back the schedule write in the same transaction`() {
        installScheduleWrite()
        val count = schedules.count()
        val settingCount = settings.count()
        assertThrows(BusinessException::class.java) { useCase.addSchedule(7, request(17), 0) }
        assertEquals(count, schedules.count())
        assertEquals(settingCount, settings.count())
    }
    @Test fun `schedule and personal setting are committed together without a departure job`() {
        installScheduleWrite()
        val saved = useCase.addSchedule(7, request(10), 0)
        assertTrue(schedules.existsById(saved.id!!))
        assertEquals(10, settings.findByScheduleIdAndMemberId(saved.id!!, 7)!!.leadMinutes)
        assertTrue(saved.startReminder!!.active)
        verifyNoInteractions(schedulePushJobService)
    }
}

@TestConfiguration
class StartReminderTransactionConfig {
    @Bean fun reminderMapper(): ObjectMapper = jacksonObjectMapper()
}

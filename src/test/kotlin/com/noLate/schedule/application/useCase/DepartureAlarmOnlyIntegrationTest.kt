package com.noLate.schedule.application.useCase

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.eta.domain.TransitJourney
import com.noLate.global.error.BusinessException
import com.noLate.member.domain.member.LoginType
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.schedule.application.TrafficProviderClient
import com.noLate.schedule.application.TrafficRequest
import com.noLate.schedule.application.TrafficResult
import com.noLate.schedule.application.service.ScheduleDepartureEtaService
import com.noLate.schedule.application.service.SchedulePushJobWorker
import com.noLate.schedule.domain.*
import com.noLate.schedule.infrastructure.DepartureAlarmSyncStateRepository
import com.noLate.schedule.infrastructure.ScheduleCategoryRepository
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.mock.mockito.MockBean
import java.time.Instant
import java.time.temporal.ChronoUnit

@SpringBootTest(properties = [
    "spring.datasource.url=jdbc:h2:mem:alarm-only;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.sql.init.mode=never",
    "spring.task.scheduling.enabled=false", "firebase.enabled=false", "notification.push-outbox.enabled=false",
    "schedule.push.enabled=true", "schedule.traffic.tmap.enabled=false", "eta.transit.odsay.enabled=false",
])
class DepartureAlarmOnlyIntegrationTest @Autowired constructor(
    private val schedules: ScheduleUseCase,
    private val members: MemberRepository,
    private val categories: ScheduleCategoryRepository,
    private val jobs: SchedulePushJobRepository,
    private val alarms: DepartureAlarmSyncStateRepository,
    private val worker: SchedulePushJobWorker,
    private val status: ScheduleDepartureEtaService,
    private val mapper: ObjectMapper,
) {
    @MockBean private lateinit var road: TrafficProviderClient
    @MockBean private lateinit var transit: TransitJourneyProvider

    @ParameterizedTest
    @EnumSource(ScheduleTravelMode::class, names = ["TRANSIT", "CAR"])
    fun `editing the origin of an existing alarm saves the new ETA without a client duration`(mode: ScheduleTravelMode) {
        val member = members.saveAndFlush(Member(name = "alarm", password = "test",
            email = "edit-origin-${mode.name}@example.com", loginType = LoginType.COMMON))
        val memberId = requireNotNull(member.id)
        val category = categories.saveAndFlush(ScheduleCategory(memberId = memberId, title = "개인", color = "#2463DB"))
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val appointment = now.plus(2, ChronoUnit.HOURS)
        val deadline = appointment.minus(10, ChronoUnit.MINUTES)
        val original = ScheduleDto(
            title = "경로 수정", startAt = appointment.toString(), category = ScheduleCategoryDto(id = category.id.toString()),
            origin = SchedulePlaceDto("동작역", lat = 37.503, lng = 126.981),
            destination = SchedulePlaceDto("신림역", lat = 37.484, lng = 126.929),
            notificationEnabled = true, alertMode = ScheduleAlertMode.ALARM, travelMode = mode,
            travelMinutes = 45, departAt = deadline.minus(45, ChronoUnit.MINUTES).toString(),
        )
        val id = requireNotNull(schedules.addSchedule(memberId, original, member.sessionGeneration).id)
        val newOrigin = SchedulePlaceDto("이수역", lat = 37.487, lng = 126.982)
        val minutes = 25
        val departure = deadline.minus(minutes.toLong(), ChronoUnit.MINUTES)
        whenever(transit.providerId).thenReturn("odsay")
        whenever(transit.search(argThat { originLat == newOrigin.lat && originLng == newOrigin.lng }))
            .thenReturn(listOf(TransitJourney("odsay", now, now, now.plus(minutes.toLong(), ChronoUnit.MINUTES), minutes, emptyList(), now)))
        whenever(road.getTravelMinutes(argThat { originLat == newOrigin.lat && originLng == newOrigin.lng }))
            .thenReturn(TrafficResult(minutes, TrafficSource.LIVE_PROVIDER, now, stale = false,
                recommendedDepartureAt = departure, predictedArrivalAt = deadline))

        schedules.updateSchedule(memberId, id, original.copy(
            origin = newOrigin, travelMinutes = null, departAt = null,
            route = mapper.readTree("""{"departureAlarmOnly":true,"departureCheckMode":"once","arrivalLeadMinutes":10}"""),
        ), member.sessionGeneration)

        val saved = schedules.getScheduleDetail(memberId, id)
        assertEquals(newOrigin, saved.origin)
        assertEquals(true, saved.notificationEnabled)
        assertEquals(minutes, saved.travelMinutes)
        assertEquals(departure, Instant.parse(saved.departAt))
        assertEquals(departure, status.getAlarmStatus(memberId, id).recommendedDepartureAt)
        assertEquals(departure, alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt)
    }

    @ParameterizedTest
    @EnumSource(ScheduleTravelMode::class, names = ["TRANSIT", "CAR"])
    fun `only an enabled alarm checks its own provider at registration and before departure`(mode: ScheduleTravelMode) {
        val member = members.saveAndFlush(Member(name = "alarm", password = "test", email = "alarm-${mode.name}@example.com",
            loginType = LoginType.COMMON))
        val memberId = requireNotNull(member.id)
        val category = categories.saveAndFlush(ScheduleCategory(memberId = memberId, title = "개인", color = "#2463DB"))
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val appointment = now.plusSeconds(7200)
        val deadline = appointment.minusSeconds(600)
        val input = ScheduleDto(title = "동작역에서 신림역", startAt = appointment.toString(),
            origin = SchedulePlaceDto("동작역", lat = 37.503, lng = 126.981),
            destination = SchedulePlaceDto("신림역", lat = 37.484, lng = 126.929),
            category = ScheduleCategoryDto(id = category.id.toString()), travelMode = mode,
            alertMode = ScheduleAlertMode.ALARM, notificationEnabled = false, route = mapper.readTree("""{"departureAlarmOnly":true,"arrivalLeadMinutes":10}"""))
        var minutes = 30
        whenever(transit.providerId).thenReturn("odsay")
        whenever(transit.search(any())).thenAnswer {
            listOf(TransitJourney("odsay", now, now, now.plusSeconds(minutes * 60L), minutes, emptyList(), now))
        }
        whenever(road.getTravelMinutes(any())).thenAnswer { call ->
            val request = call.getArgument<TrafficRequest>(0)
            assertEquals(deadline, request.targetArrivalAt)
            assertTrue(requireNotNull(request.plannedDepartureAt) > request.evaluatedAt)
            TrafficResult(minutes, TrafficSource.LIVE_PROVIDER, now, stale = false,
                recommendedDepartureAt = deadline.minusSeconds(minutes * 60L), predictedArrivalAt = deadline)
        }
        val plain = schedules.addSchedule(memberId, input, member.sessionGeneration)
        val id = requireNotNull(plain.id)
        assertNull(plain.departAt)
        assertNull(status.getAlarmStatus(memberId, id).recommendedDepartureAt)
        verify(transit, never()).search(any()); verify(road, never()).getTravelMinutes(any())

        val saved = schedules.updateSchedule(memberId, id, input.copy(notificationEnabled = true), member.sessionGeneration)
        assertEquals(deadline.minusSeconds(1800), Instant.parse(saved.departAt))
        assertEquals(deadline.minusSeconds(1800), alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt)
        val renamed = schedules.updateSchedule(memberId, id, saved.copy(title = "회의"), member.sessionGeneration)
        assertEquals(saved.departAt, renamed.departAt)
        minutes = 40
        val job = requireNotNull(jobs.findByScheduleIdAndMemberId(id, memberId))
        assertNotNull(job.departureCheckGeneration)
        assertEquals(1, worker.runDueJobForSchedule(memberId, id, job.nextCheckAt))
        repeat(2) {
            assertEquals(deadline.minusSeconds(2400), status.getAlarmStatus(memberId, id).recommendedDepartureAt)
            assertEquals(deadline.minusSeconds(2400), status.getDepartureSummaries(memberId, listOf(id)).single().recommendedDepartureAt)
        }
        assertEquals(deadline.minusSeconds(2400), alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt)
        schedules.updateSchedule(memberId, id, saved.copy(notes = "회의 자료"), member.sessionGeneration)
        assertEquals(deadline.minusSeconds(2400), alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt)
        verify(transit, times(if (mode == ScheduleTravelMode.TRANSIT) 2 else 0)).search(any())
        verify(road, times(if (mode == ScheduleTravelMode.CAR) 2 else 0)).getTravelMinutes(any())

        schedules.updateSchedule(memberId, id, saved.copy(notificationEnabled = false), member.sessionGeneration)
        assertNull(status.getAlarmStatus(memberId, id).recommendedDepartureAt)
        assertTrue(status.getDepartureSummaries(memberId, listOf(id)).isEmpty())
        val next = schedules.updateSchedule(memberId, id, input.copy(notificationEnabled = true), member.sessionGeneration)
        val previousTrigger = alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt
        whenever(transit.search(any())).thenReturn(emptyList())
        whenever(road.getTravelMinutes(any())).thenAnswer {
            TrafficResult(1, TrafficSource.SAVED_FALLBACK, stale = true, failureReason = "unavailable")
        }
        val due = requireNotNull(jobs.findByScheduleIdAndMemberId(id, memberId)).nextCheckAt
        worker.runDueJobForSchedule(memberId, id, due)
        assertEquals(Instant.parse(next.departAt), status.getAlarmStatus(memberId, id).recommendedDepartureAt)
        assertEquals(previousTrigger, alarms.findByMemberIdAndScheduleId(memberId, id)?.triggerAt)
        assertThrows(BusinessException::class.java) {
            schedules.addSchedule(memberId, input.copy(notificationEnabled = true), member.sessionGeneration)
        }
        clearInvocations(road, transit)
        for (invalid in listOf(input.copy(allDay = true), input.copy(travelMode = ScheduleTravelMode.WALK))) {
            assertThrows(BusinessException::class.java) {
                schedules.addSchedule(memberId, invalid.copy(notificationEnabled = true), member.sessionGeneration)
            }
        }
        verify(road, never()).getTravelMinutes(any())
        verify(transit, never()).search(any())
    }
}

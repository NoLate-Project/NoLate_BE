package com.noLate.schedule.application.useCase

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.global.error.BusinessException
import com.noLate.member.domain.member.LoginType
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.schedule.application.TrafficProviderClient
import com.noLate.schedule.application.TrafficResult
import com.noLate.schedule.application.service.ScheduleDepartureEtaService
import com.noLate.schedule.application.service.ScheduleCalendarService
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
    "spring.datasource.url=jdbc:h2:mem:private-calendar;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.sql.init.mode=never",
    "spring.task.scheduling.enabled=false", "firebase.enabled=false", "notification.push-outbox.enabled=false",
    "schedule.sharing.enabled=true", "schedule.push.enabled=true", "schedule.traffic.tmap.enabled=false", "eta.transit.odsay.enabled=false",
])
class PrivateCalendarTravelIntegrationTest @Autowired constructor(
    private val schedules: ScheduleUseCase,
    private val members: MemberRepository,
    private val categories: ScheduleCategoryRepository,
    private val jobs: SchedulePushJobRepository,
    private val alarms: DepartureAlarmSyncStateRepository,
    private val calendars: ScheduleCalendarService,
    private val status: ScheduleDepartureEtaService,
    private val mapper: ObjectMapper,
) {
    @MockBean private lateinit var road: TrafficProviderClient
    @MockBean private lateinit var transit: TransitJourneyProvider

    @ParameterizedTest
    @EnumSource(ScheduleAlertMode::class, names = ["STANDARD", "ALARM"])
    fun `schedule only editors keep private alarms and only co-owners can move the schedule`(mode: ScheduleAlertMode) {
        fun account(name: String) = members.saveAndFlush(Member(
            name = name, password = "test", loginType = LoginType.COMMON, email = "$name-${mode.name.lowercase()}@example.com",
        ))
        val owner = account("owner")
        val editor = account("editor")
        val ownerId = requireNotNull(owner.id)
        val editorId = requireNotNull(editor.id)
        fun calendar(title: String) = calendars.createCalendar(
            ownerId, title, "#2463DB", ScheduleShareContentMode.SCHEDULE_ONLY, owner.sessionGeneration,
        ).also {
            calendars.addMember(ownerId, it.id, editor.email, null, ScheduleCalendarRole.EDITOR, ownerId, owner.sessionGeneration)
        }
        fun category(calendarId: Long) = ScheduleCategoryDto(id = categories.saveAndFlush(
            ScheduleCategory(memberId = ownerId, calendarId = calendarId, title = "일정", color = "#2463DB"),
        ).id.toString())
        val source = calendar("원본")
        val target = calendar("대상")
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val appointment = now.plus(7, ChronoUnit.DAYS)
        val departure = appointment.minusSeconds(3000)
        whenever(road.getTravelMinutes(any())).thenReturn(TrafficResult(
            40, TrafficSource.LIVE_PROVIDER, now, stale = false, recommendedDepartureAt = departure,
            predictedArrivalAt = appointment.minusSeconds(600),
        ))
        val input = ScheduleDto(title = "약속", startAt = appointment.toString(),
            calendarId = source.id, category = category(source.id),
            origin = SchedulePlaceDto("소유자 출발지", lat = 37.503, lng = 126.981),
            destination = SchedulePlaceDto("공통 도착지", lat = 37.484, lng = 126.929),
            travelMode = ScheduleTravelMode.CAR, notificationEnabled = false,
            travelMinutes = 40, departAt = departure.toString(),
            route = mapper.readTree("""{"departureAlarmOnly":true,"arrivalLeadMinutes":10}"""))
        val id = requireNotNull(schedules.addSchedule(ownerId, input, owner.sessionGeneration).id)
        val received = schedules.getScheduleDetail(editorId, id)
        assertNull(received.origin)
        assertEquals(false, received.canMoveSchedule)
        assertEquals(true, received.personalTravelEnabled)
        assertEquals(false, received.travelCollaborationEnabled)
        val saved = schedules.updateSchedule(editorId, id, input.copy(
            origin = SchedulePlaceDto("개인 출발지", lat = 37.501, lng = 126.982),
            notificationEnabled = true, alertMode = mode,
        ), editor.sessionGeneration)
        assertEquals("개인 출발지", saved.myTravelPlan?.origin?.name)
        assertEquals(mode, saved.myTravelPlan?.alertMode)
        assertEquals(true, saved.myTravelPlan?.notificationEnabled)
        assertNotNull(jobs.findByScheduleIdAndMemberId(id, editorId)?.departureAt)
        if (mode == ScheduleAlertMode.ALARM) {
            assertNotNull(alarms.findByMemberIdAndScheduleId(editorId, id)?.triggerAt)
            assertNotNull(status.getAlarmStatus(editorId, id).recommendedDepartureAt)
        }
        val visible = schedules.getScheduleDetail(ownerId, id)
        assertEquals("소유자 출발지", visible.origin?.name)
        assertFalse(mapper.writeValueAsString(visible).contains("개인 출발지"))
        assertFalse(mapper.writeValueAsString(schedules.getScheduleDetail(editorId, id)).contains("소유자 출발지"))
        val moved = saved.copy(calendarId = target.id, category = category(target.id))
        assertThrows(BusinessException::class.java) {
            schedules.updateSchedule(editorId, id, moved, editor.sessionGeneration)
        }
        calendars.updateMember(ownerId, source.id, editorId, ScheduleCalendarRole.CO_OWNER, owner.sessionGeneration)
        assertEquals(true, schedules.getScheduleDetail(editorId, id).canMoveSchedule)
        assertEquals(target.id, schedules.updateSchedule(editorId, id, moved, editor.sessionGeneration).calendarId)
    }
}

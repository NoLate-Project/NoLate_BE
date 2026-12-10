package com.noLate.schedule.application.useCase

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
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
import org.junit.jupiter.api.Test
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

    @Test
    fun `owner can assign a personal event to a shared calendar and move it back without changing its content`() {
        val owner = members.saveAndFlush(Member(
            name = "owner", password = "test", loginType = LoginType.COMMON, email = "assignment-owner@example.com",
        ))
        val memberId = requireNotNull(owner.id)
        val generation = owner.sessionGeneration
        val calendarId = calendars.createCalendar(
            memberId, "팀", "#2463DB", ScheduleShareContentMode.SCHEDULE_ONLY, generation,
        ).id
        fun category(id: Long?) = categories.saveAndFlush(
            ScheduleCategory(memberId = memberId, calendarId = id, title = "일정", color = "#2463DB"),
        ).id.toString()
        val personal = category(null)
        val team = category(calendarId)
        val input = ScheduleDto(title = "약속", notes = "리허설", startAt = Instant.now().plus(7, ChronoUnit.DAYS)
            .truncatedTo(ChronoUnit.SECONDS).toString(), category = ScheduleCategoryDto(id = personal))
        val id = requireNotNull(schedules.addSchedule(memberId, input, generation).id)
        val moved = schedules.updateAssignment(memberId, id, calendarId, team, null, personal, generation)
        assertEquals(calendarId, moved.calendarId)
        assertEquals(team, moved.category.id)
        assertEquals(input.notes, moved.notes)
        val restored = schedules.updateAssignment(memberId, id, null, personal, calendarId, team, generation)
        assertNull(restored.calendarId)
        assertEquals(personal, restored.category.id)
        assertEquals(input.title, restored.title)
        assertEquals(input.startAt, restored.startAt)
    }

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
        val nextCategory = requireNotNull(moved.category.id)
        val original = input.category.id
        fun assign(calendarId: Long?, categoryId: String, previous: String? = original) =
            schedules.updateAssignment(editorId, id, calendarId, categoryId, source.id, previous, editor.sessionGeneration)
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException::class.java) {
            assign(target.id, nextCategory)
        }.errorCode)
        assertThrows(BusinessException::class.java) {
            schedules.updateSchedule(editorId, id, moved, editor.sessionGeneration)
        }
        calendars.updateMember(ownerId, source.id, editorId, ScheduleCalendarRole.CO_OWNER, owner.sessionGeneration)
        assertEquals(true, schedules.getScheduleDetail(editorId, id).canMoveSchedule)
        assertThrows(BusinessException::class.java) { assign(source.id, nextCategory) }
        val alternate = categories.saveAndFlush(ScheduleCategory(memberId = ownerId,
            calendarId = source.id, title = "모임", color = "#16A085")).id.toString()
        val reassigned = assign(source.id, alternate)
        assertEquals("모임", reassigned.category.title)
        assertEquals(ErrorCode.SCHEDULE_SAVE_CONFLICT, assertThrows(BusinessException::class.java) {
            assign(target.id, nextCategory)
        }.errorCode)
        val jobTime = jobs.findByScheduleIdAndMemberId(id, editorId)?.departureAt
        val movedFromDetail = assign(target.id, nextCategory, alternate)
        assertEquals(target.id, movedFromDetail.calendarId)
        assertEquals(nextCategory, movedFromDetail.category.id)
        assertEquals(saved.startAt, movedFromDetail.startAt)
        assertEquals(saved.myTravelPlan?.origin, movedFromDetail.myTravelPlan?.origin)
        assertEquals(saved.myTravelPlan?.alertMode, movedFromDetail.myTravelPlan?.alertMode)
        assertEquals(true, movedFromDetail.myTravelPlan?.notificationEnabled)
        assertEquals(jobTime, jobs.findByScheduleIdAndMemberId(id, editorId)?.departureAt)
        assertEquals(visible.origin, schedules.getScheduleDetail(ownerId, id).origin)
        schedules.updateAssignment(ownerId, id, source.id, requireNotNull(original), target.id, nextCategory, owner.sessionGeneration)
        assertEquals(target.id, schedules.updateSchedule(editorId, id, moved, editor.sessionGeneration).calendarId)
    }
}

package com.noLate.schedule.application.useCase

import com.noLate.favorite.application.service.FavoritePlaceService
import com.noLate.member.application.service.MemberService
import com.noLate.schedule.application.service.ScheduleService
import com.noLate.schedule.application.service.ScheduleEditMemberFence
import com.noLate.schedule.application.service.ScheduleDepartureStatusService
import com.noLate.schedule.application.service.ScheduleHybridParserService
import com.noLate.schedule.application.service.SchedulePushJobService
import com.noLate.schedule.application.service.ScheduleNotificationActionIdempotencyService
import com.noLate.schedule.application.service.ScheduleTravelPlanService
import com.noLate.schedule.application.service.ScheduleTravelAccessCleanupService
import com.noLate.schedule.application.service.ScheduleTrustTelemetryCleanupService
import com.noLate.schedule.application.service.QuickScheduleReliabilityTelemetryService
import com.noLate.schedule.domain.ScheduleCategoryDto
import com.noLate.schedule.domain.ScheduleDto
import com.noLate.schedule.domain.ScheduleImportResultDto
import com.noLate.schedule.domain.ScheduleImportSource
import com.noLate.schedule.domain.ScheduleOriginSource
import com.noLate.schedule.domain.ScheduleParseDto
import com.noLate.schedule.domain.ScheduleParseInputType
import com.noLate.schedule.domain.SchedulePlaceDto
import com.noLate.schedule.domain.ScheduleRecognitionAlternative
import com.noLate.schedule.domain.QuickScheduleClientPlatform
import com.noLate.schedule.domain.QuickScheduleParseFeedbackDto
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

@Component
class ScheduleUseCase(
    private val scheduleService: ScheduleService,
    private val schedulePushJobService : SchedulePushJobService,
    private val scheduleHybridParserService: ScheduleHybridParserService,
    private val scheduleDepartureStatusService: ScheduleDepartureStatusService,
    private val favoritePlaceService: FavoritePlaceService,
    private val notificationActionIdempotencyService: ScheduleNotificationActionIdempotencyService,
    private val memberService: MemberService,
    private val clock: Clock = Clock.systemUTC(),
    private val scheduleTravelPlanService: ScheduleTravelPlanService? = null,
    private val scheduleTravelAccessCleanupService: ScheduleTravelAccessCleanupService? = null,
    private val scheduleTrustTelemetryCleanupService: ScheduleTrustTelemetryCleanupService? = null,
    private val startReminders: com.noLate.schedule.application.service.ScheduleStartReminderService? = null,
    private val quickScheduleReliabilityTelemetryService: QuickScheduleReliabilityTelemetryService? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val seoulZone: ZoneId = ZoneId.of("Asia/Seoul")
    /**
     * 자유 형식 텍스트를 일정 입력 폼용 데이터로 분석한다.
     *
     * 이 단계에서는 DB에 저장하지 않으며, 규칙 우선 및 AI 폴백 정책은 전용 서비스에 위임한다.
     */
    fun parseScheduleText(
        text: String?,
        inputType: ScheduleParseInputType,
        referenceDate: String?,
        defaultDurationMinutes: Int?,
    ): ScheduleParseDto {
        val result = scheduleHybridParserService.parse(
            text,
            inputType,
            referenceDate,
            defaultDurationMinutes,
        )
        log.info(
            "Schedule parse completed. inputType={}, textLength={}, parseSource={}, aiAttempted={}, needsReview={}, missingFields={}",
            inputType,
            text?.length ?: 0,
            result.parseSource,
            result.aiAttempted,
            result.needsReview,
            result.missingFields,
        )
        return result
    }

    /**
     * 입력 채널을 보존한 일정 분석 경로다.
     *
     * Controller에서 받은 enum을 문자열로 다시 변환하지 않고 그대로 넘겨, FE와 BE 사이의
     * VOICE_TRANSCRIPT 계약이 컴파일 시점에도 검증되도록 한다.
     */
    fun parseScheduleText(
        text: String?,
        inputType: ScheduleParseInputType,
        referenceDate: String?,
        defaultDurationMinutes: Int?,
        recognitionConfidence: Double? = null,
        recognitionAlternatives: List<ScheduleRecognitionAlternative> = emptyList(),
    ): ScheduleParseDto {
        return scheduleHybridParserService.parse(
            text = text,
            inputType = inputType,
            referenceDate = referenceDate,
            defaultDurationMinutes = defaultDurationMinutes,
            recognitionConfidence = recognitionConfidence,
            recognitionAlternatives = recognitionAlternatives,
        )
    }

    /**
     * 로그인 회원의 설정까지 반영하는 HTTP 요청용 일정 분석 경로다.
     *
     * 규칙 파서가 원문에서 출발지를 찾았다면 그 값을 최우선으로 유지한다. 출발지가 없을 때만
     * 계정에 저장된 기본 주소(기본 출발지)를 조회해 채운다. 현재 기본 주소는 저장 구조상
     * favorite_places 테이블의 is_default_origin=true 레코드이지만, 일반 즐겨찾기 첫 항목을
     * 임의로 선택하지는 않는다. 기본 주소도 없는 회원은 기존처럼 REQUIRED 상태를 반환한다.
     */
    fun parseScheduleText(
        memberId: Long,
        text: String?,
        inputType: ScheduleParseInputType,
        referenceDate: String?,
        defaultDurationMinutes: Int?,
        recognitionConfidence: Double? = null,
        recognitionAlternatives: List<ScheduleRecognitionAlternative> = emptyList(),
        clientPlatform: QuickScheduleClientPlatform = QuickScheduleClientPlatform.UNKNOWN,
    ): ScheduleParseDto {
        val parsed = scheduleHybridParserService.parse(
            text = text,
            inputType = inputType,
            referenceDate = referenceDate,
            defaultDurationMinutes = defaultDurationMinutes,
            recognitionConfidence = recognitionConfidence,
            recognitionAlternatives = recognitionAlternatives,
        )
        val result = if (parsed.origin != null) {
            parsed
        } else {
            val defaultOrigin = favoritePlaceService.getDefaultOrigin(memberId)
            if (defaultOrigin == null) {
                parsed
            } else {
                parsed.copy(
                    origin = SchedulePlaceDto(
                        name = defaultOrigin.placeName?.takeIf { it.isNotBlank() } ?: defaultOrigin.label,
                        address = defaultOrigin.address,
                        lat = defaultOrigin.lat,
                        lng = defaultOrigin.lng,
                    ),
                    originSource = ScheduleOriginSource.FAVORITE_DEFAULT,
                    originRequired = false,
                    missingFields = parsed.missingFields.filterNot { it == "origin" },
                )
            }
        }
        return quickScheduleReliabilityTelemetryService?.recordParse(
            memberId = memberId,
            inputType = inputType,
            clientPlatform = clientPlatform,
            result = result,
        ) ?: result
    }

    fun recordQuickScheduleFeedback(
        memberId: Long,
        analysisId: String,
        feedback: QuickScheduleParseFeedbackDto,
    ) {
        quickScheduleReliabilityTelemetryService?.recordFeedback(memberId, analysisId, feedback)
    }

    /**
     * 일정관리 앱의 기본 생성 유스케이스.
     * 일정 본문과 함께 출발지/도착지/선택 경로까지 하나의 일정으로 저장한다.
     */
    @Transactional
    fun addSchedule(
        memberId: Long,
        scheduleDto: ScheduleDto,
        presentedSessionGeneration: Long,
    ): ScheduleDto {
        fenceScheduleCreation(memberId, presentedSessionGeneration)

        // 1. 스케줄 생성
        val addSchedule = scheduleService.addSchedule(memberId, scheduleDto);

        // 기존 오너 ScheduleRoute 저장은 유지하면서 사용자별 계획 테이블에도 호환 기록한다.
        scheduleTravelPlanService?.syncOwnerTravelPlan(memberId, addSchedule)

        // 2. 스케줄 푸쉬 잡 생성
        if (canCreatePushJob(addSchedule)) {
            schedulePushJobService.registerFromScheduleDto(memberId, addSchedule)
        }

        startReminders?.save(memberId, addSchedule.id!!, scheduleDto.startReminder)
        return startReminders?.attach(memberId, addSchedule) ?: addSchedule
    }

    /**
     * 외부 캘린더 가져오기 전용 생성 경로다.
     * 이미 저장된 원본에는 PushJob을 다시 등록하거나 구독 quota를 다시 소비하지 않는다.
     */
    @Transactional
    fun importSchedule(
        memberId: Long,
        scheduleDto: ScheduleDto,
        source: ScheduleImportSource,
        presentedSessionGeneration: Long,
    ): ScheduleImportResultDto {
        // Idempotent import lookup도 stale authenticated request가 새 세대의 상태를 관찰하거나
        // legacy row를 변경하기 전에 동일한 account-transition fence를 통과해야 한다.
        fenceScheduleCreation(memberId, presentedSessionGeneration)

        val result = scheduleService.importSchedule(memberId, scheduleDto, source)
        if (result.created) {
            scheduleTravelPlanService?.syncOwnerTravelPlan(memberId, result.schedule)
        }
        if (result.created && canCreatePushJob(result.schedule)) {
            schedulePushJobService.registerFromScheduleDto(memberId, result.schedule)
        }
        return result
    }

    /**
     * Security filter 이후 지연된 schedule mutation과 logout/withdrawal의 순서를 member row에서
     * 선형화한다. 모든 호출자는 security filter가 검증한 signed JWT generation을 반드시
     * 전달해야 하므로 generation을 빠뜨린 stale authenticated mutation은 컴파일 단계에서 막힌다.
     *
     * 전역 lock order: member -> schedule/travel-plan -> push-job/outbox.
     */
    private fun fenceScheduleCreation(
        memberId: Long,
        presentedSessionGeneration: Long,
    ) {
        memberService.getActiveMemberForUpdate(memberId, presentedSessionGeneration)
    }

    /**
     * 일정 편집 유스케이스.
     * 시간, 카테고리, 장소, 경로 정보를 모두 같은 화면 모델 기준으로 교체한다.
     */
    @Transactional
    fun updateSchedule(
        memberId: Long,
        scheduleId: Long,
        scheduleDto: ScheduleDto,
        presentedSessionGeneration: Long,
    ): ScheduleDto {
        // 잠금 없는 상세는 actor의 접근 권한과 owner identity만 미리 확인한다. 실제 수정 권한과
        // schedule 상태는 member -> job fence 뒤 updateSchedule에서 다시 검증한다.
        val current = scheduleService.getScheduleDetail(memberId, scheduleId)
        val (updated, editFence) = withEditFence(memberId, scheduleId, current, scheduleDto, presentedSessionGeneration) {
            scheduleService.updateSchedule(memberId, scheduleId, scheduleDto)
        }
        // 출발지/경로/알림은 공유 콘텐츠가 아니라 요청자 개인 계획이다. ScheduleService는
        // non-author 편집자의 값을 canonical Schedule.route에 쓰지 않고 이 personalized DTO로
        // 돌려주므로, 요청자의 plan/job만 동기화한다.
        scheduleTravelPlanService?.syncOwnerTravelPlan(memberId, updated)
        val staleNotificationMemberIds =
            scheduleTravelPlanService?.findStaleNotificationMemberIds(scheduleId).orEmpty()
        editFence.requireContains(staleNotificationMemberIds)
        staleNotificationMemberIds.forEach { staleMemberId ->
                schedulePushJobService.cancelByScheduleIdAndMemberId(scheduleId, staleMemberId)
        }
        registerOrCancelPushJob(memberId, updated)
        // Owner plan 동기화 전의 개인화 DTO를 반환하면 방금 바꾼 route 설정이 이전 plan 값으로
        // 되돌아 보일 수 있다. 동기화 후 다시 읽어 owner/editor 모두 기존 응답 메타데이터와
        // 자신의 travel plan을 일관되게 돌려준다.
        startReminders?.save(memberId, scheduleId, scheduleDto.startReminder)
        val result = scheduleService.getScheduleDetail(memberId, scheduleId)
        return startReminders?.attach(memberId, result) ?: result
    }

    /** Changing the assignment must not resubmit either member's route, reminders or departure job. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun updateAssignment(
        memberId: Long,
        scheduleId: Long,
        calendarId: Long?,
        categoryId: String,
        previousCalendarId: Long?,
        previousCategoryId: String?,
        presentedSessionGeneration: Long,
    ): ScheduleDto {
        val current = scheduleService.getScheduleDetail(memberId, scheduleId)
        val target = current.copy(calendarId = calendarId, category = ScheduleCategoryDto(id = categoryId))
        withEditFence(memberId, scheduleId, current, target, presentedSessionGeneration) {
            scheduleService.updateAssignment(memberId, scheduleId, target, previousCalendarId, previousCategoryId)
        }
        return getScheduleDetail(memberId, scheduleId)
    }

    private fun <T> withEditFence(
        memberId: Long,
        scheduleId: Long,
        current: ScheduleDto,
        scheduleDto: ScheduleDto,
        presentedSessionGeneration: Long,
        change: () -> T,
    ): Pair<T, ScheduleEditMemberFence> {
        val previousOwnerMemberId = current.ownerMemberId ?: memberId
        val previousCalendarId = current.calendarId
        val previewCalendarAudienceMemberIds = previousCalendarId
            ?.let { scheduleTravelPlanService?.findActiveCalendarAudienceMemberIds(it) }
            .orEmpty()
        val previewNotificationMemberIds =
            scheduleTravelPlanService?.findNotificationEnabledMemberIds(scheduleId).orEmpty()
        val previewTravelPlanMemberIds =
            scheduleTravelPlanService?.findAllTravelPlanMemberIds(scheduleId).orEmpty()
        val previewAccessAudienceMemberIds = scheduleService.accessAudienceMemberIds(scheduleId)
        val previewAssignmentAudienceMemberIds = scheduleService.assignmentAudienceMemberIds(scheduleDto)
        val previewAssignmentOwnerMemberId = scheduleService.assignmentOwnerMemberId(scheduleDto)
        val editFence = schedulePushJobService.lockForScheduleEdit(
            scheduleId = scheduleId,
            requiredMemberIds =
                setOf(memberId, previousOwnerMemberId) +
                    previewCalendarAudienceMemberIds +
                    previewNotificationMemberIds +
                    previewTravelPlanMemberIds +
                    previewAccessAudienceMemberIds +
                    previewAssignmentAudienceMemberIds +
                    listOfNotNull(previewAssignmentOwnerMemberId),
            actorMemberId = memberId,
            presentedSessionGeneration = presentedSessionGeneration,
        )
        scheduleService.lockForNotificationEdit(memberId, scheduleId)
        scheduleTravelPlanService?.requireNotificationMembersWithinFence(
            scheduleId,
            editFence.lockedMemberIds,
        )
        val currentAssignmentOwnerMemberId = scheduleService.assignmentOwnerMemberId(scheduleDto)
        editFence.requireContains(listOfNotNull(currentAssignmentOwnerMemberId))
        editFence.requireActive(listOfNotNull(currentAssignmentOwnerMemberId))
        val updated = change()
        val currentPreviousCalendarAudienceMemberIds = previousCalendarId
            ?.let { scheduleTravelPlanService?.findActiveCalendarAudienceMemberIds(it) }
            .orEmpty()
        val currentAccessAudienceMemberIds = scheduleService.accessAudienceMemberIds(scheduleId)
        val currentTravelPlanMemberIds =
            scheduleTravelPlanService?.findAllTravelPlanMemberIds(scheduleId).orEmpty()
        editFence.requireContains(currentPreviousCalendarAudienceMemberIds)
        editFence.requireContains(currentAccessAudienceMemberIds + currentTravelPlanMemberIds)
        val accessCleanupCandidates = editFence.lockedMemberIds
        editFence.requireContains(accessCleanupCandidates)
        if (accessCleanupCandidates.isNotEmpty()) {
            scheduleTravelAccessCleanupService?.cancelRevokedForSchedule(
                scheduleId,
                accessCleanupCandidates,
            )
        }
        return updated to editFence
    }

    private fun registerOrCancelPushJob(memberId: Long, scheduleDto: ScheduleDto) {
        val scheduleId = scheduleDto.id ?: return
        if (canCreatePushJob(scheduleDto)) {
            schedulePushJobService.registerFromScheduleDto(memberId, scheduleDto)
        } else {
            schedulePushJobService.cancelByScheduleIdAndMemberId(scheduleId, memberId)
        }
    }

    private fun canCreatePushJob(scheduleDto: ScheduleDto): Boolean {
        return scheduleDto.notificationEnabled == true &&
            (scheduleDto.personalTravelEnabled ?: scheduleDto.travelCollaborationEnabled) != false &&
            parseInstant(scheduleDto.startAt).isAfter(Instant.now(clock))
    }

    private fun parseInstant(value: String): Instant {
        return runCatching { Instant.parse(value) }
            .recoverCatching { OffsetDateTime.parse(value).toInstant() }
            .recoverCatching { LocalDateTime.parse(value).atZone(seoulZone).toInstant() }
            .getOrThrow()
    }

    /**
     * 일정 삭제 유스케이스.
     * 복구 가능성을 남기기 위해 실제 삭제가 아니라 deleted flag를 변경한다.
     */
    @Transactional
    fun deleteSchedule(
        memberId: Long,
        scheduleId: Long,
        presentedSessionGeneration: Long,
    ) {
        val current = scheduleService.getScheduleDetail(memberId, scheduleId)
        val previewNotificationMemberIds =
            scheduleTravelPlanService?.findNotificationEnabledMemberIds(scheduleId).orEmpty()
        val editFence = schedulePushJobService.lockForScheduleEdit(
            scheduleId = scheduleId,
            requiredMemberIds =
                setOf(memberId, current.ownerMemberId ?: memberId) + previewNotificationMemberIds,
            actorMemberId = memberId,
            presentedSessionGeneration = presentedSessionGeneration,
        )
        scheduleService.lockForNotificationEdit(memberId, scheduleId)
        scheduleTravelPlanService?.requireNotificationMembersWithinFence(
            scheduleId,
            editFence.lockedMemberIds,
        )
        scheduleService.deleteSchedule(memberId, scheduleId)
        scheduleTrustTelemetryCleanupService?.deleteForSchedule(scheduleId)
        schedulePushJobService.cancelByScheduleId(scheduleId)
    }

    /**
     * 사용자가 푸시의 "지금 출발" 액션을 선택했을 때 더 이상의 출발 알림을 중지한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun markDeparted(
        memberId: Long,
        scheduleId: Long,
        idempotencyKey: String? = null,
        presentedSessionGeneration: Long,
    ): ScheduleDto {
        if (idempotencyKey != null) {
            return notificationActionIdempotencyService.departNow(
                memberId,
                scheduleId,
                idempotencyKey,
                presentedSessionGeneration,
            )
        }
        val departureMemberFence = scheduleDepartureStatusService.lockNotificationActionMembers(
            memberId,
            scheduleId,
            presentedSessionGeneration,
        )
        scheduleService.getScheduleDetail(memberId, scheduleId)

        scheduleDepartureStatusService.markDeparted(
            memberId,
            scheduleId,
            departureMemberFence,
        )
        scheduleTravelPlanService?.disableNotification(memberId, scheduleId)
        schedulePushJobService.cancelByScheduleIdAndMemberId(
            scheduleId,
            memberId,
            liveActivityEndReason = "DEPARTED",
        )

        val updated = scheduleService.markDeparted(memberId, scheduleId)

        return scheduleDepartureStatusService.attachDepartureParticipants(memberId, updated)
    }

    /**
     * 사용자가 푸시의 "5분 뒤 다시 알림" 액션을 선택했을 때 출발 알림 job을 다시 깨운다.
     */
    @Transactional
    fun snoozeDepartureReminder(
        memberId: Long,
        scheduleId: Long,
        idempotencyKey: String? = null,
        presentedSessionGeneration: Long,
    ) {
        if (idempotencyKey != null) {
            notificationActionIdempotencyService.snooze(
                memberId,
                scheduleId,
                idempotencyKey,
                presentedSessionGeneration,
            )
            return
        }
        memberService.getActiveMemberForUpdate(memberId, presentedSessionGeneration)
        // A stale participant job can outlive a dormant share row. Re-resolve the schedule
        // through the authoritative availability/access policy before mutating that job.
        scheduleService.getScheduleDetail(memberId, scheduleId)
        schedulePushJobService.snoozeDepartureReminder(memberId, scheduleId)
    }

    /**
     * 전체 일정 목록 유스케이스.
     * 동기화나 단순 리스트 화면처럼 범위 제한 없이 사용자의 활성 일정을 가져올 때 쓴다.
     */
    fun getScheduleList(memberId: Long): List<ScheduleDto> {
        val values = scheduleService.getScheduleList(memberId)
        return startReminders?.attachAll(memberId, values) ?: values
    }

    /**
     * 일정 상세 조회 유스케이스.
     * 일정 편집 화면 진입 시 최신 저장 상태를 가져온다.
     */
    fun getScheduleDetail(memberId: Long, scheduleId: Long): ScheduleDto {
        val withDeparture = scheduleDepartureStatusService.attachDepartureParticipants(
            currentMemberId = memberId,
            scheduleDto = scheduleService.getScheduleDetail(memberId, scheduleId),
        )
        val result = scheduleTravelPlanService?.attachOverview(memberId, withDeparture) ?: withDeparture
        return startReminders?.attach(memberId, result) ?: result
    }

    /**
     * 캘린더 범위 조회 유스케이스.
     * 월간/주간 캘린더가 화면에 표시하는 날짜 범위와 겹치는 일정을 가져온다.
     */
    fun getCalendarScheduleList(memberId: Long, startAt: String, endAt: String): List<ScheduleDto> {
        val values = scheduleService.getCalendarScheduleList(memberId, startAt, endAt)
        return startReminders?.attachAll(memberId, values) ?: values
    }

    fun getCalendarCacheRevision(memberId: Long): Long =
        scheduleService.getCalendarCacheRevision(memberId)

    /**
     * 하루 일정 조회 유스케이스.
     * 사용자가 캘린더에서 선택한 날짜의 타임라인/하단 리스트를 구성한다.
     */
    fun getDailyScheduleList(memberId: Long, date: String): List<ScheduleDto> {
        val values = scheduleService.getDailyScheduleList(memberId, date)
        return startReminders?.attachAll(memberId, values) ?: values
    }

    /**
     * 다가오는 일정 조회 유스케이스.
     * 홈 화면, 알림 준비, 다음 일정 카드에서 현재 이후 일정을 제한 개수만 가져온다.
     */
    fun getUpcomingScheduleList(memberId: Long, fromAt: String?, limit: Int?): List<ScheduleDto> {
        val values = scheduleService.getUpcomingScheduleList(memberId, fromAt, limit)
        return startReminders?.attachAll(memberId, values) ?: values
    }

    /**
     * 일정 검색/필터 유스케이스.
     * 제목, 장소, 메모 키워드와 카테고리/기간 조건으로 일정 목록을 좁힌다.
     */
    fun searchScheduleList(
        memberId: Long,
        keyword: String?,
        categoryId: String?,
        startAt: String?,
        endAt: String?,
        limit: Int? = null,
        calendarScope: String? = null,
    ): List<ScheduleDto> {
        val values = scheduleService.searchScheduleList(memberId, keyword, categoryId, startAt, endAt, limit, calendarScope)
        return startReminders?.attachAll(memberId, values) ?: values
    }

    /**
     * 출발 준비 일정 조회 유스케이스.
     * NoLate의 핵심 기능인 이동 시간/경로 기반 출발 알림 후보 일정을 가져온다.
     */
    fun getDepartureReadyScheduleList(memberId: Long, fromAt: String?, toAt: String?): List<ScheduleDto> {
        return scheduleService.getDepartureReadyScheduleList(memberId, fromAt, toAt)
    }
}

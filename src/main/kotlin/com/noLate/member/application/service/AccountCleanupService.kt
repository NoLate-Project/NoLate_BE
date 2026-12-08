package com.noLate.member.application.service

import com.noLate.favorite.infrastructure.FavoritePlaceCategoryRepository
import com.noLate.favorite.infrastructure.FavoritePlaceRepository
import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberConsentRepository
import com.noLate.member.infrastructure.MemberProfileRepository
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.member.infrastructure.MemberSettingRepository
import com.noLate.notification.application.service.NotificationTokenRetirementService
import com.noLate.notification.infrastructure.AppNotificationRepository
import com.noLate.notification.infrastructure.DepartureAlarmFireEventRepository
import com.noLate.notification.infrastructure.DepartureAlarmPresentationAssignmentRepository
import com.noLate.notification.infrastructure.DepartureAlarmScheduleReceiptRepository
import com.noLate.notification.infrastructure.PushDeliveryRepository
import com.noLate.notification.infrastructure.PushSendHistoryRepository
import com.noLate.notification.liveactivity.application.LiveActivityLifecyclePublisher
import com.noLate.notification.liveactivity.infrastructure.ScheduleLiveActivityRepository
import com.noLate.performance.application.NavigationPerformanceService
import com.noLate.performance.application.InteractionPerformanceService
import com.noLate.routehistory.infrastructure.RecentRoutePlaceRepository
import com.noLate.schedule.infrastructure.ScheduleCategoryRepository
import com.noLate.schedule.infrastructure.ScheduleCategoryShareRepository
import com.noLate.schedule.infrastructure.ScheduleCalendarRepository
import com.noLate.schedule.infrastructure.ScheduleCalendarMemberRepository
import com.noLate.schedule.infrastructure.ScheduleDepartureStatusRepository
import com.noLate.schedule.infrastructure.ScheduleEtaAccuracyObservationRepository
import com.noLate.schedule.infrastructure.DepartureAlarmSyncStateRepository
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import com.noLate.schedule.infrastructure.ScheduleNotificationActionReceiptRepository
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleRouteSetupReminderRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationAcceptanceRepository
import com.noLate.schedule.infrastructure.ScheduleShareRepository
import com.noLate.schedule.infrastructure.ScheduleTravelPlanRepository
import com.noLate.schedule.application.cache.ScheduleCalendarCacheInvalidationEvent
import com.noLate.schedule.application.service.ScheduleTravelAccessCleanupService
import com.noLate.schedule.application.service.DepartureAlarmSyncService
import com.noLate.schedule.application.service.QuickScheduleReliabilityTelemetryService
import com.noLate.schedule.domain.ScheduleCalendarMemberStatus
import com.noLate.schedule.domain.ScheduleCalendarRole
import com.noLate.schedule.domain.ScheduleCalendarStatus
import com.noLate.schedule.domain.ScheduleShareStatus
import com.noLate.sharing.infrastructure.SharingMemberBlockRepository
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

data class AccountWithdrawalFence(
    val member: Member,
    val ownedScheduleIds: Set<Long>,
    val lockedMemberIds: Set<Long>,
    /** 일정이 하나도 없는 category까지 포함한 owner category별 frozen share recipient. */
    val ownedCategoryShareTargets: Map<Long, Set<Long>> = emptyMap(),
)

/** 계정 경계를 넘을 수 있는 인증/기기/사용자 데이터를 한 트랜잭션에서 정리한다. */
@Service
class AccountCleanupService(
    private val memberRepository: MemberRepository,
    private val tokenRetirementService: NotificationTokenRetirementService,
    private val pushDeliveryRepository: PushDeliveryRepository,
    private val pushHistoryRepository: PushSendHistoryRepository,
    private val appNotificationRepository: AppNotificationRepository,
    private val pushJobRepository: SchedulePushJobRepository,
    private val routeSetupReminderRepository: ScheduleRouteSetupReminderRepository,
    private val departureStatusRepository: ScheduleDepartureStatusRepository,
    private val travelPlanRepository: ScheduleTravelPlanRepository,
    private val scheduleShareRepository: ScheduleShareRepository,
    private val categoryShareRepository: ScheduleCategoryShareRepository,
    private val calendarRepository: ScheduleCalendarRepository,
    private val calendarMemberRepository: ScheduleCalendarMemberRepository,
    private val invitationRepository: ScheduleShareInvitationRepository,
    private val invitationAcceptanceRepository: ScheduleShareInvitationAcceptanceRepository,
    private val scheduleRepository: ScheduleRepository,
    private val categoryRepository: ScheduleCategoryRepository,
    private val favoriteRepository: FavoritePlaceRepository,
    private val favoriteCategoryRepository: FavoritePlaceCategoryRepository,
    private val recentRoutePlaceRepository: RecentRoutePlaceRepository,
    private val memberSettingRepository: MemberSettingRepository,
    private val memberProfileRepository: MemberProfileRepository,
    private val memberConsentRepository: MemberConsentRepository,
    private val notificationActionReceiptRepository: ScheduleNotificationActionReceiptRepository,
    private val travelAccessCleanupService: ScheduleTravelAccessCleanupService,
    private val eventPublisher: ApplicationEventPublisher,
    private val departureAlarmSyncStateRepository: DepartureAlarmSyncStateRepository,
    private val etaAccuracyObservationRepository: ScheduleEtaAccuracyObservationRepository,
    private val departureAlarmFireEventRepository: DepartureAlarmFireEventRepository,
    private val departureAlarmScheduleReceiptRepository: DepartureAlarmScheduleReceiptRepository,
    private val departureAlarmPresentationAssignmentRepository:
        DepartureAlarmPresentationAssignmentRepository? = null,
    private val departureAlarmSyncService: DepartureAlarmSyncService? = null,
    private val sharingMemberBlockRepository: SharingMemberBlockRepository? = null,
    private val quickScheduleReliabilityTelemetryService: QuickScheduleReliabilityTelemetryService? = null,
    private val navigationPerformanceService: NavigationPerformanceService? = null,
    private val interactionPerformanceService: InteractionPerformanceService? = null,
    private val scheduleLiveActivityRepository: ScheduleLiveActivityRepository? = null,
    private val liveActivityLifecyclePublisher: LiveActivityLifecyclePublisher? = null,
    private val journeySessionRepository: com.noLate.journey.infrastructure.JourneyGuidanceSessionRepository? = null,
    private val automaticJourneyRepository: com.noLate.journey.infrastructure.AutomaticJourneyPreparationRepository? = null,
    private val journeyActivityRepository: com.noLate.journey.infrastructure.JourneyActivityLaneRepository? = null,
    private val startReminderSettings: com.noLate.schedule.infrastructure.ScheduleStartReminderRepository? = null,
    private val supportInquiries: com.noLate.admin.InquiryRepository? = null,
    private val walkingSnapshotRepository: com.noLate.journey.infrastructure.JourneyWalkingSnapshotRepository? = null,
) {
    /**
     * Owner withdrawal and participant mutation share one member-row order. The first scan is only
     * a candidate snapshot; all owner/recipient rows are then locked by ascending ID and the scope
     * is re-read. A newly committed participant outside that frozen set aborts the transaction
     * instead of acquiring a lower member lock after schedule/source locks.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun lockWithdrawalFence(
        memberId: Long,
        presentedSessionGeneration: Long,
    ): AccountWithdrawalFence {
        val preview = snapshotOwnedNotificationScope(memberId)
        val memberIdsToLock = (preview.affectedMemberIds + memberId).toSortedSet()
        val lockedById = memberRepository.findAllByIdsForUpdate(memberIdsToLock)
            .associateBy { requireNotNull(it.id) }
        val member = lockedById[memberId]
            ?.takeUnless { it.deleted }
            ?: throw BusinessException(
                ErrorCode.INVALID_TOKEN,
                "종료되었거나 존재하지 않는 로그인 세션입니다.",
            )
        if (member.sessionGeneration != presentedSessionGeneration) {
            throw BusinessException(ErrorCode.INVALID_TOKEN, "종료된 로그인 세션입니다.")
        }

        // Calendar ownership changes/archive also lock the owner member before the calendar row.
        // Therefore this read under the member lock is a stable linearization point: an ACTIVE
        // owner must transfer or archive before account withdrawal can continue.
        if (
            calendarRepository
                .findAllByOwnerMemberIdAndStatusAndDeletedFalseOrderByIdAsc(
                    memberId,
                    ScheduleCalendarStatus.ACTIVE,
                )
                .isNotEmpty()
        ) {
            throw BusinessException(
                ErrorCode.INVALID_STATE,
                "활성 공유 캘린더의 소유권을 이전하거나 캘린더를 보관한 뒤 탈퇴할 수 있습니다.",
            )
        }

        val current = snapshotOwnedNotificationScope(memberId)
        if (current.affectedMemberIds.any { it !in memberIdsToLock }) {
            throw ConcurrencyFailureException(
                "Account withdrawal participant scope changed while acquiring the member fence.",
            )
        }
        return AccountWithdrawalFence(
            member = member,
            ownedScheduleIds = preview.ownedScheduleIds + current.ownedScheduleIds,
            lockedMemberIds = memberIdsToLock,
            ownedCategoryShareTargets =
                (preview.ownedCategoryShareTargets.keys +
                    current.ownedCategoryShareTargets.keys)
                    .associateWith { categoryId ->
                        (
                            preview.ownedCategoryShareTargets[categoryId].orEmpty() +
                                current.ownedCategoryShareTargets[categoryId].orEmpty()
                            ).toSortedSet()
                    },
        )
    }

    /**
     * Compatibility entry point for internal tests and non-controller lifecycle callers. Public
     * withdrawal obtains this fence before password/session mutation through MemberUseCase.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun withdraw(member: Member) {
        val memberId = requireNotNull(member.id)
        withdraw(lockWithdrawalFence(memberId, member.sessionGeneration))
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun withdraw(fence: AccountWithdrawalFence) {
        val lockedMember = fence.member
        val memberId = requireNotNull(lockedMember.id)
        if (lockedMember.deleted) return

        // Calendar mutations use member -> calendar -> membership. Withdrawal must follow the same
        // order instead of bulk-deleting memberships after it has already touched schedule/outbox
        // rows. The member fence makes this preview stable against add/remove/leave, then calendar
        // and membership rows are locked in deterministic order and ordinary participants leave
        // with an auditable terminal state.
        leaveActiveCalendarMemberships(memberId)

        // All affected recipients are locked before schedule-bound state. Removing participant
        // rows first guarantees that deleting the owner schedule cannot leave a live job/outbox
        // that a restarted worker redrives.
        if (fence.ownedScheduleIds.isNotEmpty()) {
            journeySessionRepository?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            automaticJourneyRepository?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            journeyActivityRepository?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            walkingSnapshotRepository?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            fence.ownedScheduleIds.sorted().forEach {
                // Persisted in this cleanup transaction before schedule-bound ETA/job sources are
                // deleted. Recovery therefore ends every participant card after a process stop.
                liveActivityLifecyclePublisher?.endSchedule(
                    it,
                    "SCHEDULE_OWNER_WITHDRAWAL",
                )
                departureAlarmSyncService?.cancelAllForSchedule(it)
            }
            notificationActionReceiptRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            etaAccuracyObservationRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            departureAlarmFireEventRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            departureAlarmScheduleReceiptRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            departureAlarmPresentationAssignmentRepository
                ?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            startReminderSettings?.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            departureStatusRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            routeSetupReminderRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            travelPlanRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            pushJobRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            pushDeliveryRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            pushHistoryRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
            appNotificationRepository.deleteAllByScheduleIdIn(fence.ownedScheduleIds)
        }

        // Revoke category grants before evaluating the central access policy. The frozen target
        // members were locked with the owner before any category/source row, including categories
        // with no schedules, so their CATEGORY_SHARE_RECEIVED sources can be removed safely.
        scheduleShareRepository.deleteAllByOwnerMemberIdOrTargetMemberId(memberId, memberId)
        categoryShareRepository.deleteAllByOwnerMemberIdOrTargetMemberId(memberId, memberId)
        fence.ownedCategoryShareTargets.forEach { (categoryId, targetMemberIds) ->
            travelAccessCleanupService.cancelRevokedForCategory(categoryId, targetMemberIds)
        }
        // An EDITOR may own a schedule that was filed in the withdrawing member's shared
        // category. Preserve the editor's schedule and immutable display snapshot, but detach the
        // canonical category id before the owner category is deleted. Leaving the removed id in
        // place would create an application-level orphan (the legacy schema has no category FK)
        // and could later confuse a reused/backfilled access boundary.
        val withdrawingCategoryIds = fence.ownedCategoryShareTargets.keys
        if (withdrawingCategoryIds.isNotEmpty() && fence.ownedScheduleIds.isNotEmpty()) {
            val retainedParticipantSchedules = scheduleRepository
                .findAllById(fence.ownedScheduleIds)
                .filter {
                    !it.deleted &&
                        it.memberId != memberId &&
                        it.categoryId?.let(withdrawingCategoryIds::contains) == true
                }
            retainedParticipantSchedules.forEach { it.categoryId = null }
            if (retainedParticipantSchedules.isNotEmpty()) {
                scheduleRepository.saveAllAndFlush(retainedParticipantSchedules)
            }
        }

        // 이후 전역 순서는 member -> schedule source -> immutable source ->
        // delivery/history -> device ownership이다.
        pushJobRepository.deleteAllByMemberId(memberId)
        routeSetupReminderRepository.deleteAllByMemberId(memberId)
        appNotificationRepository.deleteAllByMemberId(memberId)
        pushDeliveryRepository.deleteAllByMemberId(memberId)
        pushHistoryRepository.deleteAllByMemberId(memberId)
        // Withdrawal queued ActivityKit END before this cleanup transaction. Keep its minimal
        // state/outbox and reserved FCM route until provider completion; the bounded terminal
        // cleanup worker removes them afterwards. Deleting here would strand a lock-screen card.
        notificationActionReceiptRepository.deleteAllByMemberId(memberId)
        etaAccuracyObservationRepository.deleteAllByMemberId(memberId)
        departureAlarmFireEventRepository.deleteAllByMemberId(memberId)
        departureAlarmScheduleReceiptRepository.deleteAllByMemberId(memberId)
        departureAlarmPresentationAssignmentRepository?.deleteAllByMemberId(memberId)
        departureStatusRepository.deleteAllByMemberId(memberId)
        startReminderSettings?.deleteAllByMemberId(memberId)
        travelPlanRepository.deleteAllByMemberId(memberId)
        journeySessionRepository?.deleteAllByMemberId(memberId)
        automaticJourneyRepository?.deleteAllByMemberId(memberId)
        journeyActivityRepository?.deleteAllByMemberId(memberId)
        walkingSnapshotRepository?.deleteAllByMemberId(memberId)
        departureAlarmSyncStateRepository.deleteAllByMemberId(memberId)
        quickScheduleReliabilityTelemetryService?.deleteForMember(memberId)
        navigationPerformanceService?.deleteForMember(memberId)
        interactionPerformanceService?.deleteForMember(memberId)
        val ownedInvitationIds = invitationRepository
            .findAllByOwnerMemberIdAndDeletedFalseOrderByIdDesc(memberId)
            .mapNotNull { it.id }
        if (ownedInvitationIds.isNotEmpty()) {
            invitationAcceptanceRepository.deleteAllByInvitationIdIn(ownedInvitationIds)
        }
        invitationAcceptanceRepository.deleteAllByMemberId(memberId)
        invitationRepository.deleteAllByOwnerMemberId(memberId)

        // member_id is creator/audit identity for schedules and categories inside another
        // member's category or shared calendar. Withdrawing an editor must remove only their
        // personal state, not the container owner's content.
        scheduleRepository.deleteAll(findResourceOwnedAuthoredSchedules(memberId))
        categoryRepository.deleteAll(
            categoryRepository.findAllByMemberId(memberId).filter { it.calendarId == null },
        )
        favoriteRepository.deleteAll(favoriteRepository.findAllByMemberId(memberId))
        favoriteCategoryRepository.deleteAll(favoriteCategoryRepository.findAllByMemberId(memberId))
        recentRoutePlaceRepository.deleteAll(recentRoutePlaceRepository.findAllByMemberId(memberId))
        supportInquiries?.deleteByMemberId(memberId)
        memberProfileRepository.deleteByMemberId(memberId)
        memberSettingRepository.deleteAllByMemberId(memberId)
        memberConsentRepository.deleteAllByMemberId(memberId)
        tokenRetirementService.retireAllByMember(memberId)
        // 신고 기록은 운영 검토와 오남용 감사를 위해 보존하되, 탈퇴 회원을 포함한 차단
        // 관계는 더 이상 유효한 계정 관계가 아니므로 양방향 모두 물리적으로 정리한다.
        sharingMemberBlockRepository
            ?.deleteAllByBlockerMemberIdOrBlockedMemberId(memberId, memberId)
        // 회원 row는 감사/참조 안정성을 위해 남기되 재식별 정보를 제거하고 인증을 차단한다.
        lockedMember.name = "탈퇴 회원"
        lockedMember.email = "deleted-$memberId-${UUID.randomUUID()}@deleted.invalid"
        lockedMember.password = ""
        lockedMember.snsId = null
        lockedMember.tokensValidAfter = java.time.Instant.now()
        lockedMember.softDelete()
        // Schedule-scoped bulk cleanup deliberately clears the persistence context so hidden
        // departure-alarm CANCEL controls can survive without stale notification entities.
        // The withdrawal-fenced member may therefore be detached by this point; merge and flush
        // the terminal account state explicitly instead of relying on dirty checking.
        memberRepository.saveAndFlush(lockedMember)
        // 일정 삭제, 직접/카테고리 공유 제거, 캘린더 탈퇴를 같은 transaction에서 마친 뒤
        // frozen participant 전체의 durable revision을 BEFORE_COMMIT listener가 올린다.
        eventPublisher.publishEvent(
            ScheduleCalendarCacheInvalidationEvent(
                memberIds = fence.lockedMemberIds,
                reason = "account-withdrawn",
            )
        )
    }

    private fun leaveActiveCalendarMemberships(memberId: Long) {
        val calendarIds = calendarMemberRepository
            .findAllByMemberIdAndStatusAndDeletedFalseOrderByIdAsc(
                memberId,
                ScheduleCalendarMemberStatus.ACTIVE,
            )
            .map { it.calendarId }
            .distinct()
            .sorted()
        if (calendarIds.isEmpty()) return

        val calendarsById = calendarRepository.findAllForUpdate(calendarIds)
            .associateBy { requireNotNull(it.id) }
        val memberships = calendarIds.mapNotNull { calendarId ->
            calendarMemberRepository.findForUpdate(calendarId, memberId)
                ?.takeIf {
                    !it.deleted &&
                        it.status == ScheduleCalendarMemberStatus.ACTIVE
                }
        }
        val stillOwnedActiveCalendar = memberships.firstOrNull { membership ->
            val calendar = calendarsById[membership.calendarId]
            calendar != null &&
                !calendar.deleted &&
                calendar.status == ScheduleCalendarStatus.ACTIVE &&
                (
                    calendar.ownerMemberId == memberId ||
                        membership.role == ScheduleCalendarRole.OWNER
                    )
        }
        if (stillOwnedActiveCalendar != null) {
            throw BusinessException(
                ErrorCode.INVALID_STATE,
                "활성 공유 캘린더의 소유권을 이전하거나 캘린더를 보관한 뒤 탈퇴할 수 있습니다.",
            )
        }

        memberships.forEach { it.leave() }
        calendarMemberRepository.saveAllAndFlush(memberships)
    }

    private fun snapshotOwnedNotificationScope(memberId: Long): OwnedNotificationScope {
        val ownedCategoryIds = categoryRepository.findAllByMemberId(memberId)
            .asSequence()
            // In a shared calendar member_id records who created the row; the calendar owner is
            // the resource owner. Editor withdrawal must not delete or clean that category.
            .filter { it.calendarId == null }
            .mapNotNull { it.id }
            .toSortedSet()
        val categorySchedules = ownedCategoryIds.flatMap { categoryId ->
            scheduleRepository
                .findAllByCategoryIdIncludingSnapshotAndDeletedFalseOrderByIdAsc(categoryId)
        }
        // An EDITOR can create a schedule whose member_id is the editor while its category belongs
        // to the withdrawing owner. The category is still the disappearing access boundary, so
        // every schedule linked to an owned category must be included in the notification cleanup
        // scope even though the editor's schedule row itself remains their data.
        // Account deletion is stronger than the ordinary active-schedule view. A schedule that
        // was soft-deleted earlier can still have participant jobs, action/departure rows and
        // immutable notification payload/history. Include every physically owned row so those
        // recipients are part of the frozen member fence and all dependent data is removed before
        // the owner schedule is physically deleted. Category-linked editor schedules keep the
        // existing active-only policy because their schedule row survives this withdrawal.
        val ownedSchedules = findResourceOwnedAuthoredSchedules(memberId)
        val schedules = (ownedSchedules + categorySchedules)
            .distinctBy { it.id }
            .sortedBy { it.id }
        val scheduleIds = schedules.mapNotNull { it.id }.toSortedSet()
        val affectedMemberIds = linkedSetOf(memberId)
        schedules.mapTo(affectedMemberIds) { it.memberId }
        if (scheduleIds.isNotEmpty()) {
            scheduleShareRepository
                .findAllByScheduleIdInAndStatusAndDeletedFalseOrderByScheduleIdAscIdAsc(
                    scheduleIds,
                    ScheduleShareStatus.ACTIVE,
                )
                .mapTo(affectedMemberIds) { it.targetMemberId }
        }

        val scheduleCategoryIds = schedules
            .mapNotNull { it.categoryId ?: it.categorySnapshot?.categoryId?.toLongOrNull() }
        val categoryIdsForScope = (ownedCategoryIds + scheduleCategoryIds).toSortedSet()
        val categoryShares = if (categoryIdsForScope.isEmpty()) {
            emptyList()
        } else {
            categoryShareRepository
                .findAllByCategoryIdInAndDeletedFalseOrderByCategoryIdAscIdAsc(categoryIdsForScope)
        }
        categoryShares.mapTo(affectedMemberIds) { it.targetMemberId }
        val ownedCategoryShareTargets = ownedCategoryIds.associateWith { categoryId ->
            categoryShares.asSequence()
                .filter { it.categoryId == categoryId }
                .map { it.targetMemberId }
                .toSortedSet()
        }

        val calendarIds = schedules.mapNotNull { it.calendarId }.distinct()
        if (calendarIds.isNotEmpty()) {
            calendarMemberRepository
                .findAllByCalendarIdInAndStatusAndDeletedFalseOrderByCalendarIdAscIdAsc(calendarIds)
                .mapTo(affectedMemberIds) { it.memberId }
        }

        if (scheduleIds.isNotEmpty()) {
            pushJobRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            routeSetupReminderRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            travelPlanRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            departureStatusRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            notificationActionReceiptRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            appNotificationRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            pushDeliveryRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            pushHistoryRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            departureAlarmFireEventRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            departureAlarmScheduleReceiptRepository.findDistinctMemberIdsByScheduleIdIn(scheduleIds)
                .forEach(affectedMemberIds::add)
            scheduleIds.forEach { scheduleId ->
                scheduleLiveActivityRepository?.findMemberIdsByScheduleId(scheduleId)
                    ?.forEach(affectedMemberIds::add)
            }
            scheduleIds.forEach { scheduleId ->
                departureAlarmSyncStateRepository
                    .findAllByScheduleIdOrderByMemberIdAsc(scheduleId)
                    .mapTo(affectedMemberIds) { it.memberId }
            }
        }

        return OwnedNotificationScope(
            ownedScheduleIds = scheduleIds,
            affectedMemberIds = affectedMemberIds.toSortedSet(),
            ownedCategoryShareTargets = ownedCategoryShareTargets,
        )
    }

    /**
     * Returns authored rows for which the withdrawing member is also the current resource owner.
     * A populated container id is authoritative: missing/deleted parents do not silently turn an
     * editor-authored row back into standalone author-owned content.
     */
    private fun findResourceOwnedAuthoredSchedules(memberId: Long): List<com.noLate.schedule.domain.Schedule> {
        val authored = scheduleRepository.findAllOwnedIncludingDeletedOrderByIdAsc(memberId)
        if (authored.isEmpty()) return emptyList()
        val categoryIds = authored.mapNotNull {
            it.categoryId ?: it.categorySnapshot?.categoryId?.toLongOrNull()
        }.distinct()
        val categoriesById = categoryRepository.findAllById(categoryIds)
            .associateBy { requireNotNull(it.id) }
        val effectiveCalendarIds = authored.mapNotNull { schedule ->
            schedule.calendarId ?: (
                schedule.categoryId ?: schedule.categorySnapshot?.categoryId?.toLongOrNull()
                )?.let(categoriesById::get)?.calendarId
        }.distinct()
        val calendarsById = calendarRepository.findAllById(effectiveCalendarIds)
            .filterNot { it.deleted }
            .associateBy { requireNotNull(it.id) }

        return authored.filter { schedule ->
            val rawCategoryId = schedule.categoryId
                ?: schedule.categorySnapshot?.categoryId?.toLongOrNull()
            val category = rawCategoryId?.let(categoriesById::get)
            val effectiveCalendarId = schedule.calendarId ?: category?.calendarId
            when {
                effectiveCalendarId != null ->
                    calendarsById[effectiveCalendarId]?.ownerMemberId == memberId
                rawCategoryId != null -> category?.memberId == memberId
                else -> schedule.memberId == memberId
            }
        }
    }
}

private data class OwnedNotificationScope(
    val ownedScheduleIds: Set<Long>,
    val affectedMemberIds: Set<Long>,
    val ownedCategoryShareTargets: Map<Long, Set<Long>>,
)

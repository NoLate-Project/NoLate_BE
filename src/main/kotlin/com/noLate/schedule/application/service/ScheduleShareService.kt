package com.noLate.schedule.application.service

import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.schedule.application.cache.ScheduleCalendarCacheInvalidationEvent
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.schedule.domain.ScheduleCategory
import com.noLate.schedule.domain.ScheduleCategoryShare
import com.noLate.schedule.domain.ScheduleCalendarMemberDto
import com.noLate.schedule.domain.ScheduleCalendarMemberStatus
import com.noLate.schedule.domain.ScheduleCalendarRole
import com.noLate.schedule.domain.ScheduleCalendarStatus
import com.noLate.schedule.domain.ScheduleShare
import com.noLate.schedule.domain.ScheduleShareContentMode
import com.noLate.schedule.domain.ScheduleShareDto
import com.noLate.schedule.domain.ScheduleShareInboxDto
import com.noLate.schedule.domain.ScheduleShareInboxItemDto
import com.noLate.schedule.domain.ScheduleShareInvitation
import com.noLate.schedule.domain.ScheduleShareInvitationAcceptance
import com.noLate.schedule.domain.ScheduleShareInvitationPreviewDto
import com.noLate.schedule.domain.ScheduleShareInvitationAcceptDto
import com.noLate.schedule.domain.ScheduleShareInvitationDto
import com.noLate.schedule.domain.ScheduleShareInvitationStatus
import com.noLate.schedule.domain.ScheduleShareInvitationSummaryDto
import com.noLate.schedule.domain.ScheduleShareOutboxDto
import com.noLate.schedule.domain.ScheduleShareOutboxItemDto
import com.noLate.schedule.domain.ScheduleSharePermission
import com.noLate.schedule.domain.ScheduleShareResourceType
import com.noLate.schedule.domain.ScheduleShareStatus
import com.noLate.schedule.infrastructure.ScheduleCategoryRepository
import com.noLate.schedule.infrastructure.ScheduleCategoryShareRepository
import com.noLate.schedule.infrastructure.ScheduleCalendarMemberRepository
import com.noLate.schedule.infrastructure.ScheduleCalendarRepository
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationAcceptanceRepository
import com.noLate.schedule.infrastructure.ScheduleShareRepository
import com.noLate.sharing.application.SharingBlockPolicy
import com.noLate.sharing.application.SharingMutationRateLimiter
import com.noLate.sharing.application.SharingMutationScope
import jakarta.transaction.Transactional
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

@Service
class ScheduleShareService(
    private val scheduleRepository: ScheduleRepository,
    private val scheduleShareRepository: ScheduleShareRepository,
    private val categoryRepository: ScheduleCategoryRepository,
    private val categoryShareRepository: ScheduleCategoryShareRepository,
    private val invitationRepository: ScheduleShareInvitationRepository,
    private val invitationAcceptanceRepository: ScheduleShareInvitationAcceptanceRepository,
    private val memberRepository: MemberRepository,
    private val eventPublisher: ApplicationEventPublisher = ApplicationEventPublisher { _ -> },
    private val clock: Clock = Clock.systemUTC(),
    private val tokenGenerator: ShareInvitationTokenGenerator = SecureShareInvitationTokenGenerator(),
    private val calendarRepository: ScheduleCalendarRepository? = null,
    private val calendarMemberRepository: ScheduleCalendarMemberRepository? = null,
    private val calendarService: ScheduleCalendarService? = null,
    private val travelAccessCleanupService: ScheduleTravelAccessCleanupService? = null,
    private val mutationFenceObserver: ScheduleShareMutationFenceObserver? = null,
    private val sharingAvailabilityPolicy: ScheduleSharingAvailabilityPolicy,
    private val sharingBlockPolicy: SharingBlockPolicy? = null,
    private val sharingMutationRateLimiter: SharingMutationRateLimiter? = null,
) {

    @Transactional
    fun getShareInbox(memberId: Long): ScheduleShareInboxDto {
        sharingAvailabilityPolicy.requireEnabled()
        val rawScheduleShares = scheduleShareRepository
            .findAllByTargetMemberIdAndStatusAndDeletedFalseOrderByIdDesc(
                targetMemberId = memberId,
                status = ScheduleShareStatus.ACTIVE,
            )
        val rawCategoryShares = categoryShareRepository
            .findAllByTargetMemberIdAndStatusAndDeletedFalseOrderByIdDesc(
                targetMemberId = memberId,
                status = ScheduleShareStatus.ACTIVE,
            )
        val rawCalendarMemberships = calendarMemberRepository
            ?.findAllByMemberIdAndStatusAndDeletedFalseOrderByIdAsc(memberId)
            ?.filter { it.role != ScheduleCalendarRole.OWNER }
            .orEmpty()
        val calendarOwnersById = calendarRepository
            ?.findAllById(rawCalendarMemberships.map { it.calendarId })
            ?.associate { requireNotNull(it.id) to it.ownerMemberId }
            .orEmpty()
        val blockedOwnerIds = sharingBlockPolicy?.blockedCounterpartIds(
            memberId,
            rawScheduleShares.map { it.ownerMemberId } +
                rawCategoryShares.map { it.ownerMemberId } +
                calendarOwnersById.values,
        ).orEmpty()
        val scheduleShares = rawScheduleShares.filter { it.ownerMemberId !in blockedOwnerIds }
        val categoryShares = rawCategoryShares.filter { it.ownerMemberId !in blockedOwnerIds }
        val calendarMemberships = rawCalendarMemberships.filter {
            calendarOwnersById[it.calendarId] !in blockedOwnerIds
        }

        val scheduleResources = scheduleResources(scheduleShares.map { it.scheduleId })
        val categoryResources = categoryResources(categoryShares.map { it.categoryId })
        val calendarResources = if (calendarRepository != null) {
            calendarResources(calendarMemberships.map { it.calendarId })
        } else {
            emptyMap()
        }

        val ownerIds = buildSet {
            scheduleShares.mapTo(this) { it.ownerMemberId }
            categoryShares.mapTo(this) { it.ownerMemberId }
            calendarMemberships.mapNotNullTo(this) { calendarOwnersById[it.calendarId] }
        }
        val owners = ownerIds.associateWith { id ->
            memberRepository.findByIdAndDeletedFalse(id)?.let { owner ->
                InboxOwner(displayValue(owner.name), displayValue(owner.email))
            }
        }
        val receivedShares = buildList {
            scheduleShares.forEach { share ->
                val resource = scheduleResources[share.scheduleId]
                val owner = owners[share.ownerMemberId]
                add(
                    ScheduleShareInboxItemDto(
                        shareId = requireNotNull(share.id).toString(),
                        resourceType = ScheduleShareResourceType.SCHEDULE,
                        resourceId = share.scheduleId.toString(),
                        title = resource?.title ?: "삭제된 일정",
                        color = resource?.color,
                        ownerMemberId = share.ownerMemberId,
                        ownerName = owner?.name,
                        ownerEmail = owner?.email,
                        permission = share.permission,
                        contentMode = share.contentMode,
                        sharedAt = (share.createDt ?: share.createdAt)?.toString(),
                    )
                )
            }
            categoryShares.forEach { share ->
                val resource = categoryResources[share.categoryId]
                val owner = owners[share.ownerMemberId]
                add(
                    ScheduleShareInboxItemDto(
                        shareId = requireNotNull(share.id).toString(),
                        resourceType = ScheduleShareResourceType.CATEGORY,
                        resourceId = share.categoryId.toString(),
                        title = resource?.title ?: "삭제된 카테고리",
                        color = resource?.color,
                        ownerMemberId = share.ownerMemberId,
                        ownerName = owner?.name,
                        ownerEmail = owner?.email,
                        permission = share.permission,
                        contentMode = ScheduleShareContentMode.SCHEDULE_AND_TRAVEL,
                        sharedAt = (share.createDt ?: share.createdAt)?.toString(),
                    )
                )
            }
            calendarMemberships.forEach { membership ->
                val resource = calendarResources[membership.calendarId] ?: return@forEach
                val calendar = calendarRepository?.findById(membership.calendarId)?.orElse(null)
                    ?: return@forEach
                val owner = owners[calendar.ownerMemberId]
                add(
                    ScheduleShareInboxItemDto(
                        shareId = requireNotNull(membership.id).toString(),
                        resourceType = ScheduleShareResourceType.CALENDAR,
                        resourceId = membership.calendarId.toString(),
                        title = resource.title,
                        color = resource.color,
                        ownerMemberId = calendar.ownerMemberId,
                        ownerName = owner?.name,
                        ownerEmail = owner?.email,
                        permission = membership.role.toSharePermission(),
                        calendarRole = membership.role,
                        contentMode = calendar.defaultContentMode,
                        sharedAt = (membership.createDt ?: membership.createdAt)?.toString(),
                    )
                )
            }
        }.sortedByDescending { it.sharedAt ?: "" }

        return ScheduleShareInboxDto(
            // 링크 초대는 대상 사용자가 정해져 있지 않다.
            // 따라서 현재 링크 기반 모델에서는 "받은 대기 초대"를 서버가 inbox에 넣을 수 없다.
            // 향후 앱 ID/이메일 대상 초대를 추가하면 이 리스트에 채우면 된다.
            pendingInvitations = emptyList(),
            receivedShares = receivedShares,
        )
    }

    @Transactional
    fun getShareOutbox(ownerMemberId: Long): ScheduleShareOutboxDto {
        sharingAvailabilityPolicy.requireEnabled()
        val now = Instant.now(clock)
        val rawScheduleShares = scheduleShareRepository
            .findAllByOwnerMemberIdAndStatusAndDeletedFalseOrderByIdDesc(
                ownerMemberId = ownerMemberId,
                status = ScheduleShareStatus.ACTIVE,
            )
        val rawCategoryShares = categoryShareRepository
            .findAllByOwnerMemberIdAndStatusAndDeletedFalseOrderByIdDesc(
                ownerMemberId = ownerMemberId,
                status = ScheduleShareStatus.ACTIVE,
            )
        val ownedCalendars = calendarRepository
            ?.findAllByOwnerMemberIdAndStatusAndDeletedFalseOrderByIdAsc(ownerMemberId)
            .orEmpty()
        val blockedTargetIds = sharingBlockPolicy?.blockedCounterpartIds(
            ownerMemberId,
            rawScheduleShares.map { it.targetMemberId } + rawCategoryShares.map { it.targetMemberId } +
                calendarMemberRepository?.let { repository ->
                    ownedCalendars.flatMap { calendar ->
                        repository.findAllByCalendarIdAndStatusAndDeletedFalseOrderByIdAsc(requireNotNull(calendar.id))
                            .map { it.memberId }
                    }
                }.orEmpty(),
        ).orEmpty()
        val scheduleShares = rawScheduleShares.filter { it.targetMemberId !in blockedTargetIds }
        val categoryShares = rawCategoryShares.filter { it.targetMemberId !in blockedTargetIds }
        val calendarMembershipsByCalendarId = calendarMemberRepository
            ?.let { repository ->
                ownedCalendars.associate { calendar ->
                    val calendarId = requireNotNull(calendar.id)
                    calendarId to repository
                        .findAllByCalendarIdAndStatusAndDeletedFalseOrderByIdAsc(calendarId)
                        .filter { it.memberId != ownerMemberId && it.memberId !in blockedTargetIds }
                }
            }
            .orEmpty()
        val invitations = invitationRepository
            .findAllByOwnerMemberIdAndDeletedFalseOrderByIdDesc(ownerMemberId)
            .filter { it.effectiveStatus(now) == ScheduleShareInvitationStatus.PENDING }

        val scheduleResources = scheduleResources(
            scheduleShares.map { it.scheduleId } +
                invitations.filter { it.resourceType == ScheduleShareResourceType.SCHEDULE }.map { it.resourceId }
        )
        val categoryResources = categoryResources(
            categoryShares.map { it.categoryId } +
                invitations.filter { it.resourceType == ScheduleShareResourceType.CATEGORY }.map { it.resourceId }
        )
        val calendarResources = if (calendarRepository != null) {
            calendarResources(
                ownedCalendars.mapNotNull { it.id } +
                    invitations.filter { it.resourceType == ScheduleShareResourceType.CALENDAR }.map { it.resourceId }
            )
        } else {
            emptyMap()
        }

        val sharedResources = buildList {
            scheduleShares.groupBy { it.scheduleId }.forEach { (scheduleId, shares) ->
                val resource = scheduleResources[scheduleId]
                add(
                    ScheduleShareOutboxItemDto(
                        resourceType = ScheduleShareResourceType.SCHEDULE,
                        resourceId = scheduleId.toString(),
                        title = resource?.title ?: "삭제된 일정",
                        color = resource?.color,
                        shareCount = shares.size,
                        shares = shares
                            .sortedBy { requireNotNull(it.id) }
                            .map { share ->
                                share.toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
                            },
                    )
                )
            }
            categoryShares.groupBy { it.categoryId }.forEach { (categoryId, shares) ->
                val resource = categoryResources[categoryId]
                add(
                    ScheduleShareOutboxItemDto(
                        resourceType = ScheduleShareResourceType.CATEGORY,
                        resourceId = categoryId.toString(),
                        title = resource?.title ?: "삭제된 카테고리",
                        color = resource?.color,
                        shareCount = shares.size,
                        shares = shares
                            .sortedBy { requireNotNull(it.id) }
                            .map { share ->
                                share.toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
                            },
                    )
                )
            }
            ownedCalendars.forEach { calendar ->
                val calendarId = requireNotNull(calendar.id)
                val memberships = calendarMembershipsByCalendarId[calendarId].orEmpty()
                if (memberships.isEmpty()) return@forEach
                add(
                    ScheduleShareOutboxItemDto(
                        resourceType = ScheduleShareResourceType.CALENDAR,
                        resourceId = calendarId.toString(),
                        title = calendar.title,
                        color = calendar.color,
                        shareCount = memberships.size,
                        shares = memberships.map { membership ->
                            ScheduleShareDto(
                                id = requireNotNull(membership.id).toString(),
                                resourceId = calendarId.toString(),
                                ownerMemberId = ownerMemberId,
                                targetMemberId = membership.memberId,
                                targetEmail = memberRepository
                                    .findByIdAndDeletedFalse(membership.memberId)
                                    ?.email,
                                permission = membership.role.toSharePermission(),
                                contentMode = calendar.defaultContentMode,
                                status = ScheduleShareStatus.ACTIVE,
                                createdAt = (membership.createDt ?: membership.createdAt)?.toString(),
                                updatedAt = (membership.updateDt ?: membership.updatedAt)?.toString(),
                            )
                        },
                    )
                )
            }
        }.sortedWith(compareBy<ScheduleShareOutboxItemDto> { it.resourceType.name }.thenBy { it.title })

        val activeInvitations = invitations.map { invitation ->
            val resource = when (invitation.resourceType) {
                ScheduleShareResourceType.SCHEDULE -> scheduleResources[invitation.resourceId]
                ScheduleShareResourceType.CATEGORY -> categoryResources[invitation.resourceId]
                ScheduleShareResourceType.CALENDAR -> calendarResources[invitation.resourceId]
            }
            ScheduleShareInvitationSummaryDto(
                id = requireNotNull(invitation.id).toString(),
                resourceType = invitation.resourceType,
                resourceId = invitation.resourceId.toString(),
                title = resource?.title ?: when (invitation.resourceType) {
                    ScheduleShareResourceType.SCHEDULE -> "삭제된 일정"
                    ScheduleShareResourceType.CATEGORY -> "삭제된 카테고리"
                    ScheduleShareResourceType.CALENDAR -> "삭제된 공유 캘린더"
                },
                color = resource?.color,
                permission = invitation.permission,
                contentMode = invitation.contentMode,
                status = invitation.status,
                expiresAt = invitation.expiresAt.toString(),
                maxAcceptCount = invitation.maxAcceptCount,
                acceptedCount = invitation.acceptedCount,
            )
        }

        return ScheduleShareOutboxDto(
            sharedResources = sharedResources,
            activeInvitations = activeInvitations,
        )
    }

    /**
     * 개별 일정을 다른 회원에게 공유한다.
     *
     * 동시성 설계:
     * - 같은 owner/schedule에 대한 공유 생성 요청은 먼저 schedules row를 PESSIMISTIC_WRITE로 잠근다.
     * - 락이 걸린 동안 같은 schedule-target 조합을 다시 조회하므로 대부분의 중복 생성 경합은
     *   애플리케이션 레벨에서 "기존 row 재활성화/권한 갱신"으로 수렴한다.
     * - 그래도 배포 환경 차이, 락 타임아웃, 직접 SQL 유입 같은 예외 경로가 있을 수 있어
     *   DB에는 (schedule_id, target_member_id) 유니크 제약을 마지막 방어선으로 둔다.
     */
    @Transactional
    fun shareSchedule(
        ownerMemberId: Long,
        scheduleId: Long,
        targetEmail: String?,
        targetAppId: Long? = null,
        permission: ScheduleSharePermission,
        contentMode: ScheduleShareContentMode = ScheduleShareContentMode.SCHEDULE_AND_TRAVEL,
        presentedSessionGeneration: Long,
    ): ScheduleShareDto {
        sharingAvailabilityPolicy.requireEnabled()
        sharingMutationRateLimiter?.requirePermit(ownerMemberId, SharingMutationScope.DIRECT_SHARE)
        val normalizedPermission = validateGrantablePermission(permission)
        // Resolve only the immutable member id before the member-row fence. Loading a Member
        // entity here would put deleted=false in the persistence context; if target withdrawal
        // commits while this request waits, a later pessimistic-lock query could reuse that stale
        // managed instance and recreate an ACTIVE share after withdrawal cleanup.
        val targetMemberId = resolveTargetMemberId(targetEmail, targetAppId)
        mutationFenceObserver?.afterTargetPreview(
            ScheduleShareResourceType.SCHEDULE,
            scheduleId,
            targetMemberId,
        )
        val target = lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(targetMemberId),
        ).getValue(targetMemberId)
        sharingBlockPolicy?.requireInteractionAllowed(ownerMemberId, targetMemberId)

        val schedule = lockScheduleForShareManagement(scheduleId, ownerMemberId)

        val grant = grantScheduleShare(
            ownerMemberId = ownerMemberId,
            scheduleId = scheduleId,
            targetMember = target,
            permission = normalizedPermission,
            contentMode = contentMode,
        )

        publishShareGrantedIfNeeded(
            grant = grant,
            resourceType = ScheduleShareResourceType.SCHEDULE,
            resourceId = scheduleId,
            resourceTitle = schedule.title,
        )
        if (!grant.newlyActivated) {
            publishCalendarCacheInvalidation(grant.share.targetMemberId, "schedule-share-updated")
        }
        return grant.share
    }

    @Transactional
    fun updateScheduleShare(
        ownerMemberId: Long,
        scheduleId: Long,
        shareId: Long,
        permission: ScheduleSharePermission,
        contentMode: ScheduleShareContentMode? = null,
        presentedSessionGeneration: Long,
    ): ScheduleShareDto {
        sharingAvailabilityPolicy.requireEnabled()
        val normalizedPermission = validateGrantablePermission(permission)
        val preview = scheduleShareRepository.findByIdAndScheduleIdAndDeletedFalse(shareId, scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_NOT_FOUND)
        lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(preview.targetMemberId),
        )
        sharingBlockPolicy?.requireInteractionAllowed(ownerMemberId, preview.targetMemberId)
        lockScheduleForShareManagement(scheduleId, ownerMemberId)

        val share = scheduleShareRepository.findByIdAndScheduleIdAndDeletedFalse(shareId, scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_NOT_FOUND)
        share.ownerMemberId = ownerMemberId
        share.activate(normalizedPermission, contentMode ?: share.contentMode)
        val saved = scheduleShareRepository.saveAndFlush(share)
        publishCalendarCacheInvalidation(share.targetMemberId, "schedule-share-updated")
        travelAccessCleanupService?.cancelRevokedForSchedule(scheduleId, listOf(share.targetMemberId))
        return saved
            .toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
    }

    @Transactional
    fun revokeScheduleShare(
        ownerMemberId: Long,
        scheduleId: Long,
        shareId: Long,
        presentedSessionGeneration: Long,
    ) {
        sharingAvailabilityPolicy.requireEnabled()
        val preview = scheduleShareRepository.findByIdAndScheduleIdAndDeletedFalse(shareId, scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_NOT_FOUND)
        lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(preview.targetMemberId),
        )
        lockScheduleForShareManagement(scheduleId, ownerMemberId)

        val share = scheduleShareRepository.findByIdAndScheduleIdAndDeletedFalse(shareId, scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_NOT_FOUND)
        share.ownerMemberId = ownerMemberId
        share.revoke()
        scheduleShareRepository.saveAndFlush(share)
        publishCalendarCacheInvalidation(share.targetMemberId, "schedule-share-revoked")
        travelAccessCleanupService?.cancelRevokedForSchedule(scheduleId, listOf(share.targetMemberId))
    }

    @Transactional
    fun getScheduleShares(ownerMemberId: Long, scheduleId: Long): List<ScheduleShareDto> {
        sharingAvailabilityPolicy.requireEnabled()
        requireScheduleShareManager(scheduleId, ownerMemberId)

        return scheduleShareRepository
            .findAllByScheduleIdAndStatusAndDeletedFalseOrderByIdAsc(scheduleId, ScheduleShareStatus.ACTIVE)
            .filterNot { sharingBlockPolicy?.isInteractionBlocked(ownerMemberId, it.targetMemberId) == true }
            .map { share ->
                share.toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
            }
    }

    /**
     * 카테고리 공유는 "이 카테고리에 속한 일정 묶음"을 공유하는 의미다.
     * 개별 일정 공유와 같은 동시성 전략을 사용하되, 직렬화 기준 row가 schedules가 아니라
     * schedule_categories라는 점만 다르다.
     */
    @Transactional
    fun shareCategory(
        ownerMemberId: Long,
        categoryId: Long,
        targetEmail: String?,
        targetAppId: Long? = null,
        permission: ScheduleSharePermission,
        presentedSessionGeneration: Long,
    ): ScheduleShareDto {
        sharingAvailabilityPolicy.requireEnabled()
        sharingMutationRateLimiter?.requirePermit(ownerMemberId, SharingMutationScope.DIRECT_SHARE)
        val normalizedPermission = validateGrantablePermission(permission)
        val targetMemberId = resolveTargetMemberId(targetEmail, targetAppId)
        mutationFenceObserver?.afterTargetPreview(
            ScheduleShareResourceType.CATEGORY,
            categoryId,
            targetMemberId,
        )
        val target = lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(targetMemberId),
        ).getValue(targetMemberId)
        sharingBlockPolicy?.requireInteractionAllowed(ownerMemberId, targetMemberId)

        val category = lockCategoryForShareManagement(categoryId, ownerMemberId)

        val grant = grantCategoryShare(
            ownerMemberId = ownerMemberId,
            categoryId = categoryId,
            targetMember = target,
            permission = normalizedPermission,
        )

        publishShareGrantedIfNeeded(
            grant = grant,
            resourceType = ScheduleShareResourceType.CATEGORY,
            resourceId = categoryId,
            resourceTitle = category.title,
        )
        if (!grant.newlyActivated) {
            publishCalendarCacheInvalidation(grant.share.targetMemberId, "category-share-updated")
        }
        return grant.share
    }

    @Transactional
    fun updateCategoryShare(
        ownerMemberId: Long,
        categoryId: Long,
        shareId: Long,
        permission: ScheduleSharePermission,
        presentedSessionGeneration: Long,
    ): ScheduleShareDto {
        sharingAvailabilityPolicy.requireEnabled()
        val normalizedPermission = validateGrantablePermission(permission)
        val preview = categoryShareRepository.findByIdAndCategoryIdAndDeletedFalse(shareId, categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_SHARE_NOT_FOUND)
        lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(preview.targetMemberId),
        )
        sharingBlockPolicy?.requireInteractionAllowed(ownerMemberId, preview.targetMemberId)
        lockCategoryForShareManagement(categoryId, ownerMemberId)

        val share = categoryShareRepository.findByIdAndCategoryIdAndDeletedFalse(shareId, categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_SHARE_NOT_FOUND)
        share.ownerMemberId = ownerMemberId
        share.activate(normalizedPermission)
        val saved = categoryShareRepository.saveAndFlush(share)
        publishCalendarCacheInvalidation(share.targetMemberId, "category-share-updated")
        return saved
            .toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
    }

    @Transactional
    fun revokeCategoryShare(
        ownerMemberId: Long,
        categoryId: Long,
        shareId: Long,
        presentedSessionGeneration: Long,
    ) {
        sharingAvailabilityPolicy.requireEnabled()
        val preview = categoryShareRepository.findByIdAndCategoryIdAndDeletedFalse(shareId, categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_SHARE_NOT_FOUND)
        lockMutationMembers(
            actorMemberId = ownerMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(preview.targetMemberId),
        )
        lockCategoryForShareManagement(categoryId, ownerMemberId)

        val share = categoryShareRepository.findByIdAndCategoryIdAndDeletedFalse(shareId, categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_SHARE_NOT_FOUND)
        share.ownerMemberId = ownerMemberId
        share.revoke()
        categoryShareRepository.saveAndFlush(share)
        publishCalendarCacheInvalidation(share.targetMemberId, "category-share-revoked")
        travelAccessCleanupService?.cancelRevokedForCategory(categoryId, listOf(share.targetMemberId))
    }

    @Transactional
    fun getCategoryShares(ownerMemberId: Long, categoryId: Long): List<ScheduleShareDto> {
        sharingAvailabilityPolicy.requireEnabled()
        requireCategoryShareManager(categoryId, ownerMemberId)

        return categoryShareRepository
            .findAllByCategoryIdAndStatusAndDeletedFalseOrderByIdAsc(categoryId, ScheduleShareStatus.ACTIVE)
            .filterNot { sharingBlockPolicy?.isInteractionBlocked(ownerMemberId, it.targetMemberId) == true }
            .map { share ->
                share.toDto(targetEmail = memberRepository.findByIdAndDeletedFalse(share.targetMemberId)?.email)
            }
    }

    @Transactional
    fun createScheduleInvitation(
        ownerMemberId: Long,
        scheduleId: Long,
        permission: ScheduleSharePermission,
        contentMode: ScheduleShareContentMode = ScheduleShareContentMode.SCHEDULE_AND_TRAVEL,
        ttlHours: Long?,
        maxAcceptCount: Int?,
        presentedSessionGeneration: Long,
    ): ScheduleShareInvitationDto {
        sharingAvailabilityPolicy.requireEnabled()
        sharingMutationRateLimiter?.requirePermit(ownerMemberId, SharingMutationScope.INVITATION_CREATE)
        val normalizedPermission = validateGrantablePermission(permission)
        lockMutationMembers(ownerMemberId, presentedSessionGeneration)
        lockScheduleForShareManagement(scheduleId, ownerMemberId)

        return createInvitation(
            ownerMemberId = ownerMemberId,
            resourceType = ScheduleShareResourceType.SCHEDULE,
            resourceId = scheduleId,
            permission = normalizedPermission,
            contentMode = contentMode,
            ttlHours = ttlHours,
            maxAcceptCount = maxAcceptCount,
        )
    }

    @Transactional
    fun createCategoryInvitation(
        ownerMemberId: Long,
        categoryId: Long,
        permission: ScheduleSharePermission,
        ttlHours: Long?,
        maxAcceptCount: Int?,
        presentedSessionGeneration: Long,
    ): ScheduleShareInvitationDto {
        sharingAvailabilityPolicy.requireEnabled()
        sharingMutationRateLimiter?.requirePermit(ownerMemberId, SharingMutationScope.INVITATION_CREATE)
        val normalizedPermission = validateGrantablePermission(permission)
        lockMutationMembers(ownerMemberId, presentedSessionGeneration)
        lockCategoryForShareManagement(categoryId, ownerMemberId)

        return createInvitation(
            ownerMemberId = ownerMemberId,
            resourceType = ScheduleShareResourceType.CATEGORY,
            resourceId = categoryId,
            permission = normalizedPermission,
            ttlHours = ttlHours,
            maxAcceptCount = maxAcceptCount,
        )
    }

    @Transactional
    fun createCalendarInvitation(
        ownerMemberId: Long,
        calendarId: Long,
        permission: ScheduleSharePermission,
        ttlHours: Long?,
        maxAcceptCount: Int?,
        presentedSessionGeneration: Long,
    ): ScheduleShareInvitationDto {
        sharingAvailabilityPolicy.requireEnabled()
        sharingMutationRateLimiter?.requirePermit(ownerMemberId, SharingMutationScope.INVITATION_CREATE)
        val normalizedPermission = validateGrantablePermission(permission)
        lockMutationMembers(ownerMemberId, presentedSessionGeneration)
        val calendar = requireCalendarRepository().findActiveForUpdate(calendarId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        requireCalendarInvitationManager(calendar, ownerMemberId)

        return createInvitation(
            ownerMemberId = calendar.ownerMemberId,
            resourceType = ScheduleShareResourceType.CALENDAR,
            resourceId = calendarId,
            permission = normalizedPermission,
            contentMode = calendar.defaultContentMode,
            ttlHours = ttlHours,
            maxAcceptCount = maxAcceptCount,
        )
    }

    @Transactional
    fun getScheduleInvitations(ownerMemberId: Long, scheduleId: Long): List<ScheduleShareInvitationDto> {
        sharingAvailabilityPolicy.requireEnabled()
        requireScheduleShareManager(scheduleId, ownerMemberId)
        val effectiveAt = Instant.now(clock)

        return invitationRepository
            .findAllByOwnerMemberIdAndResourceTypeAndResourceIdAndDeletedFalseOrderByIdDesc(
                ownerMemberId = ownerMemberId,
                resourceType = ScheduleShareResourceType.SCHEDULE,
                resourceId = scheduleId,
            )
            .map { it.toDto(effectiveAt = effectiveAt) }
    }

    @Transactional
    fun getCategoryInvitations(ownerMemberId: Long, categoryId: Long): List<ScheduleShareInvitationDto> {
        sharingAvailabilityPolicy.requireEnabled()
        requireCategoryShareManager(categoryId, ownerMemberId)
        val effectiveAt = Instant.now(clock)

        return invitationRepository
            .findAllByOwnerMemberIdAndResourceTypeAndResourceIdAndDeletedFalseOrderByIdDesc(
                ownerMemberId = ownerMemberId,
                resourceType = ScheduleShareResourceType.CATEGORY,
                resourceId = categoryId,
            )
            .map { it.toDto(effectiveAt = effectiveAt) }
    }

    @Transactional
    fun getCalendarInvitations(ownerMemberId: Long, calendarId: Long): List<ScheduleShareInvitationDto> {
        sharingAvailabilityPolicy.requireEnabled()
        val calendar = requireCalendarRepository().findByIdAndStatusAndDeletedFalse(calendarId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        requireCalendarInvitationManager(calendar, ownerMemberId)
        val effectiveAt = Instant.now(clock)
        return invitationRepository
            .findAllByOwnerMemberIdAndResourceTypeAndResourceIdAndDeletedFalseOrderByIdDesc(
                ownerMemberId = calendar.ownerMemberId,
                resourceType = ScheduleShareResourceType.CALENDAR,
                resourceId = calendarId,
            )
            .map { it.toDto(effectiveAt = effectiveAt) }
    }

    @Transactional
    fun revokeInvitation(
        ownerMemberId: Long,
        resourceType: ScheduleShareResourceType,
        resourceId: Long,
        invitationId: Long,
        presentedSessionGeneration: Long,
    ) {
        sharingAvailabilityPolicy.requireEnabled()
        lockMutationMembers(ownerMemberId, presentedSessionGeneration)
        var resourceOwnerId = ownerMemberId
        when (resourceType) {
            ScheduleShareResourceType.SCHEDULE ->
                lockScheduleParentsForInvitation(resourceId, ownerMemberId)
            ScheduleShareResourceType.CATEGORY ->
                lockCategoryCalendarForInvitation(resourceId, ownerMemberId)
            ScheduleShareResourceType.CALENDAR -> {
                val calendar = requireCalendarRepository().findActiveForUpdate(resourceId)
                    ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
                requireCalendarInvitationManager(calendar, ownerMemberId)
                resourceOwnerId = calendar.ownerMemberId
            }
        }
        val invitation = invitationRepository.findByIdForUpdate(invitationId)
            ?.takeIf {
                !it.deleted &&
                    it.resourceType == resourceType &&
                    it.resourceId == resourceId
            }
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        // owner_member_id is re-parented on resource moves/transfers, but authority always comes
        // from the currently locked resource. This also prevents a stale former owner from
        // revoking a token during a concurrent scope change.
        invitation.ownerMemberId = resourceOwnerId
        invitation.revoke()
        invitationRepository.saveAndFlush(invitation)
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    fun previewInvitation(
        currentMemberId: Long,
        token: String?,
        presentedSessionGeneration: Long,
    ): ScheduleShareInvitationPreviewDto {
        sharingAvailabilityPolicy.requireEnabled()
        val recipient = memberRepository.findByIdAndDeletedFalse(currentMemberId)
            ?.takeIf { it.sessionGeneration == presentedSessionGeneration }
            ?: throw BusinessException(ErrorCode.INVALID_TOKEN)
        val invitation = invitationRepository.findByTokenHashAndDeletedFalse(hashInvitationToken(normalizeToken(token)))
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        val ownerId = invitation.ownerMemberId
        rejectSelfShare(ownerId, currentMemberId)
        sharingBlockPolicy?.requireInteractionAllowed(ownerId, currentMemberId)
        // A previous recipient can reopen their link even when the last slot has been used.
        val previous = invitationAcceptanceRepository.findByInvitationIdAndMemberId(requireNotNull(invitation.id), currentMemberId)
        if (previous == null) validateInvitationAcceptable(invitation)
        val scope = when (invitation.resourceType) {
            ScheduleShareResourceType.CALENDAR -> requireCalendarRepository()
                .findByIdAndStatusAndDeletedFalse(invitation.resourceId)
                ?.takeIf { it.ownerMemberId == ownerId }?.defaultContentMode
                ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
            ScheduleShareResourceType.SCHEDULE -> {
                requireScheduleShareManager(invitation.resourceId, ownerId)
                invitation.contentMode
            }
            ScheduleShareResourceType.CATEGORY -> {
                requireCategoryShareManager(invitation.resourceId, ownerId)
                invitation.contentMode
            }
        }
        val owner = memberRepository.findByIdAndDeletedFalse(ownerId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        val email = displayValue(recipient.email)?.takeIf { '@' in it }
        val hint = email?.let { it.take(1) + "***@" + it.substringAfterLast('@') }
            ?: "NoLate ID ••" + currentMemberId.toString().takeLast(3)
        return ScheduleShareInvitationPreviewDto(
            ownerName = displayValue(owner.name)?.takeUnless { '@' in it },
            resourceType = invitation.resourceType,
            permission = normalizeInvitationPermissionForAcceptance(invitation.permission),
            contentMode = scope,
            recipientHint = hint,
        )
    }

    /**
     * 초대 링크 수락.
     *
     * 링크 토큰은 bearer credential에 가깝기 때문에 원문을 DB에 저장하지 않는다.
     * 수락 시에는 요청 토큰을 해시한 뒤 invitation row를 PESSIMISTIC_WRITE로 잠근다.
     * 이렇게 하면 두 기기가 같은 단일 사용 링크를 동시에 눌러도 acceptedCount 검증과
     * 실제 share row 생성이 하나의 직렬화된 흐름으로 처리된다.
     */
    @Transactional
    fun acceptInvitation(
        currentMemberId: Long,
        token: String?,
        presentedSessionGeneration: Long,
    ): ScheduleShareInvitationAcceptDto {
        sharingAvailabilityPolicy.requireEnabled()
        val tokenHash = hashInvitationToken(normalizeToken(token))
        val preview = invitationRepository.findByTokenHashAndDeletedFalse(tokenHash)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        // Resolve the invitation owner without a write lock, then acquire actor and owner
        // member rows in the same global ascending order used by withdrawal/outbox writers.
        val targetMember = lockMutationMembers(
            actorMemberId = currentMemberId,
            presentedSessionGeneration = presentedSessionGeneration,
            affectedMemberIds = setOf(preview.ownerMemberId),
        ).getValue(currentMemberId)
        if (preview.resourceType == ScheduleShareResourceType.SCHEDULE) {
            lockScheduleParentsForInvitation(
                scheduleId = preview.resourceId,
                expectedOwnerMemberId = preview.ownerMemberId,
            )
        } else if (preview.resourceType == ScheduleShareResourceType.CALENDAR) {
            // 캘린더 작업은 모두 parent row를 먼저 잠근다. 토큰은 parent id를 알아내기 위해
            // 잠금 없이 한 번 읽고, 아래 invitation FOR UPDATE 결과만 권한 판단에 사용한다.
            val calendar = requireCalendarRepository().findActiveForUpdate(preview.resourceId)
                ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
            if (calendar.ownerMemberId != preview.ownerMemberId) {
                throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
            }
        } else if (preview.resourceType == ScheduleShareResourceType.CATEGORY) {
            // A calendar-bound category uses its calendar row as the authority/serialization
            // parent. Lock calendar and category before the invitation so category move,
            // ownership transfer, deletion and acceptance all follow one order.
            lockCategoryCalendarForInvitation(
                categoryId = preview.resourceId,
                expectedOwnerMemberId = preview.ownerMemberId,
            )
        }
        val invitation = invitationRepository.findByTokenHashForUpdate(tokenHash)
            ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)

        rejectSelfShare(invitation.ownerMemberId, currentMemberId)
        sharingBlockPolicy?.requireInteractionAllowed(invitation.ownerMemberId, currentMemberId)
        invitationAcceptanceRepository
            .findByInvitationIdAndMemberId(requireNotNull(invitation.id), currentMemberId)
            ?.let {
                return resolveAcceptedInvitation(invitation, targetMember)
            }
        validateInvitationAcceptable(invitation)
        invitation.permission = normalizeInvitationPermissionForAcceptance(invitation.permission)

        var calendarMembership: ScheduleCalendarMemberDto? = null
        var calendarTitle: String? = null
        var scheduleTitle: String? = null
        val share: ScheduleShareDto = when (invitation.resourceType) {
            ScheduleShareResourceType.SCHEDULE -> {
                scheduleTitle = requireScheduleShareManager(invitation.resourceId, invitation.ownerMemberId).title
                grantScheduleShare(
                    ownerMemberId = invitation.ownerMemberId,
                    scheduleId = invitation.resourceId,
                    targetMember = targetMember,
                    permission = invitation.permission,
                    contentMode = invitation.contentMode,
                ).share
            }
            ScheduleShareResourceType.CATEGORY -> {
                lockCategoryForShareManagement(
                    categoryId = invitation.resourceId,
                    actorMemberId = invitation.ownerMemberId,
                )
                grantCategoryShare(
                    ownerMemberId = invitation.ownerMemberId,
                    categoryId = invitation.resourceId,
                    targetMember = targetMember,
                    permission = invitation.permission,
                ).share
            }
            ScheduleShareResourceType.CALENDAR -> {
                val service = calendarService
                    ?: throw BusinessException(ErrorCode.INVALID_STATE, "공유 캘린더 서비스가 준비되지 않았습니다.")
                calendarMembership = service.addMember(
                    ownerMemberId = invitation.ownerMemberId,
                    calendarId = invitation.resourceId,
                    targetEmail = null,
                    targetAppId = currentMemberId,
                    role = invitation.permission.toCalendarRole(),
                    authenticatedActorMemberId = currentMemberId,
                    presentedSessionGeneration = presentedSessionGeneration,
                )
                val membership = requireNotNull(calendarMembership)
                val calendar = requireCalendarRepository()
                    .findByIdAndStatusAndDeletedFalse(invitation.resourceId)
                    ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
                calendarTitle = calendar.title
                ScheduleShareDto(
                    id = membership.id.toString(),
                    resourceId = invitation.resourceId.toString(),
                    ownerMemberId = invitation.ownerMemberId,
                    targetMemberId = currentMemberId,
                    targetEmail = targetMember.email,
                    permission = membership.role.toSharePermission(),
                    contentMode = calendar.defaultContentMode,
                    status = ScheduleShareStatus.ACTIVE,
                    createdAt = membership.joinedAt,
                    updatedAt = membership.updatedAt,
                )
            }
        }

        val acceptedAt = Instant.now(clock)
        invitationAcceptanceRepository.saveAndFlush(
            ScheduleShareInvitationAcceptance(
                invitationId = requireNotNull(invitation.id),
                memberId = currentMemberId,
                acceptedAt = acceptedAt,
            )
        )
        invitation.accept(
            memberId = currentMemberId,
            acceptedAt = acceptedAt,
        )
        val savedInvitation = invitationRepository.saveAndFlush(invitation)
        // 캘린더 수락은 addMember가 ScheduleShareGrantedEvent를 발행한다.
        // 직접 일정/카테고리 링크 수락만 여기서 별도 무효화한다.
        if (invitation.resourceType != ScheduleShareResourceType.CALENDAR) {
            publishCalendarCacheInvalidation(currentMemberId, "share-invitation-accepted")
        }

        return ScheduleShareInvitationAcceptDto(
            invitation = savedInvitation.toDto(),
            share = share,
            calendarMembership = calendarMembership,
            calendarTitle = calendarTitle,
            scheduleTitle = scheduleTitle,
        )
    }

    private fun resolveAcceptedInvitation(
        invitation: ScheduleShareInvitation,
        targetMember: Member,
    ): ScheduleShareInvitationAcceptDto {
        val memberId = requireNotNull(targetMember.id)
        var calendarMembership: ScheduleCalendarMemberDto? = null
        var calendarTitle: String? = null
        var scheduleTitle: String? = null
        val share = when (invitation.resourceType) {
            ScheduleShareResourceType.SCHEDULE -> {
                scheduleTitle = try {
                    requireScheduleShareManager(invitation.resourceId, invitation.ownerMemberId).title
                } catch (_: BusinessException) {
                    throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
                }
                scheduleShareRepository
                    .findByScheduleIdAndTargetMemberId(invitation.resourceId, memberId)
                    ?.takeIf {
                        !it.deleted && it.status == ScheduleShareStatus.ACTIVE &&
                            it.ownerMemberId == invitation.ownerMemberId
                    }
                    ?.toDto(targetMember.email)
                    ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
            }

            ScheduleShareResourceType.CATEGORY -> {
                try {
                    requireCategoryShareManager(
                        categoryId = invitation.resourceId,
                        actorMemberId = invitation.ownerMemberId,
                    )
                } catch (_: BusinessException) {
                    throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
                }
                categoryShareRepository
                    .findByCategoryIdAndTargetMemberId(invitation.resourceId, memberId)
                    ?.takeIf {
                        !it.deleted && it.status == ScheduleShareStatus.ACTIVE &&
                            it.ownerMemberId == invitation.ownerMemberId
                    }
                    ?.toDto(targetMember.email)
                    ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
            }

            ScheduleShareResourceType.CALENDAR -> {
                val membership = requireCalendarMemberRepository()
                    .findByCalendarIdAndMemberIdAndStatusAndDeletedFalse(
                        invitation.resourceId,
                        memberId,
                        ScheduleCalendarMemberStatus.ACTIVE,
                    ) ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
                val calendar = requireCalendarRepository()
                    .findByIdAndStatusAndDeletedFalse(invitation.resourceId)
                    ?.takeIf { it.ownerMemberId == invitation.ownerMemberId }
                    ?: throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
                calendarTitle = calendar.title
                calendarMembership = ScheduleCalendarMemberDto(
                    id = requireNotNull(membership.id),
                    calendarId = membership.calendarId,
                    memberId = membership.memberId,
                    name = targetMember.name,
                    email = targetMember.email,
                    role = membership.role,
                    status = membership.status,
                    routeReminderEnabled = membership.routeReminderEnabled,
                    joinedAt = (membership.createDt ?: membership.createdAt)?.toString(),
                    updatedAt = (membership.updateDt ?: membership.updatedAt)?.toString(),
                )
                ScheduleShareDto(
                    id = requireNotNull(membership.id).toString(),
                    resourceId = invitation.resourceId.toString(),
                    ownerMemberId = invitation.ownerMemberId,
                    targetMemberId = memberId,
                    targetEmail = targetMember.email,
                    permission = membership.role.toSharePermission(),
                    contentMode = calendar.defaultContentMode,
                    status = ScheduleShareStatus.ACTIVE,
                    createdAt = (membership.createDt ?: membership.createdAt)?.toString(),
                    updatedAt = (membership.updateDt ?: membership.updatedAt)?.toString(),
                )
            }
        }
        return ScheduleShareInvitationAcceptDto(
            invitation = invitation.toDto(),
            share = share,
            calendarMembership = calendarMembership,
            calendarTitle = calendarTitle,
            scheduleTitle = scheduleTitle,
        )
    }

    private fun resolveTargetMemberId(targetEmail: String?, targetAppId: Long?): Long {
        val hasEmail = !targetEmail.isNullOrBlank()
        val hasAppId = targetAppId != null

        // 두 식별자가 함께 들어오면 어느 값을 신뢰해야 하는지 모호하고, 둘 다 없으면
        // 공유 대상 자체를 결정할 수 없다. API 경계에서 정확히 하나만 허용한다.
        if (hasEmail == hasAppId) {
            throw BusinessException(
                ErrorCode.INVALID_INPUT,
                "Provide exactly one of targetEmail or targetAppId.",
            )
        }

        return if (hasAppId) {
            targetAppId
                ?.takeIf { it > 0L }
                ?: throw BusinessException(ErrorCode.INVALID_INPUT, "targetAppId must be a positive number.")
        } else {
            val normalizedEmail = normalizeEmail(targetEmail)
            memberRepository.findIdByEmailAndDeletedFalse(normalizedEmail)
                ?: throw BusinessException(ErrorCode.MEMBER_NOT_FOUND)
        }
    }

    private fun lockMutationMembers(
        actorMemberId: Long,
        presentedSessionGeneration: Long,
        affectedMemberIds: Collection<Long> = emptyList(),
    ): Map<Long, Member> {
        val locked = (affectedMemberIds + actorMemberId)
            .distinct()
            .sorted()
            .associateWith { memberId ->
                memberRepository.findByIdForUpdate(memberId)
                    ?.takeUnless { it.deleted }
            }
        val actor = locked[actorMemberId]
            ?: throw BusinessException(ErrorCode.INVALID_TOKEN, "종료되었거나 존재하지 않는 로그인 세션입니다.")
        if (actor.sessionGeneration != presentedSessionGeneration) {
            throw BusinessException(ErrorCode.INVALID_TOKEN, "종료된 로그인 세션입니다.")
        }
        affectedMemberIds.forEach { memberId ->
            if (locked[memberId] == null) {
                throw BusinessException(ErrorCode.MEMBER_NOT_FOUND)
            }
        }
        return locked.mapValues { (_, member) -> requireNotNull(member) }
    }

    private fun createInvitation(
        ownerMemberId: Long,
        resourceType: ScheduleShareResourceType,
        resourceId: Long,
        permission: ScheduleSharePermission,
        contentMode: ScheduleShareContentMode = ScheduleShareContentMode.SCHEDULE_AND_TRAVEL,
        ttlHours: Long?,
        maxAcceptCount: Int?,
    ): ScheduleShareInvitationDto {
        val normalizedTtlHours = validateTtlHours(ttlHours)
        val normalizedMaxAcceptCount = validateMaxAcceptCount(maxAcceptCount)
        val token = tokenGenerator.generate()
        val invitation = ScheduleShareInvitation(
            ownerMemberId = ownerMemberId,
            resourceType = resourceType,
            resourceId = resourceId,
            permission = permission,
            contentMode = contentMode,
            tokenHash = hashInvitationToken(token),
            expiresAt = Instant.now(clock).plus(normalizedTtlHours, ChronoUnit.HOURS),
            maxAcceptCount = normalizedMaxAcceptCount,
        )

        return invitationRepository.saveAndFlush(invitation)
            .toDto(token = token)
    }

    private fun grantScheduleShare(
        ownerMemberId: Long,
        scheduleId: Long,
        targetMember: Member,
        permission: ScheduleSharePermission,
        contentMode: ScheduleShareContentMode = ScheduleShareContentMode.SCHEDULE_AND_TRAVEL,
    ): ShareGrantResult {
        val targetMemberId = requireNotNull(targetMember.id)
        rejectSelfShare(ownerMemberId, targetMemberId)

        val existing = scheduleShareRepository.findByScheduleIdAndTargetMemberId(
            scheduleId = scheduleId,
            targetMemberId = targetMemberId,
        )
        val newlyActivated = existing?.status != ScheduleShareStatus.ACTIVE
        val share = existing?.apply {
            this.ownerMemberId = ownerMemberId
            activate(permission, contentMode)
        } ?: ScheduleShare(
            scheduleId = scheduleId,
            ownerMemberId = ownerMemberId,
            targetMemberId = targetMemberId,
            permission = permission,
            contentMode = contentMode,
            status = ScheduleShareStatus.ACTIVE,
        )

        val saved = scheduleShareRepository.saveAndFlush(share)
        travelAccessCleanupService?.cancelRevokedForSchedule(scheduleId, listOf(targetMemberId))
        return ShareGrantResult(
            share = saved.toDto(targetEmail = targetMember.email),
            newlyActivated = newlyActivated,
        )
    }

    private fun grantCategoryShare(
        ownerMemberId: Long,
        categoryId: Long,
        targetMember: Member,
        permission: ScheduleSharePermission,
    ): ShareGrantResult {
        val targetMemberId = requireNotNull(targetMember.id)
        rejectSelfShare(ownerMemberId, targetMemberId)

        val existing = categoryShareRepository.findByCategoryIdAndTargetMemberId(
            categoryId = categoryId,
            targetMemberId = targetMemberId,
        )
        val newlyActivated = existing?.status != ScheduleShareStatus.ACTIVE
        val share = existing?.apply {
            this.ownerMemberId = ownerMemberId
            activate(permission)
        } ?: ScheduleCategoryShare(
            categoryId = categoryId,
            ownerMemberId = ownerMemberId,
            targetMemberId = targetMemberId,
            permission = permission,
            status = ScheduleShareStatus.ACTIVE,
        )

        val saved = categoryShareRepository.saveAndFlush(share)
        return ShareGrantResult(
            share = saved.toDto(targetEmail = targetMember.email),
            newlyActivated = newlyActivated,
        )
    }

    /**
     * 공유 저장은 아직 현재 트랜잭션 안에 있다. 여기서는 도메인 이벤트만 발행하고,
     * BEFORE_COMMIT 리스너가 immutable outbox/manifest를 같은 트랜잭션에 저장한다.
     * 실제 외부 푸시 호출은 commit 뒤 bounded drainer가 담당하므로 이후 DB 작업이
     * 실패해 롤백되면 outbox도 함께 사라지고 수신자는 존재하지 않는 공유 알림을 받지 않는다.
     */
    private fun publishShareGrantedIfNeeded(
        grant: ShareGrantResult,
        resourceType: ScheduleShareResourceType,
        resourceId: Long,
        resourceTitle: String,
    ) {
        if (!grant.newlyActivated) return

        eventPublisher.publishEvent(
            ScheduleShareGrantedEvent(
                targetMemberId = grant.share.targetMemberId,
                resourceType = resourceType,
                resourceId = resourceId,
                resourceTitle = resourceTitle,
            )
        )
    }

    private fun publishCalendarCacheInvalidation(targetMemberId: Long, reason: String) {
        eventPublisher.publishEvent(
            ScheduleCalendarCacheInvalidationEvent(
                memberIds = setOf(targetMemberId),
                reason = reason,
            )
        )
    }

    private fun normalizeEmail(value: String?): String {
        val normalized = value
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() }
            ?: throw BusinessException(ErrorCode.INVALID_INPUT, "targetEmail is required.")

        if (normalized.length > 255 || !normalized.contains("@")) {
            throw BusinessException(ErrorCode.INVALID_INPUT, "targetEmail must be a valid email.")
        }

        return normalized
    }

    private fun validateGrantablePermission(permission: ScheduleSharePermission): ScheduleSharePermission {
        if (permission !in setOf(ScheduleSharePermission.VIEWER, ScheduleSharePermission.EDITOR)) {
            throw BusinessException(
                ErrorCode.INVALID_INPUT,
                "공유 권한은 VIEWER 또는 EDITOR만 선택할 수 있습니다.",
            )
        }
        return permission
    }

    private fun normalizeInvitationPermissionForAcceptance(
        permission: ScheduleSharePermission,
    ): ScheduleSharePermission = when (permission) {
        ScheduleSharePermission.VIEWER -> ScheduleSharePermission.VIEWER
        ScheduleSharePermission.EDITOR -> ScheduleSharePermission.EDITOR
        // COMMENTER is legacy read compatibility only; accepting an old link creates VIEWER.
        ScheduleSharePermission.COMMENTER -> ScheduleSharePermission.VIEWER
        ScheduleSharePermission.OWNER -> throw BusinessException(
            ErrorCode.INVALID_STATE,
            "OWNER 초대 링크는 수락할 수 없습니다.",
        )
    }

    private fun validateTtlHours(ttlHours: Long?): Long {
        val normalized = ttlHours ?: DEFAULT_INVITATION_TTL_HOURS
        if (normalized !in 1..MAX_INVITATION_TTL_HOURS) {
            throw BusinessException(
                ErrorCode.INVALID_INPUT,
                "ttlHours must be between 1 and $MAX_INVITATION_TTL_HOURS.",
            )
        }
        return normalized
    }

    private fun validateMaxAcceptCount(maxAcceptCount: Int?): Int {
        val normalized = maxAcceptCount ?: DEFAULT_MAX_ACCEPT_COUNT
        if (normalized !in 1..MAX_ACCEPT_COUNT) {
            throw BusinessException(
                ErrorCode.INVALID_INPUT,
                "maxAcceptCount must be between 1 and $MAX_ACCEPT_COUNT.",
            )
        }
        return normalized
    }

    private fun validateInvitationAcceptable(invitation: ScheduleShareInvitation) {
        val now = Instant.now(clock)
        when (invitation.effectiveStatus(now)) {
            ScheduleShareInvitationStatus.PENDING -> Unit
            ScheduleShareInvitationStatus.EXPIRED ->
                throw BusinessException(ErrorCode.INVALID_STATE, "초대 링크가 만료되었습니다.")
            ScheduleShareInvitationStatus.REVOKED ->
                throw BusinessException(ErrorCode.INVALID_STATE, "폐기된 초대 링크입니다.")
            ScheduleShareInvitationStatus.ACCEPTED ->
                throw BusinessException(ErrorCode.INVALID_STATE, "이미 수락이 완료된 초대 링크입니다.")
        }
        if (invitation.acceptedCount >= invitation.maxAcceptCount) {
            throw BusinessException(ErrorCode.INVALID_STATE, "초대 링크 수락 가능 횟수를 초과했습니다.")
        }
    }

    private fun normalizeToken(value: String?): String {
        return value?.trim()?.takeIf { it.isNotBlank() }
            ?: throw BusinessException(ErrorCode.INVALID_INPUT, "token is required.")
    }

    private fun hashInvitationToken(token: String): String =
        ShareInvitationTokenHasher.hash(token)

    private fun rejectSelfShare(ownerMemberId: Long, targetMemberId: Long) {
        if (ownerMemberId == targetMemberId) {
            throw BusinessException(ErrorCode.INVALID_INPUT, "자기 자신에게 공유할 수 없습니다.")
        }
    }

    private fun scheduleResources(scheduleIds: Collection<Long>): Map<Long, ShareResourceView> {
        val uniqueIds = scheduleIds.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()

        return scheduleRepository.findAllById(uniqueIds)
            .filter { !it.deleted }
            .associate { schedule ->
                val scheduleId = requireNotNull(schedule.id)
                scheduleId to ShareResourceView(
                    title = schedule.title,
                    color = schedule.categorySnapshot?.color,
                )
            }
    }

    private fun categoryResources(categoryIds: Collection<Long>): Map<Long, ShareResourceView> {
        val uniqueIds = categoryIds.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()

        return categoryRepository.findAllById(uniqueIds)
            .filter { !it.deleted }
            .associate { category ->
                val categoryId = requireNotNull(category.id)
                categoryId to ShareResourceView(
                    title = category.title,
                    color = category.color,
                )
            }
    }

    private fun calendarResources(calendarIds: Collection<Long>): Map<Long, ShareResourceView> {
        val uniqueIds = calendarIds.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()

        return requireCalendarRepository().findAllById(uniqueIds)
            .filter { !it.deleted }
            .associate { calendar ->
                val calendarId = requireNotNull(calendar.id)
                calendarId to ShareResourceView(
                    title = calendar.title,
                    color = calendar.color,
                )
            }
    }

    // Links belong to the calendar's actual owner so transfers and acceptance still use
    // the same parent lock. Delegated managers can only issue VIEWER/EDITOR invitations.
    private fun requireCalendarInvitationManager(calendar: com.noLate.schedule.domain.ScheduleCalendar, actorId: Long) {
        if (calendar.ownerMemberId == actorId) return
        sharingBlockPolicy?.requireInteractionAllowed(actorId, calendar.ownerMemberId)
        val membership = requireCalendarMemberRepository().findByCalendarIdAndMemberIdAndStatusAndDeletedFalse(
            requireNotNull(calendar.id), actorId, ScheduleCalendarMemberStatus.ACTIVE,
        )
        if (membership?.role != ScheduleCalendarRole.CO_OWNER) throw BusinessException(ErrorCode.FORBIDDEN)
    }

    private fun requireCalendarRepository(): ScheduleCalendarRepository =
        calendarRepository
            ?: throw BusinessException(ErrorCode.INVALID_STATE, "공유 캘린더 저장소가 준비되지 않았습니다.")

    private fun requireCalendarMemberRepository(): ScheduleCalendarMemberRepository =
        calendarMemberRepository
            ?: throw BusinessException(ErrorCode.INVALID_STATE, "공유 캘린더 멤버 저장소가 준비되지 않았습니다.")

    private fun lockScheduleForShareManagement(
        scheduleId: Long,
        actorMemberId: Long,
    ): com.noLate.schedule.domain.Schedule {
        val schedule = scheduleRepository.findActiveForTravelPlanUpdate(scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_NOT_FOUND)
        val category = scheduleCategory(schedule)
        val calendarId = schedule.calendarId ?: category?.calendarId
        val calendar = calendarId?.let { id ->
            requireCalendarRepository().findAllForUpdate(listOf(id))
                .singleOrNull()
                ?.takeIf { !it.deleted && it.status == ScheduleCalendarStatus.ACTIVE }
                ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        }
        if (category != null) {
            val lockedCategory = categoryRepository.findByIdForUpdate(requireNotNull(category.id))
                ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
            if (
                lockedCategory.calendarId != category.calendarId ||
                lockedCategory.memberId != category.memberId
            ) {
                throw ConcurrencyFailureException("Schedule category scope changed while acquiring the sharing fence.")
            }
        }
        requireScheduleResourceOwner(schedule, category, calendar, actorMemberId)
        return schedule
    }

    /**
     * Schedule-scoped invitation mutations follow member -> schedule -> calendar (when present) ->
     * invitation -> share. They do not separately lock the category because the schedule lock freezes
     * its assignment; category-scoped paths use calendar -> category -> invitation -> share.
     */
    private fun lockScheduleParentsForInvitation(
        scheduleId: Long,
        expectedOwnerMemberId: Long,
    ) {
        val schedule = scheduleRepository.findActiveForTravelPlanUpdate(scheduleId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_NOT_FOUND)
        val category = scheduleCategory(schedule)
        val calendarId = schedule.calendarId ?: category?.calendarId
        val calendar = calendarId?.let { id ->
            requireCalendarRepository().findAllForUpdate(listOf(id))
                .singleOrNull()
                ?.takeIf { !it.deleted && it.status == ScheduleCalendarStatus.ACTIVE }
                ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        }
        val currentOwnerMemberId = when {
            calendar != null -> calendar.ownerMemberId
            category != null && category.calendarId == null -> category.memberId
            else -> schedule.memberId
        }
        if (currentOwnerMemberId != expectedOwnerMemberId) {
            throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        }
    }

    private fun requireScheduleShareManager(
        scheduleId: Long,
        actorMemberId: Long,
    ): com.noLate.schedule.domain.Schedule {
        val schedule = scheduleRepository.findById(scheduleId).orElse(null)
            ?.takeUnless { it.deleted }
            ?: throw BusinessException(ErrorCode.SCHEDULE_NOT_FOUND)
        val category = scheduleCategory(schedule)
        val calendar = (schedule.calendarId ?: category?.calendarId)?.let { calendarId ->
            requireCalendarRepository().findByIdAndStatusAndDeletedFalse(calendarId)
                ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        }
        requireScheduleResourceOwner(schedule, category, calendar, actorMemberId)
        return schedule
    }

    private fun scheduleCategory(
        schedule: com.noLate.schedule.domain.Schedule,
    ): ScheduleCategory? {
        val categoryId = schedule.categoryId ?: schedule.categorySnapshot?.categoryId?.toLongOrNull()
            ?: return null
        val category = categoryRepository.findById(categoryId).orElse(null)
        return if (schedule.categoryId == null) category?.takeUnless { it.deleted } else category
    }

    private fun requireScheduleResourceOwner(
        schedule: com.noLate.schedule.domain.Schedule,
        category: ScheduleCategory?,
        calendar: com.noLate.schedule.domain.ScheduleCalendar?,
        actorMemberId: Long,
    ) {
        val resourceOwnerMemberId = when {
            calendar != null -> calendar.ownerMemberId
            category != null && category.calendarId == null -> category.memberId
            else -> schedule.memberId
        }
        if (resourceOwnerMemberId != actorMemberId) {
            throw BusinessException(ErrorCode.FORBIDDEN, "일정 공유는 리소스 소유자만 관리할 수 있습니다.")
        }
        if (calendar != null) {
            val calendarId = requireNotNull(calendar.id)
            val membership = requireCalendarMemberRepository()
                .findByCalendarIdAndMemberIdAndStatusAndDeletedFalse(
                    calendarId,
                    actorMemberId,
                    ScheduleCalendarMemberStatus.ACTIVE,
                )
            if (membership?.role != ScheduleCalendarRole.OWNER) {
                throw BusinessException(ErrorCode.FORBIDDEN, "일정 공유는 캘린더 소유자만 관리할 수 있습니다.")
            }
        }
    }

    private fun lockCategoryForShareManagement(
        categoryId: Long,
        actorMemberId: Long,
    ): ScheduleCategory {
        val preview = categoryRepository.findActiveScope(categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
        val previewCalendarId = preview.getCalendarId()
        if (previewCalendarId != null) {
            val calendar = requireCalendarRepository().findActiveForUpdate(previewCalendarId)
                ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
            if (calendar.ownerMemberId != actorMemberId) {
                throw BusinessException(ErrorCode.FORBIDDEN, "카테고리 공유는 캘린더 소유자만 관리할 수 있습니다.")
            }
            val ownerMembership = requireCalendarMemberRepository()
                .findByCalendarIdAndMemberIdAndStatusAndDeletedFalse(
                    previewCalendarId,
                    actorMemberId,
                    ScheduleCalendarMemberStatus.ACTIVE,
                )
            if (ownerMembership?.role != ScheduleCalendarRole.OWNER) {
                throw BusinessException(ErrorCode.FORBIDDEN, "카테고리 공유는 캘린더 소유자만 관리할 수 있습니다.")
            }
        }
        val category = categoryRepository.findActiveForScheduleAssignment(categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
        if (category.calendarId != previewCalendarId || category.memberId != preview.getMemberId()) {
            throw ConcurrencyFailureException("Category scope changed while acquiring the sharing fence.")
        }
        if (previewCalendarId == null && category.memberId != actorMemberId) {
            throw BusinessException(ErrorCode.FORBIDDEN, "카테고리 소유자만 공유를 관리할 수 있습니다.")
        }
        return category
    }

    private fun requireCategoryShareManager(
        categoryId: Long,
        actorMemberId: Long,
    ): ScheduleCategory {
        val category = categoryRepository.findById(categoryId).orElse(null)
            ?.takeUnless { it.deleted }
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
        val calendarId = category.calendarId
        if (calendarId == null) {
            if (category.memberId != actorMemberId) {
                throw BusinessException(ErrorCode.FORBIDDEN, "카테고리 소유자만 공유를 관리할 수 있습니다.")
            }
            return category
        }
        val calendar = requireCalendarRepository().findByIdAndStatusAndDeletedFalse(calendarId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        val ownerMembership = requireCalendarMemberRepository()
            .findByCalendarIdAndMemberIdAndStatusAndDeletedFalse(
                calendarId,
                actorMemberId,
                ScheduleCalendarMemberStatus.ACTIVE,
            )
        if (calendar.ownerMemberId != actorMemberId || ownerMembership?.role != ScheduleCalendarRole.OWNER) {
            throw BusinessException(ErrorCode.FORBIDDEN, "카테고리 공유는 캘린더 소유자만 관리할 수 있습니다.")
        }
        return category
    }

    private fun lockCategoryCalendarForInvitation(
        categoryId: Long,
        expectedOwnerMemberId: Long,
    ) {
        val preview = categoryRepository.findActiveScope(categoryId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
        val calendarId = preview.getCalendarId()
        if (calendarId == null) {
            // Personal category deletion locks category -> invitation. Accept must use the same
            // order; otherwise invitation -> category can deadlock with a concurrent delete.
            val category = categoryRepository.findActiveForScheduleAssignment(categoryId)
                ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
            if (category.memberId != expectedOwnerMemberId) {
                throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
            }
            return
        }
        val calendar = requireCalendarRepository().findActiveForUpdate(calendarId)
            ?: throw BusinessException(ErrorCode.SCHEDULE_CALENDAR_NOT_FOUND)
        if (calendar.ownerMemberId != expectedOwnerMemberId) {
            throw BusinessException(ErrorCode.SCHEDULE_SHARE_INVITATION_NOT_FOUND)
        }
        val category = categoryRepository.findActiveForScheduleAssignment(categoryId)
            ?.takeIf { it.calendarId == calendarId }
            ?: throw BusinessException(ErrorCode.SCHEDULE_CATEGORY_NOT_FOUND)
        if (category.memberId != preview.getMemberId()) {
            throw ConcurrencyFailureException("Category scope changed while acquiring the invitation fence.")
        }
    }

    private fun ScheduleSharePermission.toCalendarRole(): ScheduleCalendarRole = when (this) {
        ScheduleSharePermission.VIEWER,
        ScheduleSharePermission.COMMENTER -> ScheduleCalendarRole.VIEWER
        ScheduleSharePermission.EDITOR -> ScheduleCalendarRole.EDITOR
        ScheduleSharePermission.OWNER -> throw BusinessException(
            ErrorCode.INVALID_INPUT,
            "OWNER 권한은 소유권 이전으로만 부여할 수 있습니다.",
        )
    }

    private data class InboxOwner(val name: String?, val email: String?)

    private fun displayValue(value: String?): String? = value?.trim()?.takeUnless {
        it.isEmpty() || it.endsWith("@social.local", ignoreCase = true)
    }

    private fun ScheduleCalendarRole.toSharePermission(): ScheduleSharePermission = when (this) {
        ScheduleCalendarRole.VIEWER -> ScheduleSharePermission.VIEWER
        ScheduleCalendarRole.CO_OWNER, ScheduleCalendarRole.EDITOR -> ScheduleSharePermission.EDITOR
        ScheduleCalendarRole.OWNER -> ScheduleSharePermission.OWNER
    }

    companion object {
        private const val DEFAULT_INVITATION_TTL_HOURS = 24L * 7L
        private const val MAX_INVITATION_TTL_HOURS = 24L * 30L
        private const val DEFAULT_MAX_ACCEPT_COUNT = 1
        private const val MAX_ACCEPT_COUNT = 20
    }
}

/**
 * Test seam for the gap between scalar target resolution and the sorted member-row fence.
 * Production has no implementation.
 */
fun interface ScheduleShareMutationFenceObserver {
    fun afterTargetPreview(
        resourceType: ScheduleShareResourceType,
        resourceId: Long,
        targetMemberId: Long,
    )
}

private data class ShareResourceView(
    val title: String,
    val color: String?,
)

private data class ShareGrantResult(
    val share: ScheduleShareDto,
    val newlyActivated: Boolean,
)

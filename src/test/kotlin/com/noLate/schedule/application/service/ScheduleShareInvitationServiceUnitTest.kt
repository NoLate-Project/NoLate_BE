package com.noLate.schedule.application.service

import com.noLate.global.error.BusinessException
import com.noLate.global.error.ErrorCode
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.schedule.domain.Schedule
import com.noLate.schedule.domain.ScheduleCategory
import com.noLate.schedule.domain.ScheduleCategoryShare
import com.noLate.schedule.domain.ScheduleShare
import com.noLate.schedule.domain.ScheduleShareInvitation
import com.noLate.schedule.domain.ScheduleShareInvitationAcceptance
import com.noLate.schedule.domain.ScheduleShareInvitationStatus
import com.noLate.schedule.domain.ScheduleSharePermission
import com.noLate.schedule.domain.ScheduleShareResourceType
import com.noLate.schedule.infrastructure.ScheduleCategoryRepository
import com.noLate.schedule.infrastructure.ScheduleCategoryShareRepository
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationRepository
import com.noLate.schedule.infrastructure.ScheduleShareInvitationAcceptanceRepository
import com.noLate.schedule.infrastructure.ScheduleShareRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.check
import org.mockito.kotlin.verify
import org.mockito.kotlin.never
import org.mockito.kotlin.whenever
import org.springframework.mock.env.MockEnvironment
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional

@ExtendWith(MockitoExtension::class)
class ScheduleShareInvitationServiceUnitTest {

    @Mock
    lateinit var scheduleRepository: ScheduleRepository

    @Mock
    lateinit var scheduleShareRepository: ScheduleShareRepository

    @Mock
    lateinit var categoryRepository: ScheduleCategoryRepository

    @Mock
    lateinit var categoryShareRepository: ScheduleCategoryShareRepository

    @Mock
    lateinit var invitationRepository: ScheduleShareInvitationRepository

    @Mock
    lateinit var invitationAcceptanceRepository: ScheduleShareInvitationAcceptanceRepository

    @Mock
    lateinit var memberRepository: MemberRepository

    private val clock = Clock.fixed(Instant.parse("2026-07-11T00:00:00Z"), ZoneOffset.UTC)
    private val tokenGenerator = ShareInvitationTokenGenerator { "plain-token" }
    private lateinit var service: ScheduleShareService

    @BeforeEach
    fun setUp() {
        service = ScheduleShareService(
            scheduleRepository = scheduleRepository,
            scheduleShareRepository = scheduleShareRepository,
            categoryRepository = categoryRepository,
            categoryShareRepository = categoryShareRepository,
            invitationRepository = invitationRepository,
            invitationAcceptanceRepository = invitationAcceptanceRepository,
            memberRepository = memberRepository,
            clock = clock,
            tokenGenerator = tokenGenerator,
            sharingAvailabilityPolicy = ScheduleSharingAvailabilityPolicy(
                MockEnvironment().withProperty("schedule.sharing.enabled", "true"),
            ),
        )
        org.mockito.Mockito.lenient().`when`(memberRepository.findByIdForUpdate(1L))
            .thenReturn(Member(id = 1L, name = "Owner", password = "Password1!", email = "owner@example.com"))
    }

    @Test
    fun `createScheduleInvitation returns raw token once and stores only token hash`() {
        whenever(scheduleRepository.findActiveForTravelPlanUpdate(10L))
            .thenReturn(schedule(10L, 1L))
        whenever(invitationRepository.saveAndFlush(any<ScheduleShareInvitation>()))
            .thenAnswer { invocation ->
                invocation.getArgument<ScheduleShareInvitation>(0).apply { id = 50L }
            }

        val result = service.createScheduleInvitation(
            ownerMemberId = 1L,
            scheduleId = 10L,
            permission = ScheduleSharePermission.VIEWER,
            ttlHours = 24,
            maxAcceptCount = 1,
            presentedSessionGeneration = 0L,
        )

        verify(invitationRepository).saveAndFlush(check {
            assertEquals(ScheduleShareResourceType.SCHEDULE, it.resourceType)
            assertEquals(10L, it.resourceId)
            assertEquals(1L, it.ownerMemberId)
            assertEquals(ScheduleShareInvitationStatus.PENDING, it.status)
            assertEquals(Instant.parse("2026-07-12T00:00:00Z"), it.expiresAt)
            assertNotEquals("plain-token", it.tokenHash)
            assertTrue(it.tokenHash.length >= 64)
        })
        assertEquals("plain-token", result.token)
        assertEquals("/api/share-invitations/plain-token/accept", result.acceptPath)
    }

    @Test
    fun `preview masks recipient and withholds owner email without consuming an invitation`() {
        val invitation = ScheduleShareInvitation(
            id = 70L, resourceType = ScheduleShareResourceType.SCHEDULE, resourceId = 10L,
            ownerMemberId = 1L, permission = ScheduleSharePermission.EDITOR,
            tokenHash = ShareInvitationTokenHasher.hash("plain-token"),
            expiresAt = Instant.parse("2026-07-12T00:00:00Z"), maxAcceptCount = 1,
        )
        whenever(memberRepository.findByIdAndDeletedFalse(2L))
            .thenReturn(Member(id = 2L, name = "Target", password = "Password1!", email = "target@example.com"))
        whenever(memberRepository.findByIdAndDeletedFalse(1L))
            .thenReturn(Member(id = 1L, name = "private@example.com", password = "Password1!", email = "private@example.com"))
        whenever(invitationRepository.findByTokenHashAndDeletedFalse(invitation.tokenHash)).thenReturn(invitation)
        whenever(scheduleRepository.findById(10L)).thenReturn(Optional.of(schedule(10L, 1L)))
        val preview = service.previewInvitation(2L, "plain-token", 0L)
        assertEquals("t***@example.com", preview.recipientHint)
        assertEquals(null, preview.ownerName)
        assertEquals(ScheduleSharePermission.EDITOR, preview.permission)
        assertEquals(0, invitation.acceptedCount)
        verify(invitationRepository, never()).saveAndFlush(any<ScheduleShareInvitation>())
        verify(scheduleShareRepository, never()).saveAndFlush(any<ScheduleShare>())
        invitation.revoke()
        assertThrows<BusinessException> { service.previewInvitation(2L, "plain-token", 0L) }
        assertThrows<BusinessException> { service.previewInvitation(2L, "plain-token", 1L) }
    }

    @Test
    fun `acceptInvitation creates schedule share for current member and marks invitation accepted`() {
        val invitation = ScheduleShareInvitation(
            id = 70L,
            resourceType = ScheduleShareResourceType.SCHEDULE,
            resourceId = 10L,
            ownerMemberId = 1L,
            permission = ScheduleSharePermission.VIEWER,
            tokenHash = ShareInvitationTokenHasher.hash("plain-token"),
            expiresAt = Instant.parse("2026-07-12T00:00:00Z"),
            maxAcceptCount = 1,
        )
        whenever(invitationRepository.findByTokenHashAndDeletedFalse(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationRepository.findByTokenHashForUpdate(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationAcceptanceRepository.findByInvitationIdAndMemberId(70L, 2L))
            .thenReturn(null)
        whenever(memberRepository.findByIdForUpdate(2L))
            .thenReturn(Member(id = 2L, name = "Target", password = "Password1!", email = "target@example.com"))
        whenever(scheduleRepository.findActiveForTravelPlanUpdate(10L))
            .thenReturn(schedule(10L, 1L))
        whenever(scheduleRepository.findById(10L))
            .thenReturn(Optional.of(schedule(10L, 1L)))
        whenever(scheduleShareRepository.findByScheduleIdAndTargetMemberId(10L, 2L))
            .thenReturn(null)
        whenever(scheduleShareRepository.saveAndFlush(any<ScheduleShare>()))
            .thenAnswer { invocation ->
                invocation.getArgument<ScheduleShare>(0).apply { id = 80L }
            }
        whenever(invitationRepository.saveAndFlush(invitation)).thenReturn(invitation)

        val result = service.acceptInvitation(
            currentMemberId = 2L,
            token = "plain-token",
            presentedSessionGeneration = 0L,
        )

        verify(scheduleShareRepository).saveAndFlush(check {
            assertEquals(10L, it.scheduleId)
            assertEquals(1L, it.ownerMemberId)
            assertEquals(2L, it.targetMemberId)
        })
        assertEquals(ScheduleShareInvitationStatus.ACCEPTED, invitation.status)
        assertEquals(2L, invitation.acceptedMemberId)
        assertEquals("80", result.share.id)
        assertEquals("공유 일정", result.scheduleTitle)
    }

    @Test
    fun `acceptInvitation rejects expired invitation without relying on rolled back status mutation`() {
        val invitation = ScheduleShareInvitation(
            id = 70L,
            resourceType = ScheduleShareResourceType.CATEGORY,
            resourceId = 7L,
            ownerMemberId = 1L,
            permission = ScheduleSharePermission.VIEWER,
            tokenHash = ShareInvitationTokenHasher.hash("plain-token"),
            expiresAt = Instant.parse("2026-07-10T00:00:00Z"),
            maxAcceptCount = 1,
        )
        whenever(invitationRepository.findByTokenHashAndDeletedFalse(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationRepository.findByTokenHashForUpdate(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationAcceptanceRepository.findByInvitationIdAndMemberId(70L, 2L))
            .thenReturn(null)
        whenever(memberRepository.findByIdForUpdate(2L))
            .thenReturn(Member(id = 2L, name = "Target", password = "Password1!", email = "target@example.com"))
        val category = ScheduleCategory(
            id = 7L,
            memberId = 1L,
            title = "팀",
        )
        val scope = org.mockito.kotlin.mock<com.noLate.schedule.infrastructure.ScheduleCategoryScope>()
        whenever(scope.getCalendarId()).thenReturn(null)
        whenever(categoryRepository.findActiveScope(7L)).thenReturn(scope)
        whenever(categoryRepository.findActiveForScheduleAssignment(7L)).thenReturn(category)

        val error = assertThrows<BusinessException> {
            service.acceptInvitation(
                currentMemberId = 2L,
                token = "plain-token",
                presentedSessionGeneration = 0L,
            )
        }
        assertEquals(ErrorCode.INVALID_STATE, error.errorCode)
        assertEquals(ScheduleShareInvitationStatus.PENDING, invitation.status)
        assertEquals(ScheduleShareInvitationStatus.EXPIRED, invitation.effectiveStatus(clock.instant()))
        assertEquals(
            ScheduleShareInvitationStatus.EXPIRED,
            invitation.toDto(effectiveAt = clock.instant()).status,
        )
    }

    @Test
    fun `acceptInvitation rejects revoked invitation before creating a share`() {
        val invitation = ScheduleShareInvitation(
            id = 70L,
            resourceType = ScheduleShareResourceType.SCHEDULE,
            resourceId = 10L,
            ownerMemberId = 1L,
            permission = ScheduleSharePermission.VIEWER,
            tokenHash = ShareInvitationTokenHasher.hash("plain-token"),
            status = ScheduleShareInvitationStatus.REVOKED,
            expiresAt = Instant.parse("2026-07-12T00:00:00Z"),
            maxAcceptCount = 1,
        )
        whenever(invitationRepository.findByTokenHashAndDeletedFalse(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationRepository.findByTokenHashForUpdate(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationAcceptanceRepository.findByInvitationIdAndMemberId(70L, 2L))
            .thenReturn(null)
        whenever(memberRepository.findByIdForUpdate(2L))
            .thenReturn(Member(id = 2L, name = "Target", password = "Password1!", email = "target@example.com"))
        whenever(scheduleRepository.findActiveForTravelPlanUpdate(10L))
            .thenReturn(schedule(10L, 1L))

        val error = assertThrows<BusinessException> {
            service.acceptInvitation(
                currentMemberId = 2L,
                token = "plain-token",
                presentedSessionGeneration = 0L,
            )
        }

        assertEquals(ErrorCode.INVALID_STATE, error.errorCode)
        assertEquals(ScheduleShareInvitationStatus.REVOKED, invitation.status)
        verify(scheduleRepository, never()).findOwnedScheduleDetail(any(), any())
        verify(scheduleShareRepository, never()).saveAndFlush(any())
        verify(invitationAcceptanceRepository, never()).saveAndFlush(any())
    }

    @Test
    fun `repeated acceptance by the same member returns the active grant without consuming the link again`() {
        val invitation = ScheduleShareInvitation(
            id = 70L,
            resourceType = ScheduleShareResourceType.SCHEDULE,
            resourceId = 10L,
            ownerMemberId = 1L,
            permission = ScheduleSharePermission.VIEWER,
            tokenHash = ShareInvitationTokenHasher.hash("plain-token"),
            status = ScheduleShareInvitationStatus.ACCEPTED,
            expiresAt = Instant.parse("2026-07-12T00:00:00Z"),
            maxAcceptCount = 1,
            acceptedCount = 1,
            acceptedMemberId = 2L,
        )
        val share = ScheduleShare(
            id = 80L,
            scheduleId = 10L,
            ownerMemberId = 1L,
            targetMemberId = 2L,
        )
        whenever(invitationRepository.findByTokenHashAndDeletedFalse(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationRepository.findByTokenHashForUpdate(invitation.tokenHash))
            .thenReturn(invitation)
        whenever(invitationAcceptanceRepository.findByInvitationIdAndMemberId(70L, 2L))
            .thenReturn(
                ScheduleShareInvitationAcceptance(
                    id = 90L,
                    invitationId = 70L,
                    memberId = 2L,
                    acceptedAt = clock.instant(),
                )
            )
        whenever(memberRepository.findByIdForUpdate(2L))
            .thenReturn(Member(id = 2L, name = "Target", email = "target@example.com"))
        whenever(scheduleRepository.findActiveForTravelPlanUpdate(10L))
            .thenReturn(schedule(10L, 1L))
        whenever(scheduleRepository.findById(10L))
            .thenReturn(Optional.of(schedule(10L, 1L)))
        whenever(scheduleShareRepository.findByScheduleIdAndTargetMemberId(10L, 2L))
            .thenReturn(share)

        val result = service.acceptInvitation(2L, "plain-token", 0L)

        assertEquals("80", result.share.id)
        assertEquals("공유 일정", result.scheduleTitle)
        assertEquals(1, invitation.acceptedCount)
        verify(invitationRepository, never()).saveAndFlush(any())
        verify(invitationAcceptanceRepository, never()).saveAndFlush(any())
    }

    @Test
    fun `stale owner generation cannot create an invitation`() {
        whenever(memberRepository.findByIdForUpdate(1L)).thenReturn(
            Member(
                id = 1L,
                name = "Owner",
                password = "Password1!",
                email = "owner@example.com",
                sessionGeneration = 2L,
            )
        )

        val error = assertThrows<BusinessException> {
            service.createScheduleInvitation(
                ownerMemberId = 1L,
                scheduleId = 10L,
                permission = ScheduleSharePermission.VIEWER,
                ttlHours = 24,
                maxAcceptCount = 1,
                presentedSessionGeneration = 1L,
            )
        }

        assertEquals(ErrorCode.INVALID_TOKEN, error.errorCode)
        verify(scheduleRepository, org.mockito.kotlin.never()).findActiveForTravelPlanUpdate(any())
        verify(invitationRepository, org.mockito.kotlin.never()).saveAndFlush(any())
    }

    private fun schedule(id: Long, ownerId: Long): Schedule =
        Schedule(
            id = id,
            memberId = ownerId,
            title = "공유 일정",
            startAt = Instant.parse("2026-07-11T01:00:00Z"),
            endAt = Instant.parse("2026-07-11T02:00:00Z"),
        ).apply {
            updateCategorySnapshot("1", "팀", "#2196f3")
        }
}

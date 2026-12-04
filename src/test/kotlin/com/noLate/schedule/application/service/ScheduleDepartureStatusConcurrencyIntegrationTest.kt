package com.noLate.schedule.application.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.member.domain.member.Member
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.notification.application.service.PushEventOutboxService
import com.noLate.notification.application.service.PushEventOutboxWriter
import com.noLate.notification.domain.PushManifestState
import com.noLate.notification.domain.PushOutboxDispatchStatus
import com.noLate.notification.infrastructure.AppNotificationRepository
import com.noLate.notification.infrastructure.PushDeliveryRepository
import com.noLate.notification.infrastructure.PushSendHistoryRepository
import com.noLate.schedule.domain.Schedule
import com.noLate.schedule.domain.ScheduleArrivalObservationSource
import com.noLate.schedule.domain.EtaAccuracyEligibilityReason
import com.noLate.schedule.domain.ScheduleShare
import com.noLate.schedule.domain.ScheduleSharePermission
import com.noLate.schedule.domain.ScheduleShareStatus
import com.noLate.schedule.domain.SchedulePushJob
import com.noLate.schedule.domain.SchedulePushJobStatus
import com.noLate.schedule.domain.ScheduleTravelMode
import com.noLate.schedule.domain.TrafficSource
import com.noLate.schedule.infrastructure.ScheduleDepartureStatusRepository
import com.noLate.schedule.infrastructure.ScheduleEtaAccuracyObservationRepository
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import com.noLate.schedule.infrastructure.ScheduleRepository
import com.noLate.schedule.infrastructure.ScheduleShareRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.event.EventListener
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@DataJpaTest
@Import(
    ScheduleDepartureStatusService::class,
    ScheduleEtaAccuracyService::class,
    ScheduleDeparturePushNotificationListener::class,
    PushEventOutboxService::class,
    PushEventOutboxWriter::class,
    ScheduleSharingAvailabilityPolicy::class,
    ScheduleDepartureConcurrencyTestConfig::class,
)
@TestPropertySource(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:schedule-departure;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.sql.init.mode=never",
        "schedule.sharing.enabled=true",
    ]
)
class ScheduleDepartureStatusConcurrencyIntegrationTest @Autowired constructor(
    private val service: ScheduleDepartureStatusService,
    private val memberRepository: MemberRepository,
    private val scheduleRepository: ScheduleRepository,
    private val shareRepository: ScheduleShareRepository,
    private val departureStatusRepository: ScheduleDepartureStatusRepository,
    private val pushJobRepository: SchedulePushJobRepository,
    private val etaAccuracyObservationRepository: ScheduleEtaAccuracyObservationRepository,
    private val etaAccuracyService: ScheduleEtaAccuracyService,
    private val pushSendHistoryRepository: PushSendHistoryRepository,
    private val appNotificationRepository: AppNotificationRepository,
    private val pushDeliveryRepository: PushDeliveryRepository,
    private val eventRecorder: ScheduleDepartureEventRecorder,
    private val fenceObserver: ScheduleDepartureFenceTestObserver,
    private val transactionManager: PlatformTransactionManager,
) {
    @MockitoBean
    lateinit var departureEtaService: ScheduleDepartureEtaService

    @BeforeEach
    fun resetObserver() {
        eventRecorder.events.clear()
        fenceObserver.reset()
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `concurrent departure requests persist one status and publish one push event`() {
        val fixture = createFixture()
        val callCount = 8
        val executor = Executors.newFixedThreadPool(callCount)
        val ready = CountDownLatch(callCount)
        val start = CountDownLatch(1)
        val done = CountDownLatch(callCount)
        val failures = ConcurrentLinkedQueue<Throwable>()

        repeat(callCount) {
            executor.submit {
                ready.countDown()
                start.await()
                try {
                    service.markDeparted(fixture.targetMemberId, fixture.scheduleId)
                } catch (error: Throwable) {
                    failures.add(error)
                } finally {
                    done.countDown()
                }
            }
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "동시 출발 요청 작업자가 제한 시간 안에 준비되어야 한다.")
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS), "동시 출발 요청이 제한 시간 안에 완료되어야 한다.")
        executor.shutdownNow()

        assertTrue(failures.isEmpty(), failures.joinToString { it.stackTraceToString() })

        val statuses = departureStatusRepository.findAllByScheduleIdAndDeletedFalse(fixture.scheduleId)
        assertEquals(1, statuses.size)
        assertEquals(fixture.targetMemberId, statuses.single().memberId)
        assertNotNull(statuses.single().departedAt)

        // 상태 row를 만든 최초 요청만 true 전환을 얻으므로 푸시 이벤트도 정확히 하나여야 한다.
        assertEquals(1, eventRecorder.events.size)
        assertEquals(fixture.targetMemberId, eventRecorder.events.single().departedMemberId)

        // BEFORE_COMMIT listener는 출발 상태와 같은 transaction에 immutable outbox만 저장한다.
        // provider/history 처리는 commit 이후 별도 drainer가 맡으므로 아직 발송 이력은 없어야 한다.
        assertTrue(pushSendHistoryRepository.findAll().isEmpty())
        val appNotifications = appNotificationRepository.findAllByMemberIdOrderByIdDesc(
            fixture.ownerMemberId
        )
        assertEquals(1, appNotifications.size)
        val outbox = appNotifications.single()
        assertEquals("SCHEDULE_PARTICIPANT_DEPARTED", outbox.type)
        assertEquals(fixture.scheduleId, outbox.scheduleId)
        assertEquals(PushManifestState.FROZEN, outbox.manifestState)
        assertEquals(0, outbox.manifestRecipientCount)
        assertEquals(PushOutboxDispatchStatus.PENDING, outbox.dispatchStatus)
        assertNotNull(outbox.nextDispatchAt)
        assertTrue(
            pushDeliveryRepository.findAllByMemberIdAndEventKeyOrderByIdAsc(
                fixture.ownerMemberId,
                outbox.logicalEventKey,
            ).isEmpty()
        )
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `share revoke committed after preview is observed before departure mutation`() {
        val fixture = createFixture()
        fenceObserver.blockNext()
        val executor = Executors.newSingleThreadExecutor()
        val departure = executor.submit<Throwable?> {
            runCatching {
                TransactionTemplate(transactionManager).apply {
                    isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
                }.executeWithoutResult {
                    val memberFence = service.lockNotificationActionMembers(
                        memberId = fixture.targetMemberId,
                        scheduleId = fixture.scheduleId,
                        presentedSessionGeneration = 0L,
                    )
                    service.markDeparted(
                        fixture.targetMemberId,
                        fixture.scheduleId,
                        memberFence,
                    )
                }
            }.exceptionOrNull()
        }

        assertTrue(
            fenceObserver.previewed.await(5, TimeUnit.SECONDS),
            "departure action must stop after its non-locking recipient preview",
        )
        TransactionTemplate(transactionManager).executeWithoutResult {
            memberRepository.findByIdForUpdate(fixture.targetMemberId)
            val share = requireNotNull(
                shareRepository.findByScheduleIdAndTargetMemberId(
                    fixture.scheduleId,
                    fixture.targetMemberId,
                )
            )
            share.revoke()
            shareRepository.saveAndFlush(share)
        }
        fenceObserver.release.countDown()

        val failure = departure.get(10, TimeUnit.SECONDS)
        executor.shutdownNow()

        assertTrue(failure is com.noLate.global.error.BusinessException)
        assertEquals(
            com.noLate.global.error.ErrorCode.SCHEDULE_NOT_FOUND,
            (failure as com.noLate.global.error.BusinessException).errorCode,
        )
        assertTrue(
            departureStatusRepository
                .findAllByScheduleIdAndDeletedFalse(fixture.scheduleId)
                .isEmpty(),
        )
        assertTrue(
            eventRecorder.events.none { it.scheduleId == fixture.scheduleId },
        )
        assertTrue(
            appNotificationRepository
                .findAllByMemberIdOrderByIdDesc(fixture.ownerMemberId)
                .none { it.scheduleId == fixture.scheduleId },
        )
        assertEquals(
            ScheduleShareStatus.REVOKED,
            requireNotNull(
                shareRepository.findByScheduleIdAndTargetMemberId(
                    fixture.scheduleId,
                    fixture.targetMemberId,
                )
            ).status,
        )
    }

    @Test
    fun `legacy car lookup requires the same member and the evaluation frozen on departure`() {
        val fixture = createFixture()
        val at = Instant.parse("2026-07-22T01:19:00Z")
        val job = pushJobRepository.saveAndFlush(SchedulePushJob.create(
            fixture.targetMemberId, fixture.scheduleId, at.plusSeconds(2400), at.plusSeconds(60), at.minusSeconds(3600), 10,
        ).apply {
            finishCheck(travelMinutes = 35, recommendedDepartureAt = at, pushSent = false, notifiedDepartureAt = null,
                nextCheckAt = null, completeAfterCheck = true, etaSource = TrafficSource.LIVE_PROVIDER,
                etaTravelMode = ScheduleTravelMode.CAR, liveFetchedAt = at, predictedArrivalAt = at.plusSeconds(2100), now = at)
            cancel(departed = true)
        })
        val ids = listOf(fixture.scheduleId)
        assertTrue(pushJobRepository.findFrozenDrivingScheduleIds(fixture.targetMemberId, ids).isEmpty())
        val snapshot = com.noLate.schedule.domain.ScheduleDepartureStatus(scheduleId = fixture.scheduleId,
            memberId = fixture.targetMemberId, departedAt = at.plusSeconds(4))
        assertTrue(snapshot.freezeEtaSnapshot(job))
        departureStatusRepository.saveAndFlush(snapshot)
        assertEquals(ids, pushJobRepository.findFrozenDrivingScheduleIds(fixture.targetMemberId, ids))
        assertTrue(pushJobRepository.findFrozenDrivingScheduleIds(fixture.ownerMemberId, ids).isEmpty())
        job.cancel()
        pushJobRepository.saveAndFlush(job)
        assertTrue(pushJobRepository.findFrozenDrivingScheduleIds(fixture.targetMemberId, ids).isEmpty())
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `operational depart then cancel preserves ETA snapshot used by arrival observation`() {
        val fixture = createFixture()
        val evaluatedAt = Instant.parse("2026-07-22T01:19:00Z")
        val predictedArrivalAt = Instant.parse("2026-07-22T01:55:00Z")
        val job = pushJobRepository.saveAndFlush(
            SchedulePushJob.create(
                memberId = fixture.targetMemberId,
                scheduleId = fixture.scheduleId,
                scheduleAt = Instant.parse("2026-07-22T02:00:00Z"),
                departureAt = Instant.parse("2026-07-22T01:20:00Z"),
                monitorStartAt = Instant.parse("2026-07-22T00:20:00Z"),
                intervalMinutes = 20,
            ).apply {
                finishCheck(
                    travelMinutes = 35,
                    recommendedDepartureAt = Instant.parse("2026-07-22T01:20:00Z"),
                    pushSent = false,
                    notifiedDepartureAt = null,
                    nextCheckAt = null,
                    completeAfterCheck = true,
                    etaSource = TrafficSource.LIVE_PROVIDER,
                    liveFetchedAt = evaluatedAt,
                    etaStale = false,
                    predictedArrivalAt = predictedArrivalAt,
                    etaTravelMode = ScheduleTravelMode.TRANSIT,
                    now = evaluatedAt,
                )
            }
        )

        service.markDeparted(fixture.targetMemberId, fixture.scheduleId)
        TransactionTemplate(transactionManager).executeWithoutResult {
            val locked = requireNotNull(
                pushJobRepository.findByScheduleIdAndMemberIdForUpdate(
                    fixture.scheduleId,
                    fixture.targetMemberId,
                )
            )
            locked.cancel()
            pushJobRepository.saveAndFlush(locked)
        }

        val canceled = requireNotNull(
            pushJobRepository.findByScheduleIdAndMemberId(
                fixture.scheduleId,
                fixture.targetMemberId,
            )
        )
        assertEquals(SchedulePushJobStatus.CANCELED, canceled.status)
        assertEquals(null, canceled.lastPredictedArrivalAt)
        val status = departureStatusRepository
            .findByScheduleIdAndMemberIdAndDeletedFalse(
                fixture.scheduleId,
                fixture.targetMemberId,
            )
        assertEquals(predictedArrivalAt, status?.etaSnapshotPredictedArrivalAt)
        assertEquals(job.id, status?.etaSnapshotPushJobId)

        val observation = etaAccuracyService.recordArrival(
            fixture.targetMemberId,
            fixture.scheduleId,
            Instant.parse("2026-07-22T01:20:00Z"),
            ScheduleArrivalObservationSource.USER_NOW,
            30,
        )

        assertEquals(job.id, observation.pushJobId)
        assertEquals(predictedArrivalAt, observation.predictedArrivalAt)
        assertFalse(observation.accuracyEligible)
        assertEquals(
            EtaAccuracyEligibilityReason.UNVERIFIED_USER_NOW,
            observation.accuracyEligibilityReason,
        )
        assertEquals(1, etaAccuracyObservationRepository.count())
    }

    private fun createFixture(): DepartureConcurrencyFixture {
        val suffix = System.nanoTime()
        val owner = memberRepository.saveAndFlush(
            Member(
                name = "Owner",
                password = "Password1!",
                email = "departure-owner-$suffix@example.com",
            )
        )
        val target = memberRepository.saveAndFlush(
            Member(
                name = "Target",
                password = "Password1!",
                email = "departure-target-$suffix@example.com",
            )
        )
        val schedule = scheduleRepository.saveAndFlush(
            Schedule(
                memberId = requireNotNull(owner.id),
                title = "동시 출발 일정",
                startAt = Instant.parse("2026-07-22T02:00:00Z"),
                endAt = Instant.parse("2026-07-22T03:00:00Z"),
            ).apply {
                updateCategorySnapshot("5", "공유", "#2979FF")
            }
        )
        shareRepository.saveAndFlush(
            ScheduleShare(
                scheduleId = requireNotNull(schedule.id),
                ownerMemberId = requireNotNull(owner.id),
                targetMemberId = requireNotNull(target.id),
                permission = ScheduleSharePermission.VIEWER,
            )
        )

        return DepartureConcurrencyFixture(
            scheduleId = requireNotNull(schedule.id),
            ownerMemberId = requireNotNull(owner.id),
            targetMemberId = requireNotNull(target.id),
        )
    }
}

@TestConfiguration
class ScheduleDepartureConcurrencyTestConfig {
    @Bean
    fun departureClock(): Clock = Clock.fixed(
        Instant.parse("2026-07-22T01:20:00Z"),
        ZoneOffset.UTC,
    )

    @Bean
    fun departureEventRecorder(): ScheduleDepartureEventRecorder = ScheduleDepartureEventRecorder()

    @Bean
    fun departureFenceObserver(): ScheduleDepartureFenceTestObserver =
        ScheduleDepartureFenceTestObserver()

    @Bean
    fun departureObjectMapper(): ObjectMapper = jacksonObjectMapper()
}

class ScheduleDepartureEventRecorder {
    val events = ConcurrentLinkedQueue<ScheduleParticipantDepartedEvent>()

    @EventListener
    fun record(event: ScheduleParticipantDepartedEvent) {
        events.add(event)
    }
}

class ScheduleDepartureFenceTestObserver : ScheduleDepartureFenceObserver {
    @Volatile
    var previewed = CountDownLatch(0)

    @Volatile
    var release = CountDownLatch(0)

    fun reset() {
        previewed = CountDownLatch(0)
        release = CountDownLatch(0)
    }

    fun blockNext() {
        previewed = CountDownLatch(1)
        release = CountDownLatch(1)
    }

    override fun afterRecipientPreview(memberId: Long, scheduleId: Long) {
        if (previewed.count == 0L) return
        previewed.countDown()
        check(release.await(5, TimeUnit.SECONDS)) {
            "Timed out waiting for the revoke transaction."
        }
    }
}

private data class DepartureConcurrencyFixture(
    val scheduleId: Long,
    val ownerMemberId: Long,
    val targetMemberId: Long,
)

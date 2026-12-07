package com.noLate.schedule.application.service

import com.noLate.member.infrastructure.MemberRepository
import com.noLate.subscription.domain.SubscriptionPlan
import com.noLate.schedule.application.service.policy.EtaRefreshCadencePolicy
import com.noLate.notification.liveactivity.application.LiveActivityLifecyclePublisher
import com.noLate.schedule.domain.ScheduleEtaEvaluationHistory
import com.noLate.schedule.domain.SchedulePushJob
import com.noLate.schedule.domain.SchedulePushJobStatus
import com.noLate.schedule.infrastructure.ScheduleEtaEvaluationHistoryRepository
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.data.domain.PageRequest
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 다중 인스턴스 worker의 짧은 DB transaction 경계를 담당한다.
 *
 * due row 잠금/PROCESSING 전이는 provider 호출 전에 커밋하고, 실제 ETA 조회와 발송은 잠금을
 * 보유하지 않은 별도 transaction에서 수행한다. 완료 전이는 다시 REQUIRES_NEW로 커밋하며,
 * 계산 결과가 요구한 native alarm 상태와 alarm outbox도 같은 transaction에 참여시킨다.
 */
@Service
class SchedulePushJobCoordinator private constructor(
    private val repository: SchedulePushJobRepository,
    private val memberRepository: MemberRepository?,
    private val entityManager: EntityManager?,
    private val departureAlarmSyncService: DepartureAlarmSyncService?,
    private val liveActivityLifecyclePublisher: LiveActivityLifecyclePublisher?,
    private val scheduleEtaEvaluationHistoryRepository: ScheduleEtaEvaluationHistoryRepository?,
    @Suppress("UNUSED_PARAMETER") legacyTestBoundary: Boolean,
    ) {
    @Autowired
    constructor(
        repository: SchedulePushJobRepository,
        memberRepository: MemberRepository,
        entityManager: EntityManager,
        departureAlarmSyncServiceProvider: ObjectProvider<DepartureAlarmSyncService>,
        liveActivityLifecyclePublisherProvider: ObjectProvider<LiveActivityLifecyclePublisher>,
        scheduleEtaEvaluationHistoryRepository: ScheduleEtaEvaluationHistoryRepository,
    ) : this(
        repository,
        memberRepository,
        entityManager,
        departureAlarmSyncServiceProvider.getIfAvailable(),
        liveActivityLifecyclePublisherProvider.getIfAvailable(),
        scheduleEtaEvaluationHistoryRepository,
        false,
    )

    /** Unit tests that exercise detached worker policy without a persistence member fixture. */
    internal constructor(
        repository: SchedulePushJobRepository,
        departureAlarmSyncService: DepartureAlarmSyncService? = null,
        liveActivityLifecyclePublisher: LiveActivityLifecyclePublisher? = null,
        scheduleEtaEvaluationHistoryRepository: ScheduleEtaEvaluationHistoryRepository? = null,
    ) : this(
        repository,
        null,
        null,
        departureAlarmSyncService,
        liveActivityLifecyclePublisher,
        scheduleEtaEvaluationHistoryRepository,
        true,
    )

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun claimNextDueJob(now: Instant, workerId: String): SchedulePushJob? {
        if (memberRepository == null) {
            val legacyTestJob = repository
                .findAllByStatusAndNextCheckAtLessThanEqualOrderByNextCheckAtAsc(
                    SchedulePushJobStatus.ACTIVE,
                    now,
                    PageRequest.of(0, 1),
                )
                .singleOrNull()
                ?: return null
            legacyTestJob.startProcessing(workerId, now)
            repository.flush()
            return detachClaimedJob(legacyTestJob)
        }
        val candidate = repository
            .findDueCandidates(
                SchedulePushJobStatus.ACTIVE,
                now,
                PageRequest.of(0, 1),
            )
            .singleOrNull()
            ?: return null
        val member = memberRepository.findByIdForUpdate(candidate.memberId)?.takeUnless { it.deleted } ?: return null
        val dueJob = repository.findByIdForUpdate(candidate.id)
            ?.takeIf {
                it.memberId == candidate.memberId &&
                    it.status == SchedulePushJobStatus.ACTIVE &&
                    !it.nextCheckAt.isAfter(now)
            }
            ?: return null
        dueJob.startProcessing(workerId, now, premium = member.subscriptionPlan == SubscriptionPlan.PREMIUM)
        repository.flush()
        return detachClaimedJob(dueJob)
    }

    /**
     * 명시한 회원·일정 한 건만 선점한다. 전역 due 검색이나 다른 작업의 lease 복구는 하지 않는다.
     * 일반 worker와 같은 member -> job 잠금 순서 및 due 조건을 지켜 서로 중복 선점하지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun claimDueJobForSchedule(
        memberId: Long,
        scheduleId: Long,
        now: Instant,
        workerId: String,
    ): SchedulePushJob? {
        require(memberId > 0 && scheduleId > 0) { "Scoped ETA job IDs must be positive." }
        // 회원 확인을 생략하는 legacy 단위 테스트 경계에서도 이 진입점은 fail-closed한다.
        val member = memberRepository?.findByIdForUpdate(memberId)?.takeUnless { it.deleted } ?: return null
        val job = repository.findByScheduleIdAndMemberIdForUpdate(scheduleId, memberId)
            ?.takeIf {
                it.memberId == memberId && it.scheduleId == scheduleId &&
                    it.status == SchedulePushJobStatus.ACTIVE && !it.nextCheckAt.isAfter(now)
            }
            ?: return null
        job.startProcessing(workerId, now, premium = member.subscriptionPlan == SubscriptionPlan.PREMIUM)
        repository.flush()
        return detachClaimedJob(job)
    }

    /** Bounded, repeatable rollout of existing jobs using the same member -> job lock order. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun alignLegacyEtaCadences(now: Instant, batchSize: Int): Int {
        val candidates = repository.findCadenceCandidates(
            SchedulePushJobStatus.ACTIVE,
            EtaRefreshCadencePolicy.INTERVAL_MINUTES,
            PageRequest.of(0, batchSize.coerceIn(1, 200)),
        )
        for (candidate in candidates) {
            // Lock even deleted members so historical rows cannot starve later candidates.
            memberRepository?.findByIdForUpdate(candidate.memberId)
            val job = repository.findByIdForUpdate(candidate.id) ?: continue
            if (job.memberId != candidate.memberId) continue
            job.alignEtaCadence(EtaRefreshCadencePolicy.INTERVAL_MINUTES, now)
        }
        repository.flush()
        return candidates.size
    }

    /**
     * open-in-view가 켜진 웹 요청에서는 REQUIRES_NEW claim이 끝나도 요청 범위
     * EntityManager가 entity를 계속 관리할 수 있다. provider 처리 뒤 별도 persist
     * transaction이 version을 올렸을 때 요청 범위 flush가 이전 version을 다시 쓰지 않도록
     * worker에 넘기기 전에 반드시 분리한다.
     */
    private fun detachClaimedJob(job: SchedulePushJob): SchedulePushJob {
        entityManager?.detach(job)
        return job
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun recoverStaleProcessingJobs(
        now: Instant,
        processingTimeoutMinutes: Long,
        deliveryGraceMinutes: Long,
        batchSize: Int,
    ): Int {
        val timeoutBoundary = now.minus(processingTimeoutMinutes, ChronoUnit.MINUTES)
        if (memberRepository == null) {
            val legacyTestJobs = repository
                .findAllByStatusAndLockedAtLessThanEqualOrderByLockedAtAsc(
                    SchedulePushJobStatus.PROCESSING,
                    timeoutBoundary,
                    PageRequest.of(0, batchSize.coerceIn(1, 200)),
                )
            legacyTestJobs.forEach { job ->
                if (job.isPastDeliveryWindow(now, deliveryGraceMinutes)) {
                    job.complete()
                } else {
                    job.recoverProcessingTimeout(
                        reason = "Processing timeout. lockedBy=${job.lockedBy}, lockedAt=${job.lockedAt}",
                        nextCheckAt = now,
                    )
                }
            }
            repository.flush()
            return legacyTestJobs.size
        }
        val candidates = repository
            .findStaleCandidates(
                SchedulePushJobStatus.PROCESSING,
                timeoutBoundary,
                PageRequest.of(0, batchSize.coerceIn(1, 200)),
            )
        if (candidates.isEmpty()) return 0
        val activeMemberIds = memberRepository.findAllByIdsForUpdate(
            candidates.map { it.memberId }.distinct().sorted(),
        ).asSequence()
            .filterNot { it.deleted }
            .map { it.id }
            .toSet()
        val staleJobs = candidates.asSequence()
            .filter { it.memberId in activeMemberIds }
            .mapNotNull { it.id }
            .sorted()
            .mapNotNull(repository::findByIdForUpdate)
            .filter {
                it.memberId in activeMemberIds &&
                    it.status == SchedulePushJobStatus.PROCESSING &&
                    it.lockedAt?.isAfter(timeoutBoundary) == false
            }
            .toList()
        staleJobs.forEach { job ->
            if (job.isPastDeliveryWindow(now, deliveryGraceMinutes)) {
                job.complete()
                departureAlarmSyncService?.cancel(job.memberId, job.scheduleId)
                liveActivityLifecyclePublisher?.endMemberSchedule(
                    job.memberId,
                    job.scheduleId,
                    "STALE_JOB_EXPIRED",
                )
            } else {
                job.recoverProcessingTimeout(
                    reason = "Processing timeout. lockedBy=${job.lockedBy}, lockedAt=${job.lockedAt}",
                    nextCheckAt = now,
                )
            }
        }
        repository.flush()
        return staleJobs.size
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun persist(
        job: SchedulePushJob,
        workerId: String,
        alarmIntent: SchedulePushAlarmIntent? = null,
        liveActivityEndReason: String? = null,
        // Worker에서 생성한 이력을 실제 저장 담당자에게 전달한다.
        scheduleEtaEvaluationHistory : ScheduleEtaEvaluationHistory ? = null,
    ): Boolean {
        if (memberRepository != null &&
            memberRepository.findByIdForUpdate(job.memberId)?.deleted != false
        ) {
            return false
        }
        job.id?.let { jobId ->
            val current = repository.findByIdForUpdate(jobId) ?: return false
            check(
                current.status == SchedulePushJobStatus.PROCESSING &&
                    current.lockedBy == workerId
            ) {
                "Schedule push job lease lost. jobId=$jobId, expectedWorker=$workerId, " +
                    "actualStatus=${current.status}, actualWorker=${current.lockedBy}"
            }
        }
        repository.saveAndFlush(job)
        // ETA 이력 저장
        if(scheduleEtaEvaluationHistory != null) {
            require(
                scheduleEtaEvaluationHistory.jobId == job.id &&
                scheduleEtaEvaluationHistory.scheduleId == job.scheduleId &&
                scheduleEtaEvaluationHistory.memberId == job.memberId
            ){
                "ETA 이력의 작업,일정,회원 정보가 저장할 작업과 일치해야 합니다."
            }

            val historyRepository = checkNotNull(scheduleEtaEvaluationHistoryRepository) {
                "ETA 이력을 저장할려면 이력 Repository가 필요 합니다."
            }

            historyRepository.saveAndFlush(scheduleEtaEvaluationHistory)
        }

        // BEFORE_COMMIT alarm outbox까지 이 transaction에 참여한다. 둘 중 하나라도 실패하면
        // PROCESSING lease를 남겨 stale recovery가 동일 ETA 전이를 안전하게 다시 평가한다.
        applyAlarmIntent(alarmIntent)
        // Terminal lifecycle intent is an outbox row in this exact REQUIRES_NEW source
        // transaction. A later process crash can delay projection, but cannot lose the END.
        if (liveActivityEndReason != null) {
            liveActivityLifecyclePublisher?.endMemberSchedule(
                job.memberId,
                job.scheduleId,
                liveActivityEndReason,
            )
        }
        return true
    }

    private fun applyAlarmIntent(intent: SchedulePushAlarmIntent?) {
        val alarmService = departureAlarmSyncService ?: return
        when (intent) {
            null -> Unit
            is SchedulePushAlarmIntent.Cancel -> alarmService.cancel(
                memberId = intent.memberId,
                scheduleId = intent.scheduleId,
            )
            is SchedulePushAlarmIntent.AutomaticEta -> alarmService.synchronizeAutomaticEta(
                memberId = intent.memberId,
                scheduleId = intent.scheduleId,
                notificationEnabled = intent.notificationEnabled,
                alertMode = intent.alertMode,
                recommendedDepartureAt = intent.recommendedDepartureAt,
                scheduleTitle = intent.scheduleTitle,
                resumeCanceledAfterTransitTransferFailure =
                    intent.resumeCanceledAfterTransitTransferFailure,
                cancellationReason = intent.cancellationReason,
            )
        }
    }

    /**
     * lazy schedule route를 읽는 동안만 persistence context를 제공한다. job 자체는 claim
     * transaction에서 분리된 detached entity이며 [persist]의 독립 transaction으로 저장된다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun <T> execute(block: () -> T): T = block()
}

sealed interface SchedulePushAlarmIntent {
    data class Cancel(
        val memberId: Long,
        val scheduleId: Long,
    ) : SchedulePushAlarmIntent

    data class AutomaticEta(
        val memberId: Long,
        val scheduleId: Long,
        val notificationEnabled: Boolean,
        val alertMode: com.noLate.schedule.domain.ScheduleAlertMode,
        val recommendedDepartureAt: Instant,
        val scheduleTitle: String?,
        val resumeCanceledAfterTransitTransferFailure: Boolean,
        val cancellationReason: com.noLate.schedule.domain.DepartureAlarmCancellationReason =
            com.noLate.schedule.domain.DepartureAlarmCancellationReason.EXPLICIT_OR_TERMINAL,
    ) : SchedulePushAlarmIntent
}

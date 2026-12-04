package com.noLate.schedule.application.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.eta.application.transit.PlannedSeoulBusRouteRefresher
import com.noLate.eta.application.transit.PlannedTransitRouteRefresher
import com.noLate.schedule.application.EffectiveTransitRouteSnapshot
import com.noLate.schedule.domain.ScheduleDepartureEtaStatusDto
import com.noLate.schedule.domain.SchedulePushJob
import com.noLate.schedule.domain.SchedulePushJobStatus
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CancellationException

internal data class DepartureDetailRead(val status: ScheduleDepartureEtaStatusDto, val departed: DepartedTransitSnapshotKey?)

/** The exact personal itinerary authorized by the detail read, before querying either provider. */
internal data class DepartedTransitSnapshotKey(
    val memberId: Long, val scheduleId: Long, val jobId: Long?, val scheduleAt: Instant,
    val generation: Long, val checkCount: Int, val fingerprint: String, val json: String,
) {
    constructor(job: SchedulePushJob) : this(job.memberId, job.scheduleId, job.id, job.scheduleAt,
        job.notificationGeneration, job.checkCount, requireNotNull(job.lastEtaRouteFingerprint),
        requireNotNull(job.lastEffectiveTransitRouteJson))

    fun matches(job: SchedulePushJob) = job.status == SchedulePushJobStatus.CANCELED && job.id == jobId &&
        job.memberId == memberId && job.scheduleId == scheduleId && job.scheduleAt == scheduleAt &&
        job.checkCount == checkCount && job.notificationGeneration == generation &&
        job.lastEtaRouteFingerprint == fingerprint && job.lastEffectiveTransitRouteJson == json
}

@Service
class DepartedTransitJourneyRefresh(
    private val statuses: ScheduleDepartureEtaService,
    private val jobs: SchedulePushJobRepository,
    private val transactions: TransactionTemplate,
    private val mapper: ObjectMapper,
    private val rail: PlannedTransitRouteRefresher,
    private val bus: PlannedSeoulBusRouteRefresher,
    private val clock: Clock,
    @Value("\${eta.transit.arrival-source-max-age-seconds:120}") private val sourceMaxAgeSeconds: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun getDepartureStatus(memberId: Long, scheduleId: Long): ScheduleDepartureEtaStatusDto {
        val initial = statuses.readDepartureDetail(memberId, scheduleId)
        val key = initial.departed ?: return initial.status
        val now = clock.instant()
        val saved = statuses.timetableSnapshot(key.json, initial.status.recommendedDepartureAt)
            ?.takeIf { it.evaluationCheckCount == key.checkCount - 1 && it.evaluationNotificationGeneration == key.generation }
            ?: return initial.status
        if (saved.plannedRouteUpdate?.hasFinalAlightingReport() == true) return initial.status
        val plan = saved.departurePlanForRefresh(now)
        if (plan == null && !saved.isTrackingDeferredTransferAt(now)) return initial.status
        val prepared = saved.copy(inProgressPlannedRoute = plan, plannedSeoulBusJourney = saved.busJourneyFor(plan))
        // This clock is private to a canceled alarm job. Polls on two app screens share one provider read.
        val until = now.truncatedTo(ChronoUnit.MILLIS).plusSeconds(60)
        val claimed = transactions.execute {
            val job = jobs.findByScheduleIdAndMemberIdForUpdate(scheduleId, memberId) ?: return@execute false
            if (!key.matches(job) || job.nextCheckAt > now) return@execute false
            job.reserveDepartedTransitRead(until)
            true
        }
        if (claimed != true) return statuses.getDepartureStatus(memberId, scheduleId)
        val refreshed = try {
            refreshSavedTransitJourney(prepared, now, sourceMaxAgeSeconds, rail, bus, null)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: RuntimeException) {
            log.warn("Unable to refresh departed transit itinerary scheduleId={}, cause={}", scheduleId, ex.javaClass.simpleName)
            null
        }
        if (refreshed != null && refreshed != prepared) {
            val json = mapper.writeValueAsString(refreshed)
            transactions.executeWithoutResult {
                val job = jobs.findByScheduleIdAndMemberIdForUpdate(scheduleId, memberId)
                if (job != null && job.nextCheckAt == until && key.matches(job)) job.recordDepartedTransitRoute(json)
            }
        }
        return statuses.getDepartureStatus(memberId, scheduleId)
    }
}

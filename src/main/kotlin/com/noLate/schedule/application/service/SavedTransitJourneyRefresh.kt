package com.noLate.schedule.application.service

import com.noLate.eta.application.transit.PlannedSeoulBusRouteRefresher
import com.noLate.eta.application.transit.PlannedTransitRouteRefresher
import com.noLate.eta.application.transit.TransitTransferRealtimeGuard
import com.noLate.schedule.application.EffectiveTransitRouteSnapshot
import com.noLate.schedule.domain.PlannedJourneyArrivalBasis
import java.time.Instant

/** Refresh the remaining rides on the saved itinerary without querying a new origin or scheduling an alarm. */
internal fun refreshSavedTransitJourney(
    snapshot: EffectiveTransitRouteSnapshot,
    now: Instant,
    arrivalSourceMaxAgeSeconds: Long,
    plannedTransitRouteRefresher: PlannedTransitRouteRefresher?,
    plannedSeoulBusRouteRefresher: PlannedSeoulBusRouteRefresher?,
    plannedRideRealtimeGuard: TransitTransferRealtimeGuard?,
): EffectiveTransitRouteSnapshot {
    val plan = snapshot.inProgressPlannedRoute
    val busJourney = snapshot.plannedSeoulBusJourney
    val currentMatched = snapshot.plannedJourneyArrivalPrediction(now, arrivalSourceMaxAgeSeconds)
        ?.basis == PlannedJourneyArrivalBasis.MATCHED_TRAIN_REALTIME
    return if (plan == null) {
        val pending = snapshot.deferredSeoulBusTransfer
        val refreshed = pending?.let { plannedSeoulBusRouteRefresher?.refreshDeferred(it, now) }
        val connected = refreshed?.connected
        if (connected != null) snapshot.copy(
            inProgressPlannedRoute = connected.update.route,
            deferredSeoulBusTransfer = null,
            plannedSeoulBusJourney = connected.journey,
            plannedRouteUpdate = connected.update,
            lastUpdatedPlannedRoute = connected.update.route,
        ) else if (refreshed != null) snapshot.copy(deferredSeoulBusTransfer = refreshed.pending) else snapshot
    } else if (busJourney != null) {
        val baseline = snapshot.lastUpdatedPlannedRoute?.takeIf { busJourney.matches(it) } ?: plan
        val refreshed = plannedSeoulBusRouteRefresher?.refresh(baseline, busJourney, now,
            pendingTransferFailure = snapshot.plannedRouteUpdate?.failure != null,
            departurePlan = plan,
            previousUpdate = snapshot.plannedRouteUpdate)
        if (refreshed == null) snapshot else snapshot.copy(
            plannedSeoulBusJourney = refreshed.journey,
            plannedRouteUpdate = refreshed.update,
            lastUpdatedPlannedRoute = refreshed.update.route ?: snapshot.lastUpdatedPlannedRoute,
        )
    } else if (plannedTransitRouteRefresher != null) {
        val baseline = snapshot.lastUpdatedPlannedRoute?.takeIf { it.identity == plan.identity } ?: plan
        val update = plannedTransitRouteRefresher.refresh(baseline, now, departurePlan = plan,
            previousUpdate = snapshot.plannedRouteUpdate)
        snapshot.copy(plannedRouteUpdate = update ?: snapshot.plannedRouteUpdate,
            lastUpdatedPlannedRoute = update?.route ?: snapshot.lastUpdatedPlannedRoute)
    } else if (currentMatched) snapshot else {
        // 출발 후 출발지 재검색이 지난 열차를 버려도, 저장한 동일 마지막 편은
        // 별도로 1회만 확인한다. 이 값은 출발 알람/정상 ETA에 전달하지 않는다.
        val observation = plannedRideRealtimeGuard?.observeLastPlannedRide(plan, now)
        snapshot.copy(plannedArrivalObservation = observation)
    }
}

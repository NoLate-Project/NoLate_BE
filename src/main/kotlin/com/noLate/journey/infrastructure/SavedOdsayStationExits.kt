package com.noLate.journey.infrastructure

import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.eta.application.transit.TransitJourneyMatcher
import com.noLate.eta.domain.TransitJourneySearchRequest
import com.noLate.eta.infrastructure.routejson.SelectedTransitRouteDecoder
import com.noLate.journey.application.SavedJourneyStationExits
import com.noLate.schedule.domain.ScheduleTravelPlanDto
import java.time.Instant
import java.time.temporal.ChronoUnit

internal class SavedOdsayStationExits(
    private val provider: TransitJourneyProvider,
    private val decoder: SelectedTransitRouteDecoder,
    private val matcher: TransitJourneyMatcher,
    private val maxTravelMinutes: Int,
) {
    fun resolve(plan: ScheduleTravelPlanDto, now: Instant): SavedJourneyStationExits? {
        val selected = decoder.decode(plan.route?.toString()) ?: return null
        if (selected.provider != "odsay" || selected.provider != provider.providerId) return null
        val origin = plan.origin ?: return null
        val destination = plan.destination ?: return null
        val request = TransitJourneySearchRequest(origin.lat ?: return null, origin.lng ?: return null,
            destination.lat ?: return null, destination.lng ?: return null, now.truncatedTo(ChronoUnit.MINUTES), maxTravelMinutes)
        val candidates = matcher.findSelectedCandidates(selected, provider.search(request)).filter { journey ->
            selected.rides.zip(journey.rideLegs).all { (saved, ride) ->
                ride.from?.stableIds("odsay").orEmpty().any(saved.fromIds::contains) &&
                    ride.to?.stableIds("odsay").orEmpty().any(saved.toIds::contains)
            }
        }
        if (candidates.isEmpty()) return null
        return SavedJourneyStationExits(
            candidates.map { it.rideLegs.first().boardingStationExit }.distinct().singleOrNull(),
            candidates.map { it.rideLegs.last().alightingStationExit }.distinct().singleOrNull(),
        )
    }
}

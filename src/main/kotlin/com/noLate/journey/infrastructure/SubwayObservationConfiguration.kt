package com.noLate.journey.infrastructure

import com.noLate.admin.ApiUsage
import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.journey.application.*
import com.noLate.transit.infrastructure.SeoulTransitArrivalClient
import com.noLate.transit.infrastructure.SeoulMetroShortestPathClient
import com.noLate.transit.infrastructure.SeoulMetroStationCoordinateClient
import com.noLate.transit.infrastructure.SeoulMetroTrainRunClient
import com.noLate.eta.infrastructure.seoul.SeoulTimetableServiceDay
import com.noLate.eta.infrastructure.seoul.SeoulTransitTimetableProvider
import com.noLate.schedule.application.service.ScheduleDepartureEtaService
import com.noLate.member.infrastructure.MemberRepository
import com.noLate.schedule.application.service.ScheduleTravelPlanService
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager

/** Explicit opt-in only. No catalog is synthesized from route metadata; absent data makes zero
 * provider calls. No application property/operating default is changed by adding this bean. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix="journey.subway-observation",name=["enabled"],havingValue="true")
internal class SubwayObservationConfiguration(private val apiUsage: ApiUsage?) {
    @Bean
    @ConditionalOnProperty(prefix="journey.subway-observation",name=["official-live-enabled"],havingValue="true")
    fun officialSubwayPathClient(@Value("\${DATA_GO_KR_SUBWAY_PATH_API_KEY:}") key: String) =
        SeoulMetroShortestPathClient(key, apiUsage = apiUsage)

    @Bean
    @ConditionalOnProperty(prefix="journey.subway-observation",name=["official-live-enabled"],havingValue="true")
    fun officialSubwayStationCoordinateClient() = SeoulMetroStationCoordinateClient(apiUsage = apiUsage)

    @Bean
    @ConditionalOnProperty(prefix="eta.transit.seoul-timetable",name=["enabled"],havingValue="true")
    fun officialTrainRunClient(@Value("\${eta.transit.seoul-timetable.api-key:}") key: String,
        @Value("\${eta.transit.seoul-timetable.base-url:http://openapi.seoul.go.kr:8088}") baseUrl: String,
        @Value("\${eta.transit.seoul-timetable.allow-insecure-http:false}") allowInsecure: Boolean,
        mapper: ObjectMapper) = SeoulMetroTrainRunClient(key, baseUrl, allowInsecure, mapper, apiUsage)

    @Bean
    @ConditionalOnProperty(prefix="journey.subway-observation",name=["official-live-enabled"],havingValue="true")
    fun liveOfficialSubwayCatalog(path: SeoulMetroShortestPathClient,
        coordinates: SeoulMetroStationCoordinateClient, trainRuns: ObjectProvider<SeoulMetroTrainRunClient>,
        statuses: ScheduleDepartureEtaService, day: SeoulTimetableServiceDay, mapper: ObjectMapper): LiveOfficialSubwayServicePatternCatalog {
        val fallback = trainRuns.getIfAvailable()?.let { SavedScheduleSubwayTrainRun(statuses, day, it, mapper) }
        return LiveOfficialSubwayServicePatternCatalog({ path.fetch(it) }, { coordinates.fetch() },
            timetableRun = fallback?.let { it::resolve })
    }

    @Bean
    @ConditionalOnProperty(prefix="journey.automatic",name=["official-subway-admission-enabled"],havingValue="true")
    fun journeySubwayDeviceAdmissionVerifier(catalog: LiveOfficialSubwayServicePatternCatalog,
        timetables: ObjectProvider<SeoulTransitTimetableProvider>, trainRuns: ObjectProvider<SeoulMetroTrainRunClient>,
        statuses: ScheduleDepartureEtaService, day: SeoulTimetableServiceDay, mapper: ObjectMapper): JourneySubwayDeviceAdmissionVerifier {
        val timetable = timetables.getIfAvailable() ?: return LiveJourneySubwayDeviceAdmissionVerifier(catalog)
        val client = trainRuns.getIfAvailable() ?: return LiveJourneySubwayDeviceAdmissionVerifier(catalog)
        val runs = SavedScheduleSubwayTrainRun(statuses, day, client, mapper)
        return LiveJourneySubwayDeviceAdmissionVerifier(catalog.forDeviceAdmission { route, index, now ->
            runs.resolveStationOrder(route, index, now, timetable)
        })
    }

    @Bean fun journeySubwayObservationService(automatic: AutomaticJourneyService,mapper: ObjectMapper,
        provider: SeoulTransitArrivalClient,catalogs: ObjectProvider<SavedSubwayServicePatternCatalog>,
        members: MemberRepository,plans: ScheduleTravelPlanService,preparations: AutomaticJourneyPreparationRepository,
        em: EntityManager,manager: PlatformTransactionManager,
        @Value("\${journey.subway-observation.catalog-file:}") catalogFile: String) =
        JourneySubwayObservationService(JpaAutomaticSubwayObservationFence(automatic,members,plans,preparations,em,manager,mapper),SavedJourneySubwayObservationCheck(mapper,null,
            catalogs.getIfAvailable() ?: if(catalogFile.isNotBlank()) ReviewedSubwayCatalogLoader.load(catalogFile,mapper)
                else SavedSubwayServicePatternCatalog { _,_ -> null },
            { query -> provider.getSubwayTrainObservations(query) },enabled=true,
            arrivals = { station, line, terminal, direction ->
                provider.getSubwayArrivals(station, line, terminal, direction, 40)
            }))
}

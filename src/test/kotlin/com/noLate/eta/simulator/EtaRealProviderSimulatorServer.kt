package com.noLate.eta.simulator

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.NoLateApplication
import com.noLate.calendar.domain.CalendarDayCache
import com.noLate.calendar.domain.PublicHoliday
import com.noLate.calendar.infrastructure.CalendarDayCacheRepository
import com.noLate.calendar.infrastructure.PublicHolidayRepository
import com.noLate.eta.application.port.TransitJourneyProvider
import com.noLate.eta.application.port.TransitTimetableProvider
import com.noLate.eta.application.port.TransitTrainPositionProvider
import com.noLate.eta.domain.SeoulSubwayLine
import com.noLate.eta.domain.TransitJourneySearchRequest
import com.noLate.eta.infrastructure.seoul.SeoulTimetableServiceDayResolver
import com.noLate.notification.application.useCase.NotificationSendResult
import com.noLate.notification.application.useCase.NotificationUseCase
import com.noLate.schedule.application.EffectiveTransitRouteSnapshot
import com.noLate.schedule.application.service.SchedulePushJobWorker
import com.noLate.schedule.domain.ScheduleAlertMode
import com.noLate.schedule.domain.ScheduleCategory
import com.noLate.schedule.domain.SchedulePushJob
import com.noLate.schedule.domain.ScheduleTravelMode
import com.noLate.schedule.infrastructure.ScheduleCategoryRepository
import com.noLate.schedule.infrastructure.ScheduleEtaEvaluationHistoryRepository
import com.noLate.schedule.infrastructure.SchedulePushJobRepository
import com.noLate.schedule.infrastructure.ScheduleRepository
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.boot.SpringApplication
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.core.env.PropertiesPropertySource
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.web.util.ContentCachingResponseWrapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Properties
import javax.sql.DataSource
import io.micrometer.core.instrument.MeterRegistry
import com.noLate.transit.infrastructure.SeoulTransitArrivalClient
import com.noLate.transit.infrastructure.TransitProviderApplicationException
import com.noLate.transit.infrastructure.TransitProviderWireMetrics

/** Test-classpath only. Real providers + real clock, strictly memory-only writes. */
object EtaRealProviderSimulatorServer {
    @JvmStatic
    fun main(args: Array<String>) {
        try { run(args) } catch (error: Exception) {
            // Provider/JDBC causes can contain credential-bearing URLs; never print a stack trace.
            System.err.println("REAL_ISOLATED_FAILURE " + error.javaClass.simpleName)
            kotlin.system.exitProcess(1)
        }
    }

    private fun run(args: Array<String>) {
        check(System.getProperty("nolate.eta.real-isolated") == "true")
        val automaticDelivery = System.getProperty("nolate.eta.real-automatic-delivery") == "true"
        val driving = java.lang.Boolean.getBoolean("nolate.eta.real-driving")
        val overnightPair = java.lang.Boolean.getBoolean("nolate.eta.overnight-pair")
        require(!overnightPair || driving && automaticDelivery && args.getOrNull(2) == "odsay")
        require(!driving || automaticDelivery && args.getOrNull(1) == "--public-nowon-sillim")
        val port = System.getProperty("nolate.eta.real-isolated.port", "5523").toInt()
        val guidance = java.lang.Boolean.getBoolean("nolate.eta.real-isolated.guidance")
        val simulatorPush = java.lang.Boolean.getBoolean("nolate.eta.real-isolated.simulator-push")
        require(!simulatorPush || guidance && overnightPair && port in 5545..5548)
        val parallelGuidance = guidance && (port in 5542..5543 || simulatorPush)
        require(!guidance || overnightPair && args.getOrNull(1) == "--public-nowon-sillim" && (port == 5523 || parallelGuidance))
        val datedTimetableTarget = System.getProperty("nolate.eta.real-isolated.timetable-target")?.let(Instant::parse)
        val directEgress = System.getProperty("nolate.eta.real-isolated.direct-egress") == "true"
        val overnightTimetable = System.getProperty("nolate.eta.real-isolated.overnight-timetable") == "true"
        val adjacentRingTimetable = System.getProperty("nolate.eta.real-isolated.adjacent-ring-timetable") == "true"
        val seolleungAccess = System.getProperty("nolate.eta.real-isolated.seolleung-access") == "true"
        val omitStationTimetable = System.getProperty("nolate.eta.real-isolated.omit-station-timetable") == "true"
        val shortFirstRide = System.getProperty("nolate.eta.real-isolated.short-first-ride") == "true"
        val datedTimetablePort = port in setOf(5529, 5533) && datedTimetableTarget != null
        require(port == 5523 || parallelGuidance || (!automaticDelivery && (port == 5527 || datedTimetablePort)))
        require(!directEgress || datedTimetablePort)
        require(!overnightTimetable || datedTimetablePort && !directEgress)
        require(!adjacentRingTimetable || datedTimetablePort && !directEgress && !overnightTimetable)
        require(!seolleungAccess || datedTimetablePort && !adjacentRingTimetable && !directEgress && !overnightTimetable)
        require(!omitStationTimetable || seolleungAccess)
        require(args.size in 2..6)
        val journeyProviderId = args.getOrNull(2) ?: "tmap"
        val mixedOrder = System.getProperty("nolate.eta.real-isolated.mixed-order")
        val railOnly = System.getenv("NOLATE_ETA_ISOLATED_RAIL_ONLY") == "1"
        require(!railOnly || (mixedOrder == null && journeyProviderId == "odsay" && port == 5523))
        val observeJourneyPositions = System.getProperty("nolate.eta.real-isolated.observe-positions") == "true"
        require(!observeJourneyPositions || (journeyProviderId == "odsay" && !automaticDelivery && port == 5523 &&
            !shortFirstRide && datedTimetableTarget == null))
        require(journeyProviderId in setOf("tmap", "odsay"))
        require(!shortFirstRide || port == 5523 && journeyProviderId == "odsay" && !automaticDelivery && datedTimetableTarget == null)
        require(mixedOrder == null || (mixedOrder in setOf("bus-rail", "rail-bus") && port == 5523 &&
            journeyProviderId == "odsay" && !automaticDelivery && !shortFirstRide && !observeJourneyPositions &&
            datedTimetableTarget == null))
        // Test target selection only: a nearer future appointment lets the actual
        // observed first train enter scope without relaxing any acceptance rule.
        val targetLeadMinutes = args.getOrNull(3)?.toLong() ?: 75L
        val publicDirectSeoulBus = args[1] == "--public-gangnam-yeoksam-bus"
        require(if (publicDirectSeoulBus) targetLeadMinutes == 20L else targetLeadMinutes in setOf(70L, 75L, 80L, 90L))
        // Optional test input, not a clock/result override: align the saved departure
        // with the external map's publicly selectable future time.
        val comparisonDepartureAt = args.getOrNull(4)?.let(Instant::parse)
        comparisonDepartureAt?.let {
            require(it.isAfter(Instant.now()) && it.isBefore(Instant.now().plusSeconds(3600)))
            require(it == it.truncatedTo(ChronoUnit.MINUTES))
        }
        // Same public map query, explicitly chosen future appointment. No result,
        // train selection, safety margin, provider response or wall clock is pinned.
        val comparisonTargetAt = args.getOrNull(5)?.let(Instant::parse)
        comparisonTargetAt?.let {
            require(comparisonDepartureAt != null && it.isAfter(comparisonDepartureAt))
            require(it.isAfter(Instant.now()) && !it.isAfter(Instant.now().plusSeconds(3 * 3600)))
            require(it == it.truncatedTo(ChronoUnit.MINUTES))
        }
        datedTimetableTarget?.let {
            val seoul = ZoneId.of("Asia/Seoul")
            val target = it.atZone(seoul)
            val now = Instant.now()
            val daysAhead = when {
                adjacentRingTimetable || seolleungAccess -> 0L
                overnightTimetable -> 2L
                else -> 1L
            }
            val expectedDate = now.atZone(seoul).toLocalDate().plusDays(daysAhead)
            require(!automaticDelivery && journeyProviderId == "odsay" && comparisonDepartureAt == null &&
                comparisonTargetAt == null && target.toLocalDate() == expectedDate)
            require(it > now && (!overnightTimetable || target.hour == 0))
            require(it == it.truncatedTo(ChronoUnit.MINUTES))
        }
        val output = Path.of(args[0]).toRealPath()
        require(output.toString().startsWith("/private/tmp/nolate-eta-real-e2e."))
        val publicNowonSillim = args[1] == "--public-nowon-sillim"
        val publicMapPoints = args[1] == "--public-map-points"
        require(!publicDirectSeoulBus || (!automaticDelivery && !railOnly && mixedOrder == null &&
            !observeJourneyPositions && comparisonDepartureAt == null))
        val publicInput = publicNowonSillim || publicMapPoints || publicDirectSeoulBus
        val publicPointRequest = if (publicMapPoints) {
            require(!automaticDelivery && comparisonDepartureAt != null && comparisonTargetAt != null)
            jacksonObjectMapper().readTree(output.resolve("public-map-point-request.json").toFile()).also { request ->
                require(Instant.parse(request.path("departureAt").asText()) == comparisonDepartureAt)
                if (mixedOrder == null) require(request.path("firstBoardingStation").asText() in setOf("노원", "동작"))
                val observedAt = Instant.parse(request.path("observedAt").asText())
                val now = Instant.now()
                require(observedAt in now.minusSeconds(300)..now && now < comparisonDepartureAt)
            }
        } else null
        val publicOrigin = publicPointRequest?.get("firstBoardingStation")?.asText()
        fun publicPoint(name: String): Pair<Double, Double> {
            val point = requireNotNull(publicPointRequest).path("coordinates").path(name)
            require(point.path("lat").isNumber && point.path("lng").isNumber)
            val lat = point.path("lat").asDouble()
            val lng = point.path("lng").asDouble()
            require(lat in -90.0..90.0 && lng in -180.0..180.0)
            return lat to lng
        }
        val copied = if (publicInput) {
            require(journeyProviderId == "odsay" && (port == 5523 || parallelGuidance) && !shortFirstRide && datedTimetableTarget == null)
            if (!automaticDelivery && !publicDirectSeoulBus) {
                val departure = requireNotNull(comparisonDepartureAt).atZone(ZoneId.of("Asia/Seoul"))
                // The legacy fixture has no map snapshot. Public map point fixtures prove
                // the exact visible minute, including the minute retained by the hour arrows.
                require((publicMapPoints || departure.minute % 10 == 0) && comparisonTargetAt != null)
            }
            null
        } else {
            val input = Path.of(args[1]).toRealPath()
            require(input.toString().startsWith("/private/tmp/nolate-real-naver-requery-04-"))
            jacksonObjectMapper().readTree(input.toFile())
        }
        val route = copied?.path("routes")?.single()
        val personal = copied?.path("personalPlans")?.single()
        val copiedSelectedJson = if (copied != null) {
            val original = copied.path("schedules").single()
            val originalRoute = requireNotNull(route)
            val originalPersonalPlan = requireNotNull(personal)
            require(original.path("id").asText() == "367" && original.path("member_id").asText() == "296" &&
                original.path("title").asText() == "ETA E2E NAVER 1007 04")
            require(originalPersonalPlan.path("member_id").asText() == "296" && originalRoute.path("travel_mode").asText() == "TRANSIT")
            require(originalRoute.path("schedule_id").asText() == "367" && originalPersonalPlan.path("schedule_id").asText() == "367")
            originalPersonalPlan.path("route_json").asText().also {
                require(jacksonObjectMapper().readTree(it).path("provider").asText() == "tmap")
            }
        } else null
        // Seoul Metro's published line-4 station coordinates, scoped to the private timetable test.
        val (originLat, originLng) = when {
            publicMapPoints -> publicPoint("origin")
            publicNowonSillim -> 37.65636195 to 127.06342739
            seolleungAccess -> 37.497958 to 127.027539
            adjacentRingTimetable || publicDirectSeoulBus -> 37.497952 to 127.027619
            overnightTimetable -> 37.476563 to 126.981746
            directEgress -> 37.656274 to 127.063183
            else -> requireNotNull(personal).path("origin_lat").asDouble() to personal.path("origin_lng").asDouble()
        }
        val (destinationLat, destinationLng) = when {
            publicMapPoints -> publicPoint("destination")
            publicNowonSillim -> 37.48426844 to 126.92977778
            seolleungAccess -> 37.504257 to 127.048174
            adjacentRingTimetable || publicDirectSeoulBus -> 37.500622 to 127.036456
            overnightTimetable -> 37.315381459929 to 126.82309002079
            directEgress -> 37.476563 to 126.981746
            else -> requireNotNull(route).path("destination_lat").asDouble() to route.path("destination_lng").asDouble()
        }
        val requestedCoordinates = mapOf(
            "origin" to mapOf("lat" to originLat, "lng" to originLng),
            "destination" to mapOf("lat" to destinationLat, "lng" to destinationLng),
        )
        require(!publicMapPoints || originLat != destinationLat || originLng != destinationLng)
        val mapRouteRequest = output.resolve("public-mixed-route-request.json")
        val publicMixedRoute = if (Files.exists(mapRouteRequest)) {
            require(mixedOrder != null && comparisonDepartureAt != null && comparisonTargetAt != null)
            val inputMapper = jacksonObjectMapper()
            val request = inputMapper.readTree(mapRouteRequest.toFile())
            require(Instant.parse(request.path("departureAt").asText()) == comparisonDepartureAt)
            require(request.path("coordinates") == inputMapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(requestedCoordinates))
            inputMapper.treeToValue(request.path("route"), RealOdsaySelectedRouteFixture.PublicMixedRoute::class.java)
        } else null
        val providerRouteSelectionOnly = publicPointRequest?.path("providerRouteSelectionOnly")?.let {
            it.isBoolean && it.booleanValue()
        } == true
        require(!providerRouteSelectionOnly || (mixedOrder != null && publicMixedRoute == null))
        require(!publicMapPoints || mixedOrder == null || publicMixedRoute != null || providerRouteSelectionOnly)
        val settings = Properties().apply { Files.newBufferedReader(Path.of("env.local.properties")).use(::load) }
        val app = SpringApplication(NoLateApplication::class.java, RealProviderIsolationConfiguration::class.java)
        app.setAdditionalProfiles("test")
        app.addInitializers({ context ->
            // These raw secret keys resolve normal application placeholders, never appear in argv/logs.
            val providerSettings = Properties().apply {
                settings.stringPropertyNames().filter { it.startsWith("TMAP_") || it.startsWith("SEOUL_") || it.startsWith("ODSAY_") }
                    .forEach { setProperty(it, settings.getProperty(it)) }
                if (datedTimetableTarget != null || guidance) {
                    val key = settings.getProperty("DATA_GO_KR_SUBWAY_PATH_API_KEY", "")
                    require(key.isNotBlank()) { "Dated timetable key required for this fixture." }
                    setProperty("DATA_GO_KR_SUBWAY_PATH_API_KEY", key)
                }
                if (guidance) {
                    // The installed simulator uses the product endpoints against this fresh memory-only account.
                    for (flag in listOf("guidance.enabled", "automatic.enabled", "automatic.simulator-enabled",
                        "automatic.isolated-test-scope", "automatic.expiry-enabled", "automatic.extended-navigation-enabled",
                        "automatic.official-subway-admission-enabled", "walking.enabled", "walking.snapshots-enabled",
                        "walking.retained-navigation-enabled", "walking.extended-navigation-enabled", "activity.enabled",
                        "subway-observation.enabled", "subway-observation.official-live-enabled")) setProperty("journey.$flag", "true")
                }
                // Test resources intentionally replace main application.yml and contain blank keys.
                // Map only the real-adapter leaves; never import datasource/JWT/production flags.
                mapOf(
                    "schedule.traffic.tmap.app-key" to settings.getProperty("TMAP_APP_KEY", ""),
                    "schedule.traffic.tmap.base-url" to "https://apis.openapi.sk.com",
                    "routing.tmap.app-key" to settings.getProperty("TMAP_APP_KEY", ""),
                    "routing.tmap.base-url" to settings.getProperty("TMAP_BASE_URL", "https://apis.openapi.sk.com"),
                    "eta.transit.odsay.api-key" to settings.getProperty("ODSAY_SERVER_API_KEY", ""),
                    // Test resources use a deliberately invalid placeholder host. Real isolation
                    // must explicitly use the official endpoint, never enable a custom host bypass.
                    "eta.transit.odsay.base-url" to "https://api.odsay.com/v1/api",
                    "eta.transit.seoul-timetable.api-key" to settings.getProperty("SEOUL_TIMETABLE_API_KEY", settings.getProperty("SEOUL_OPENAPI_KEY", "")),
                    "eta.transit.seoul-timetable.base-url" to settings.getProperty("SEOUL_TIMETABLE_BASE_URL", "http://openapi.seoul.go.kr:8088"),
                    "eta.transit.seoul-timetable.allow-insecure-http" to settings.getProperty("SEOUL_TIMETABLE_ALLOW_INSECURE_HTTP", "false"),
                    "transit.seoul.api-key" to if (railOnly) "" else settings.getProperty("SEOUL_OPENAPI_KEY", ""),
                    "transit.seoul.subway-api-key" to settings.getProperty("SEOUL_SUBWAY_API_KEY", "").let {
                        if (railOnly) it.ifBlank { settings.getProperty("SEOUL_OPENAPI_KEY", "") } else it
                    },
                    "transit.seoul.bus-api-key" to if (railOnly) "" else settings.getProperty("SEOUL_BUS_API_KEY", ""),
                    "transit.seoul.subway-base-url" to settings.getProperty("SEOUL_SUBWAY_BASE_URL", "http://swopenAPI.seoul.go.kr/api/subway"),
                    "transit.seoul.bus-base-url" to settings.getProperty("SEOUL_BUS_BASE_URL", "http://ws.bus.go.kr/api/rest"),
                    "transit.seoul.allow-insecure-http" to settings.getProperty("SEOUL_ALLOW_INSECURE_HTTP", "false"),
                ).forEach { (key, value) -> setProperty(key, value) }
            }
            context.environment.propertySources.addFirst(PropertiesPropertySource("private-real-provider-settings", providerSettings))
            context.addBeanFactoryPostProcessor { factory ->
                val registry = factory as BeanDefinitionRegistry
                registry.removeBeanDefinition("schedulePushJobBackfill")
            }
        })
        val guidanceProfile = if (guidance) arrayOf("--spring.profiles.active=journey-isolated-fixture") else emptyArray()
        app.run(
            *guidanceProfile,
            "--server.address=127.0.0.1", "--server.port=$port",
            "--spring.datasource.url=jdbc:h2:mem:nolate-eta-real-isolated;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.datasource.username=sa",
            "--spring.datasource.password=", "--spring.jpa.hibernate.ddl-auto=create-drop",
            "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
            "--spring.sql.init.mode=never", "--spring.task.scheduling.enabled=$automaticDelivery",
            // Test application.yml parks this worker for 24 hours. Automatic
            // E2E must use the normal production 60-second cadence, not invoke
            // the Worker manually or wait on that diagnostic-only override.
            "--schedule.push.fixed-delay-ms=60000",
            // The test profile stops a job after its first failed delivery. Keep the product retry
            // window when a control push and reminder contend for the installation's dispatch lease.
            *if (simulatorPush) arrayOf("--schedule.push.max-retry-count=3") else emptyArray(),
            "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1",
            "--schedule.sharing.enabled=true", "--schedule.push.enabled=true",
            "--routing.tmap.enabled=${driving || journeyProviderId == "tmap"}", "--eta.transit.tmap.enabled=${journeyProviderId == "tmap"}",
            "--routing.tmap.transit-enabled=${journeyProviderId == "tmap"}",
            "--eta.transit.odsay.enabled=${journeyProviderId == "odsay"}",
            "--eta.transit.seoul-timetable.enabled=${!omitStationTimetable}",
            // Actual acceptance needs the normal bounded search, not the old one-shot diagnostic.
            // This remains test-only and does not change production search/cadence settings.
            "--eta.transit.safe-departure.max-searches=3",
            "--schedule.traffic.tmap.enabled=$driving", "--firebase.enabled=false",
            "--nolate.fixture.simulator-push=$simulatorPush",
            "--nolate.fixture.simulator-fingerprint-file=" + output.resolve("installed-ios-registration.sha256"),
            "--notification.push-outbox.fixed-delay-ms=30000",
            "--notification.push-outbox.enabled=$simulatorPush", "--notification.live-activity.dispatch-enabled=false",
            "--calendar.kasi.enabled=false", "--logging.level.root=WARN", "--logging.level.com.noLate=OFF",
            "--spring.main.banner-mode=off", "--jwt.issuer=nolate-real-isolated-simulator",
            "--jwt.secret-key=" + freshPrivateFixtureJwtSecret(),
            // The overnight app must retain the same signed-in account through both morning journeys.
            "--jwt.access-token-validity-in-seconds=${if (overnightPair) 86400 else 3600}",
            "--jwt.refresh-token-validity-in-seconds=${if (overnightPair) 604800 else 7200}",
        ).use { context ->
            context.getBean(DataSource::class.java).connection.use {
                check(it.metaData.url.startsWith("jdbc:h2:mem:nolate-eta-real-isolated"))
            }
            // Assert real adapters; no synthetic routing, timetable, arrival or clock bean is imported.
            val journeyProvider = context.getBeansOfType(TransitJourneyProvider::class.java).values.single()
            check(journeyProvider.providerId == journeyProviderId)
            check(journeyProvider.javaClass.name.contains(if (journeyProviderId == "tmap") "TmapTransitJourneyProvider" else "OdsayTransitJourneyClient"))
            val timetableProviders = context.getBeansOfType(TransitTimetableProvider::class.java).values
            if (omitStationTimetable) check(timetableProviders.isEmpty())
            else check(timetableProviders.single().javaClass.name.contains("SeoulTransitTimetableProvider"))
            val mapper = context.getBean(ObjectMapper::class.java)
            // Verify calendar evidence BEFORE consuming a route call. Missing/stale production
            // cache may be refreshed only in this already-verified memory-only database.
            if (!publicInput) {
                copyPublicCalendar(settings, context.getBean(CalendarDayCacheRepository::class.java),
                    context.getBean(PublicHolidayRepository::class.java))
            }
            val date = LocalDate.now(ZoneId.of("Asia/Seoul"))
            val calendarBootstrap = RealCalendarEvidenceBootstrap(
                context.getBean(SeoulTimetableServiceDayResolver::class.java),
                com.noLate.calendar.infrastructure.KasiCalendarClient(true,
                    settings.getProperty("KASI_API_KEY", ""), "https://apis.data.go.kr/B090041/openapi/service"),
                context.getBean(com.noLate.calendar.application.CalendarCacheWriter::class.java),
            )
            val receiptFile = output.resolve("prior-kasi-month-receipt.json")
            val calendarEvidence = if (overnightPair && Files.exists(receiptFile)) {
                calendarBootstrap.reuse(date, mapper.readTree(receiptFile.toFile()),
                    mapper.readTree(output.resolve("prior-calendar-days.json").toFile()))
            } else calendarBootstrap.prepare(date)
            mapper.writeValue(output.resolve("calendar-evidence.json").toFile(), calendarEvidence)
            // Do not relabel copied Tmap station/route IDs as ODsay. Select a NEW ODsay
            // journey at the same approved public coordinates, then freeze its real IDs.
            val seed = if (journeyProviderId == "odsay" && !automaticDelivery) {
                val now = Instant.now()
                val departure = comparisonDepartureAt ?: now.truncatedTo(ChronoUnit.MINUTES).plusSeconds(60)
                // 지도와 맞춘 출발 입력을 최초 ODsay SearchTime에도 사용한다.
                require(departure > now) { "Comparison departure expired before ODsay route selection" }
                val candidates = journeyProvider.search(TransitJourneySearchRequest(
                    originLat, originLng, destinationLat, destinationLng, departure, 180))
                try {
                    val selected = if (publicDirectSeoulBus) RealOdsaySelectedRouteFixture.selectDirectSeoulBus(candidates)
                    else RealOdsaySelectedRouteFixture.select(candidates, direct = directEgress, overnight = overnightTimetable,
                        adjacentRing = adjacentRingTimetable, seolleungAccess = seolleungAccess,
                        shortFirstRide = shortFirstRide || publicOrigin == "동작",
                        mixedBusFirst = mixedOrder?.let { it == "bus-rail" }, publicMixedRoute = publicMixedRoute)
                    if (publicMapPoints && mixedOrder == null) require(selected.rideLegs.map { it.line?.seoulSubwayLine } ==
                        listOf(SeoulSubwayLine.LINE_4, SeoulSubwayLine.LINE_2))
                    selected
                } catch (failure: RealOdsaySelectedRouteFixture.PublicMixedRouteSelectionFailure) {
                    mapper.writeValue(output.resolve("public-mixed-route-seed-result.json").toFile(),
                        mapOf("result" to "NO_UNAMBIGUOUS_ODSAY_ROUTE", "candidateCounts" to failure.candidateCounts))
                    throw failure
                }
            } else null
            val selectedJson = seed?.let { RealOdsaySelectedRouteFixture.encode(mapper, it) } ?: copiedSelectedJson
            val selectedMinutes = seed?.totalMinutes ?: personal?.path("travel_minutes")?.asInt()
            selectedJson?.let { mapper.writeValue(output.resolve("selected-route.json").toFile(), mapper.readTree(it)) }
            seed?.let { mapper.writeValue(output.resolve("odsay-seed-journey.json").toFile(), it) }
            context.getBean(RealProviderEvidenceState::class.java).output = output
            val jdbc = JdbcTemplate(context.getBean(DataSource::class.java))
            val password = "Isolated1!" + java.util.UUID.randomUUID().toString().take(8)
            jdbc.update("""INSERT INTO member (id,name,email,password,login_type,subscription_plan,
                curation_completed,session_generation,deleted) VALUES (296,?,?,?,?,?,true,0,false)""",
                "실제 공급자 격리 테스트", "eta-real-isolated@example.test",
                context.getBean(PasswordEncoder::class.java).encode(password), "COMMON", "PREMIUM")
            jdbc.update("INSERT INTO schedule_calendar_cache_revisions (member_id,revision) VALUES (296,0)")
            val credentialFile = output.resolve("credentials.json")
            Files.createFile(credentialFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            mapper.writeValue(credentialFile.toFile(), mapOf("memberId" to 296,
                "email" to "eta-real-isolated@example.test", "password" to password))
            val target = comparisonTargetAt ?: datedTimetableTarget
                ?: Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(targetLeadMinutes * 60)
            val evidenceState = context.getBean(RealProviderEvidenceState::class.java)
            if (automaticDelivery) {
                // No schedule/job/history seed: the installed app must POST the only schedule.
                // Isolated databases start empty, but an installed phone retains alarm generations.
                val firstId = System.getProperty("nolate.eta.overnight-first-schedule-id")?.let {
                    require(overnightPair)
                    it.toLong().also { id -> require(id in 363..1_000_000_000L) }
                } ?: 363L
                jdbc.execute("ALTER TABLE schedules ALTER COLUMN id RESTART WITH $firstId")
                context.getBean(com.noLate.routehistory.infrastructure.RecentRoutePlaceRepository::class.java)
                    .saveAllAndFlush(listOf(
                        com.noLate.routehistory.domain.RecentRoutePlace(memberId = 296, label = "노원역", placeName = "노원역",
                            lat = originLat, lng = originLng, provider = "odsay"),
                        com.noLate.routehistory.domain.RecentRoutePlace(memberId = 296, label = "신림역", placeName = "신림역",
                            lat = destinationLat, lng = destinationLng, provider = "odsay"),
                    ))
            } else jdbc.update("""INSERT INTO schedules (id,member_id,title,start_at,end_at,has_end_time,all_day,
                route_setup_required,schedule_type,deleted) VALUES (363,296,?,?,?,false,false,false,'NORMAL',false)""",
                "ETA E2E real isolated fixture", target, target.plusSeconds(1800))
            val schedules = context.getBean(ScheduleRepository::class.java)
            val jobs = context.getBean(SchedulePushJobRepository::class.java)
            val category = context.getBean(ScheduleCategoryRepository::class.java)
                .saveAndFlush(ScheduleCategory(memberId = 296, title = "실제 공급자 검증", color = "#2F80FF"))
            if (!automaticDelivery) {
            val minutes = requireNotNull(selectedMinutes)
            val savedDeparture = comparisonDepartureAt ?: target.minusSeconds(minutes.toLong() * 60)
            val schedule = requireNotNull(schedules.findScheduleDetail(363, 296))
            schedule.updateCategorySnapshot(requireNotNull(category.id).toString(), category.title, category.color)
            val locationName = when {
                publicMapPoints -> "공개 출발 지점 → 공개 도착 지점"
                publicDirectSeoulBus -> "강남역 → 역삼역"
                publicNowonSillim -> "노원역 → 신림역"
                seolleungAccess -> "강남역 → 선릉역"
                adjacentRingTimetable -> "강남역 → 역삼역"
                overnightTimetable -> "사당역 → 제이엠컨벤션"
                directEgress -> "노원역 → 사당역"
                else -> requireNotNull(route).path("location_name").asText()
            }
            val destinationName = when {
                publicMapPoints -> "공개 도착 지점"
                publicDirectSeoulBus -> "역삼역"
                publicNowonSillim -> "신림역"
                seolleungAccess -> "선릉역"
                adjacentRingTimetable -> "역삼역"
                overnightTimetable -> "제이엠컨벤션"
                directEgress -> "사당역"
                else -> requireNotNull(route).path("destination_name").asText()
            }
            val originName = when {
                publicMapPoints -> "공개 출발 지점"
                publicDirectSeoulBus -> "강남역"
                publicNowonSillim -> "노원역"
                adjacentRingTimetable || seolleungAccess -> "강남역"
                overnightTimetable -> "사당역"
                else -> requireNotNull(personal).path("origin_name").asText()
            }
            schedule.updateRoute(minutes, savedDeparture, null,
                ScheduleTravelMode.TRANSIT, locationName, originName, null,
                originLat, originLng, destinationName, null,
                destinationLat, destinationLng, requireNotNull(selectedJson), true, 15, 10, ScheduleAlertMode.STANDARD)
            schedules.saveAndFlush(schedule)
            jobs.saveAndFlush(SchedulePushJob.create(296, 363, target, savedDeparture,
                savedDeparture.minusSeconds(90 * 60), 10))
            }
            mapper.writeValue(output.resolve("prepared.json").toFile(), mapOf("targetArrivalAt" to target,
                "memberId" to 296, "scheduleId" to 363, "copiedFromScheduleId" to if (publicInput) null else 367,
                "publicStationFixture" to publicNowonSillim,
                "publicDirectSeoulBus" to publicDirectSeoulBus,
                "publicMapPointSeedMatched" to (publicMapPoints && seed != null),
                // Stage 5 isolates provider quality. Stage 6 separately exercises real OS alarms.
                "alertMode" to if (automaticDelivery) "ALARM" else "STANDARD", "nativeAlarmDeliveryTest" to automaticDelivery,
                "automaticScheduling" to automaticDelivery,
                "scheduleCountBeforeUi" to schedules.count(), "jobCountBeforeUi" to jobs.count(),
                "journeyProvider" to journeyProviderId, "seedTravelMinutes" to selectedMinutes, "mixedRouteOrder" to mixedOrder,
                "publicMixedRouteSeedMatched" to (publicMixedRoute != null && seed != null),
                "comparisonRequestedDepartureAt" to comparisonDepartureAt,
                "comparisonTargetArrivalAt" to comparisonTargetAt,
                "requestedCoordinates" to requestedCoordinates,
                "railOnlyPublicFeeds" to railOnly,
                "stationTimetableEnabled" to !omitStationTimetable,
                "targetLeadMinutes" to targetLeadMinutes,
                "clockMode" to "SYSTEM_WALL_CLOCK", "providersMocked" to false, "database" to "H2_MEMORY_ONLY"))
            println("REAL_ISOLATED_READY")
            System.out.flush()
            if (overnightPair) {
                // Keep the ordinary registered scheduler alive across the date change.
                // Only observe the two app-created schedules. Do not claim jobs or change their clocks.
                for (command in System.`in`.bufferedReader().lineSequence()) {
                    if (command == "stop") break
                    require(command == "observe")
                    val jobsNow = jdbc.queryForList("""SELECT schedule_id, schedule_at, status, retry_count, next_check_at,
                        last_checked_at, last_eta_source, last_recommended_departure_at, last_predicted_arrival_at
                        FROM schedule_push_job WHERE member_id=296 ORDER BY schedule_id""")
                    val histories = jdbc.queryForList("""SELECT schedule_id, evaluated_at, eta_source, eta_stale,
                        failure_reason, travel_minutes, recommended_departure_at, predicted_arrival_at
                        FROM schedule_eta_evaluation_history WHERE member_id=296 ORDER BY evaluated_at""")
                    val alarms = jdbc.queryForList("""SELECT schedule_id, generation, operation, trigger_at
                        FROM departure_alarm_sync_state WHERE member_id=296 ORDER BY schedule_id""")
                    val departures = jdbc.queryForList("""SELECT schedule_id, departed_at,
                        eta_snapshot_evaluated_at, eta_snapshot_recommended_departure_at,
                        eta_snapshot_predicted_arrival_at, eta_snapshot_target_arrival_at,
                        eta_snapshot_prediction_basis, eta_snapshot_source, eta_snapshot_stale
                        FROM schedule_departure_statuses WHERE member_id=296 AND departed_at IS NOT NULL
                        ORDER BY schedule_id""")
                    val pending = output.resolve("overnight-observation.pending.json")
                    val pushEvidence = if (simulatorPush) mapOf(
                        "pushDeliveries" to jdbc.queryForList("""SELECT schedule_id, payload_type, status, attempt_count, error_code,
                            client_received_at, alarm_scheduled_at, provider_message_id IS NOT NULL AS provider_accepted
                            FROM push_deliveries WHERE member_id=296 ORDER BY id"""),
                        "alarmReceipts" to jdbc.queryForList("""SELECT schedule_id, generation, occurrence_id, source,
                            outcome, scheduled, trigger_at, failure_reason, server_recorded_at
                            FROM departure_alarm_schedule_receipts WHERE member_id=296 ORDER BY id"""),
                    ) else emptyMap()
                    mapper.writeValue(pending.toFile(),
                        mapOf("observedAt" to Instant.now(), "uiCreates" to evidenceState.successfulUiCreateCount,
                            "jobs" to jobsNow, "evaluations" to histories, "alarms" to alarms, "departures" to departures) + pushEvidence)
                    Files.move(pending, output.resolve("overnight-observation.json"),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
                return@use
            }
            var count = 0
            var positionReads = 0
            var positionCollectionFailed = false
            var diagnosticUsed = false
            val selectionTrace = RealFirstBoardingSelectionTrace(
                context.getBean(com.noLate.eta.application.TransitEtaCalculationService::class.java),
                context.getBean(com.noLate.eta.application.transit.FirstBoardingRealtimeOverlay::class.java),
                stationName = if (seed?.rideLegs?.firstOrNull()?.from?.name == "동작") "동작" else "노원",
            )
            val drivingRequests = mutableListOf<Map<String, Any?>>()
            if (driving) {
                val client = context.getBean(com.noLate.schedule.infrastructure.TmapTrafficClient::class.java)
                val field = "restClient"
                val real = org.springframework.test.util.ReflectionTestUtils.getField(client, field) as org.springframework.web.client.RestClient
                val observed = real.mutate().requestInterceptor { request, body, execution ->
                    val endpoint = request.uri
                    check(endpoint.scheme == "https" && endpoint.host == "apis.openapi.sk.com")
                    val attempt = mutableMapOf<String, Any?>("path" to endpoint.path, "requestedAt" to Instant.now())
                    try {
                        execution.execute(request, body).also { attempt["status"] = it.statusCode.value() }
                    } catch (error: Exception) {
                        attempt["errorType"] = error.javaClass.simpleName
                        throw error
                    } finally {
                        synchronized(drivingRequests) { drivingRequests.add(attempt) }
                    }
                }.build()
                org.springframework.test.util.ReflectionTestUtils.setField(client, field, observed)
            }
            val futurePlanTrace = RealFutureTimetablePlanTrace(context.getBean(SchedulePushJobWorker::class.java))
            val automaticAlarmTrace = if (automaticDelivery) RealAutomaticAlarmTrace(
                context.getBean(com.noLate.schedule.application.service.DepartureAlarmSyncExpiryScheduler::class.java), jdbc,
                context.environment.getProperty("schedule.push.departure-alarm-expiry-grace-minutes", Long::class.java, 10L),
            ) else null
            val plannedRefreshTrace = if (!automaticDelivery && journeyProviderId == "odsay")
                RealPlannedRouteRefreshTrace(context.getBean(SchedulePushJobWorker::class.java)) else null
            val plannedRideTrace = RealPlannedRideObservationTrace(
                context.getBean(com.noLate.eta.application.transit.TransitTransferRealtimeGuard::class.java), plannedRefreshTrace)
            var requestTrace: SeoulArrivalRequestTrace? = null
            val timetableTrace = RealTimetableSelectionTrace(
                context.getBean(com.noLate.eta.application.transit.TransitJourneyTimetableEnricher::class.java), plannedRefreshTrace)
            val journeyTimingTrace = RealJourneyTimingTrace(
                context.getBean(com.noLate.eta.application.TransitEtaCalculationService::class.java))
            val matchTrace = RealJourneyMatchTrace(
                context.getBean(com.noLate.eta.application.TransitEtaCalculationService::class.java))
            var tracedDirectAccepted = false
            fun writeRequestTrace() {
                requestTrace?.let { mapper.writeValue(output.resolve("arrival-request-trace.json").toFile(), it.snapshot()) }
            }
            fun odsayRouteCallOutcomes() = context.getBean(MeterRegistry::class.java)
                .find("nolate.eta.transit.provider.duration").tag("provider", "odsay_route").timers()
                .filter { it.count() > 0 }.associate { requireNotNull(it.id.getTag("outcome")) to it.count() }
            val transitWireMetrics = context.getBean(TransitProviderWireMetrics::class.java)
            var busPairingsBeforeWorker = transitWireMetrics.seoulBusPairingCounts()
            fun busPairingsDuringWorker() = transitWireMetrics.seoulBusPairingCounts().mapValues { (outcome, after) ->
                after - busPairingsBeforeWorker.getOrDefault(outcome, 0)
            }.filterValues { it > 0 }

            fun captureEvaluation(processed: Int, executionThread: String? = null) {
                if (processed == 0) return
                val job = jobs.findAll().single()
                val history = context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java)
                    .findAllByScheduleIdAndMemberIdOrderByEvaluatedAtDescIdDesc(363, 296, PageRequest.of(0, 1)).content
                val snapshot = EffectiveTransitRouteSnapshot.parse(mapper, job.lastEffectiveTransitRouteJson)
                val saved = requireNotNull(schedules.findScheduleDetail(363, 296))
                val frozenInput = mapOf("memberId" to 296, "scheduleId" to 363, "targetArrivalAt" to saved.startAt,
                    "originLat" to saved.route?.originLat, "originLng" to saved.route?.originLng,
                    "destinationLat" to saved.route?.destinationLat, "destinationLng" to saved.route?.destinationLng,
                    "travelMode" to saved.route?.travelMode, "routeJson" to saved.route?.routeJson)
                val odsayOutcomes = odsayRouteCallOutcomes()
                val evidence = mapOf("classification" to "REAL_PROVIDER_ISOLATED_WORKER",
                    "journeyProvider" to journeyProviderId, "requestedCoordinates" to requestedCoordinates,
                    "railOnlyPublicFeeds" to railOnly,
                    "odsayRouteCallOutcomes" to odsayOutcomes,
                    "comparisonRequestedDepartureAt" to comparisonDepartureAt,
                    "firstBoardingSelectionTrace" to selectionTrace.snapshot(), "futureTimetablePlanTrace" to futurePlanTrace.snapshot(),
                    "plannedRideObservationTrace" to plannedRideTrace.snapshot(),
                    "timetableSelectionTrace" to timetableTrace.snapshot(), "journeyTimingTrace" to journeyTimingTrace.snapshot(),
                    "journeyMatchTrace" to matchTrace.snapshot(),
                    "database" to "H2_MEMORY_ONLY", "providersMocked" to false,
                    "pushAcknowledgementMocked" to true, "clockMode" to "SYSTEM_WALL_CLOCK",
                    "memberId" to 296, "scheduleId" to 363, "processed" to processed,
                    "targetArrivalAt" to saved.startAt, "evaluatedAt" to job.lastCheckedAt,
                    "source" to job.lastEtaSource, "stale" to job.lastEtaStale, "failureReason" to job.lastEtaFailureReason,
                    "recommendedDepartureAt" to job.lastRecommendedDepartureAt, "predictedArrivalAt" to job.lastPredictedArrivalAt,
                    "travelMinutes" to job.lastTravelMinutes, "nextCheckAt" to job.nextCheckAt,
                    "etaRefreshDueAt" to job.lastEtaRefreshDueAt,
                    "effectiveSnapshot" to snapshot, "latestHistoryId" to history.firstOrNull()?.id,
                    "providerFetchedAt" to history.firstOrNull()?.fetchedAt,
                    "historyCount" to context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java).count(),
                    "alertMode" to saved.route?.alertMode?.name,
                    "retryCount" to job.retryCount, "workerFailure" to job.failureReason,
                    "savedScheduleInput" to evidenceState.savedInput,
                    "savedScheduleAfterEvaluation" to frozenInput,
                    "automaticScheduling" to automaticDelivery, "executionThread" to executionThread,
                    "successfulUiCreateCount" to evidenceState.successfulUiCreateCount,
                    "alarmStates" to jdbc.queryForList("SELECT * FROM departure_alarm_sync_state WHERE member_id=296 AND schedule_id=363"),
                    "drivingRequests" to synchronized(drivingRequests) { drivingRequests.toList() },
                    "automaticAlarmBoundary" to automaticAlarmTrace?.tickBoundary(executionThread),
                    "alarmLifecycleTrace" to automaticAlarmTrace?.snapshot(),
                    "seoulBusPairingDuringWorker" to busPairingsDuringWorker(),
                    "walkingRefinement" to context.getBeansOfType(com.noLate.eta.infrastructure.odsay.OdsayWalkingTimeClient::class.java)
                        .values.singleOrNull()?.diagnostics(),
                    "providerFailures" to context.getBean(TransitProviderWireMetrics::class.java).failureDiagnostics(),
                    "providerWire" to context.getBean(MeterRegistry::class.java).find("nolate.eta.transit.provider.wire.duration").timers()
                        .filter { it.count() > 0 }.map { timer -> mapOf("provider" to timer.id.getTag("provider"),
                            "operation" to timer.id.getTag("operation"), "outcome" to timer.id.getTag("outcome"), "count" to timer.count()) })
                mapper.writeValue(output.resolve("evaluation-${++count}.json").toFile(), evidence)
                val walking = evidence["walkingRefinement"] as? Map<*, *>
                val failures = walking?.get("failureCounts") as? Map<*, *>
                val providerFailed = context.getBean(TransitProviderWireMetrics::class.java).failureDiagnostics().isNotEmpty()
                if (count >= 3 || providerFailed || odsayOutcomes.keys.any { it in setOf("http_error", "timeout", "invalid") } ||
                    failures?.keys?.any { it in setOf("HTTP_AUTH", "HTTP_QUOTA", "PROVIDER_APPLICATION_ERROR") } == true)
                    evidenceState.armed = false
                println("REAL_AUTOMATIC_EVALUATED $count")
                System.out.flush()
            }
            if (automaticDelivery) evidenceState.capture = { processed, thread -> captureEvaluation(processed, thread) }
            if (automaticDelivery) evidenceState.beforeAutomaticTick = { thread ->
                requireNotNull(automaticAlarmTrace).beforeTick(thread)
                busPairingsBeforeWorker = transitWireMetrics.seoulBusPairingCounts()
            }
            if (automaticDelivery) {
                fun scheduledMethod(runnable: Runnable): org.springframework.scheduling.support.ScheduledMethodRunnable? {
                    if (runnable is org.springframework.scheduling.support.ScheduledMethodRunnable) return runnable
                    // Spring 6.2 Task.getRunnable wraps the original method in
                    // Task.OutcomeTrackingRunnable. Unwrap only that known local
                    // framework wrapper; never execute a task during this audit.
                    if (runnable.javaClass.name != "org.springframework.scheduling.config.Task\$OutcomeTrackingRunnable") return null
                    val field = runnable.javaClass.getDeclaredField("runnable").apply { isAccessible = true }
                    return field.get(runnable) as? org.springframework.scheduling.support.ScheduledMethodRunnable
                }
                val registered = context.getBean(org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor::class.java)
                    .scheduledTasks.mapNotNull { scheduledMethod(it.task.runnable) }
                    .filter { it.method.name == "runDueJobs" }
                mapper.writeValue(output.resolve("scheduler-registration.json").toFile(), mapOf(
                    "registeredWorkerCount" to registered.size,
                    "observedBeanIsScheduledTarget" to (registered.singleOrNull()?.target === context.getBean(SchedulePushJobWorker::class.java)),
                ))
                check(registered.size == 1 && registered.single().target === context.getBean(SchedulePushJobWorker::class.java))
                evidenceState.afterAutomaticTick = { thread ->
                    val job = jobs.findAll().single()
                    val persistedCount = context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java).count()
                    mapper.writeValue(output.resolve("automatic-attempt-${evidenceState.automaticTicks.get()}.json").toFile(),
                        mapOf("executionThread" to thread, "observedAt" to Instant.now(), "historyCount" to persistedCount,
                            "jobStatus" to job.status, "nextCheckAt" to job.nextCheckAt, "lastCheckedAt" to job.lastCheckedAt,
                            "retryCount" to job.retryCount, "workerFailure" to job.failureReason))
                    if (persistedCount > count) {
                        check(persistedCount == count.toLong() + 1)
                        captureEvaluation(1, thread)
                    }
                }
            }
            try { for (command in System.`in`.bufferedReader().lineSequence()) {
                if (command == "stop") break
                check(!positionCollectionFailed) { "Position collection stopped; no further provider calls" }
                if (command == "position LINE_4" || command == "position LINE_2") {
                    check(observeJourneyPositions && count in 1..3 && positionReads < 16)
                    val line = SeoulSubwayLine.valueOf(command.substringAfter(' '))
                    val metrics = context.getBean(TransitProviderWireMetrics::class.java)
                    check(metrics.failureDiagnostics().isEmpty()) { "Stop after an earlier provider error" }
                    val timers = context.getBean(MeterRegistry::class.java)
                        .find("nolate.eta.transit.provider.wire.duration").tags("provider", "seoul_subway", "operation", "position").timers()
                    val before = timers.sumOf { it.count() }
                    val file = output.resolve("train-position-${++positionReads}.json")
                    check(Files.notExists(file))
                    val result = runCatching { context.getBean(TransitTrainPositionProvider::class.java).positions(line) }
                    val response = result.getOrNull()
                    val failure = result.exceptionOrNull()
                    val after = timers.sumOf { it.count() }
                    val failureCode = when {
                        failure is TransitProviderApplicationException -> failure.code
                        failure != null -> failure.javaClass.simpleName
                        response?.positions?.none { it.isFresh(120) } != false -> "NO_FRESH_POSITION_SOURCE"
                        after != before + 1 -> "NO_INDEPENDENT_WIRE_READ"
                        else -> null
                    }
                    val record = mapOf("line" to line, "receivedAt" to response?.receivedAt,
                        "positions" to response?.positions, "rejectedRows" to response?.rejectedRows,
                        "physicalHttpCalls" to after, "physicalHttpCallsThisRead" to after - before, "failureCode" to failureCode)
                    Files.writeString(file, mapper.writeValueAsString(record), java.nio.file.StandardOpenOption.CREATE_NEW)
                    positionCollectionFailed = failureCode != null
                    continue
                }
                if (automaticDelivery) {
                    when (command) {
                        "arm" -> {
                            check(evidenceState.successfulUiCreateCount == 1 && schedules.count() == 1L && jobs.count() == 1L)
                            check(requireNotNull(schedules.findScheduleDetail(363, 296)).route?.alertMode == ScheduleAlertMode.ALARM)
                            val saved = requireNotNull(schedules.findScheduleDetail(363, 296))
                            evidenceState.savedInput = mapOf("memberId" to 296, "scheduleId" to 363, "targetArrivalAt" to saved.startAt,
                                "originLat" to saved.route?.originLat, "originLng" to saved.route?.originLng,
                                "destinationLat" to saved.route?.destinationLat, "destinationLng" to saved.route?.destinationLng,
                                "travelMode" to saved.route?.travelMode, "routeJson" to saved.route?.routeJson)
                            mapper.writeValue(output.resolve("selected-route.json").toFile(), mapper.readTree(saved.route?.routeJson))
                            mapper.writeValue(output.resolve("armed.json").toFile(), mapOf("observedAt" to Instant.now(),
                                "scheduleCount" to schedules.count(), "jobCount" to jobs.count(),
                                "jobStatus" to jobs.findAll().single().status,
                                "nextCheckAt" to jobs.findAll().single().nextCheckAt,
                                "unarmedSchedulerTicks" to evidenceState.unarmedTicks.get(),
                                "historyCount" to context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java).count(),
                                "alarmStates" to jdbc.queryForList("SELECT * FROM departure_alarm_sync_state WHERE member_id=296 AND schedule_id=363")))
                            evidenceState.armed = true
                        }
                        "pause" -> evidenceState.armed = false
                        "cancel" -> {
                            evidenceState.armed = false
                            context.getBean(com.noLate.schedule.application.service.DepartureAlarmSyncService::class.java)
                                .cancel(296, 363)
                            mapper.writeValue(output.resolve("cleanup.json").toFile(), mapOf("processed" to 1,
                                "retryCount" to 0, "workerFailure" to null,
                                "targetArrivalAt" to requireNotNull(schedules.findScheduleDetail(363, 296)).startAt,
                                "recommendedDepartureAt" to null, "stale" to true,
                                "savedScheduleInput" to mapOf("memberId" to 296, "scheduleId" to 363),
                                "savedScheduleAfterEvaluation" to mapOf("memberId" to 296, "scheduleId" to 363),
                                "providersMocked" to false, "automaticScheduling" to true,
                                "executionThread" to "nolate-scheduler-cleanup-not-evaluation", "successfulUiCreateCount" to 1,
                                "database" to "H2_MEMORY_ONLY",
                                "alarmStates" to jdbc.queryForList("SELECT * FROM departure_alarm_sync_state WHERE member_id=296 AND schedule_id=363")))
                        }
                    }
                    continue // Never call either manual Worker entry point in automatic mode.
                }
                if (command == "audit-timetable-reservation") {
                    check(datedTimetablePort && count == 0 && !diagnosticUsed)
                    val job = requireNotNull(jobs.findByScheduleIdAndMemberId(363, 296))
                    mapper.writeValue(output.resolve("timetable-reservation.json").toFile(), mapOf(
                        "scheduleId" to job.scheduleId, "memberId" to job.memberId,
                        "appointmentAt" to job.scheduleAt, "departureAt" to job.departureAt,
                        "status" to job.status, "checkCount" to job.checkCount,
                    ))
                    continue
                }
                if (command == "audit-timetable-without-stored-departure") {
                    check(datedTimetablePort && directEgress && count == 0 && !diagnosticUsed)
                    val outputPath = output.resolve("timetable-without-stored-departure.json")
                    check(Files.notExists(outputPath))
                    val saved = requireNotNull(schedules.findScheduleDetail(363, 296))
                    val before = saved.toDto(mapper)
                    check(before.departAt != null && before.route?.path("routeInfo")?.path("providerTimeBasis")?.asText() == "timetable")
                    // Simulate an old row with the original dated ODsay itinerary but no depart_at.
                    check(jdbc.update("UPDATE schedule_routes SET depart_at = NULL WHERE schedule_id = 363") == 1)
                    jdbc.update("UPDATE schedule_travel_plans SET depart_at = NULL WHERE schedule_id = 363 AND member_id = 296")
                    val fixture = requireNotNull(schedules.findScheduleDetail(363, 296)).toDto(mapper)
                    check(fixture.departAt == null && fixture.route == before.route)
                    val registered = requireNotNull(context.getBean(
                        com.noLate.schedule.application.service.SchedulePushJobService::class.java,
                    ).registerFromScheduleDto(296, fixture))
                    mapper.writeValue(outputPath.toFile(), mapOf(
                        "storedDepartureAt" to fixture.departAt, "departureAt" to registered.departureAt,
                        "appointmentAt" to registered.scheduleAt, "status" to registered.status, "checkCount" to registered.checkCount,
                    ))
                    continue
                }
                if (command == "trace-start" && count == 0 && !diagnosticUsed && requestTrace == null) {
                    requestTrace = SeoulArrivalRequestTrace(context.getBean(SeoulTransitArrivalClient::class.java))
                    writeRequestTrace()
                    continue
                }
                if (command == "configuration-audit" && count == 0 && !diagnosticUsed) {
                    check(requestTrace == null) { "Mock audit cannot share a live trace process" }
                    // Inspect the real Spring bean with in-memory transport. Exit immediately:
                    // mocked responses must never contaminate a later real-provider evaluation.
                    val audit = SeoulArrivalConfigurationAudit.inspect(
                        context.getBean(SeoulTransitArrivalClient::class.java), settings)
                    mapper.writeValue(output.resolve("configuration-audit.json").toFile(), audit)
                    break
                }
                if (command == "diagnose" && !diagnosticUsed) {
                    // One bounded public-station request using the SAME Spring adapter/configuration.
                    // This is diagnostic evidence, never an accepted Worker result or app E2E pass.
                    diagnosticUsed = true
                    var failureKind: String? = null
                    var boundedApplicationError: String? = null
                    val arrivals = try {
                        context.getBean(SeoulTransitArrivalClient::class.java)
                            .getSubwayArrivals("노원", "4호선", null, "DOWN", 10)
                    } catch (error: Exception) {
                        failureKind = error.javaClass.simpleName
                        if (error is TransitProviderApplicationException) boundedApplicationError = error.message
                        emptyList()
                    }
                    tracedDirectAccepted = failureKind == null && arrivals.isNotEmpty()
                    mapper.writeValue(output.resolve("arrival-diagnostic.json").toFile(), mapOf(
                        "classification" to "SAME_REAL_ADAPTER_PUBLIC_STATION_DIAGNOSTIC_NOT_E2E",
                        "observedAt" to Instant.now(), "failureKind" to failureKind,
                        "boundedApplicationError" to boundedApplicationError,
                        "providerFailures" to context.getBean(TransitProviderWireMetrics::class.java).failureDiagnostics(),
                        "providerWire" to context.getBean(MeterRegistry::class.java)
                            .find("nolate.eta.transit.provider.wire.duration").timers()
                            .filter { it.count() > 0 }.map { timer -> mapOf(
                                "provider" to timer.id.getTag("provider"), "operation" to timer.id.getTag("operation"),
                                "outcome" to timer.id.getTag("outcome"), "count" to timer.count(),
                            ) },
                        "vehicles" to arrivals.map { a -> mapOf(
                            "trainNumber" to a.trainNumber, "terminal" to a.destinationName,
                            "direction" to a.direction, "express" to a.express,
                            "sourceUpdatedAt" to a.sourceUpdatedAt, "expectedAt" to a.expectedAt,
                            "freshnessEvidence" to a.freshnessEvidence.name,
                        ) }))
                    writeRequestTrace()
                    // A rejected or empty standalone response is not a reason to consume more quota.
                    if (requestTrace != null && !tracedDirectAccepted) break
                    continue
                }
                if (command != "evaluate") continue
                if (requestTrace != null) {
                    check(diagnosticUsed && tracedDirectAccepted && count == 0) { "Successful direct lookup is required" }
                    requestTrace.begin(SeoulArrivalRequestTrace.Phase.WORKER)
                }
                // 프로세스 누계의 두 경계를 기록해 화면 대기 시간대의 호출과 평가 시간대를 구분한다.
                val arrivalTimers = context.getBean(MeterRegistry::class.java)
                    .find("nolate.eta.transit.provider.wire.duration").tags("provider", "seoul_subway", "operation", "arrival")
                    .timers()
                val arrivalCallsBefore = arrivalTimers.sumOf { it.count() }
                val beforeMixed = mixedOrder?.let {
                    val prior = EffectiveTransitRouteSnapshot.parse(mapper, jobs.findAll().single().lastEffectiveTransitRouteJson)
                    mapOf("route" to (prior?.lastUpdatedPlannedRoute ?: prior?.inProgressPlannedRoute ?: prior?.acceptedRoute()),
                        "busJourney" to (prior?.plannedSeoulBusJourney ?: prior?.lastAcceptedSeoulBusJourney),
                        "deferredTransfer" to prior?.deferredSeoulBusTransfer)
                }
                busPairingsBeforeWorker = transitWireMetrics.seoulBusPairingCounts()
                val processed = context.getBean(SchedulePushJobWorker::class.java)
                    .runDueJobForSchedule(296, 363, Instant.now())
                val arrivalCallsAfter = arrivalTimers.sumOf { it.count() }
                val job = jobs.findAll().single()
                val history = context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java)
                    .findAllByScheduleIdAndMemberIdOrderByEvaluatedAtDescIdDesc(363, 296, PageRequest.of(0, 1)).content
                val snapshot = EffectiveTransitRouteSnapshot.parse(mapper, job.lastEffectiveTransitRouteJson)
                val evidence = mapOf("classification" to "REAL_PROVIDER_ISOLATED_WORKER",
                    "journeyProvider" to journeyProviderId,
                    "railOnlyPublicFeeds" to railOnly,
                    "mixedRouteOrder" to mixedOrder,
                    "publicDirectSeoulBus" to publicDirectSeoulBus,
                    "mixedPlanBeforeEvaluation" to beforeMixed,
                    "seoulBusPairingDuringWorker" to busPairingsDuringWorker(),
                    "mixedPredictionAtEvaluation" to mixedOrder?.let {
                        job.lastCheckedAt?.let { checkedAt -> snapshot?.plannedJourneyArrivalPrediction(checkedAt, 120) }
                    },
                    "subwayArrivalCallsBeforeWorker" to arrivalCallsBefore,
                    "subwayArrivalCallsAfterWorker" to arrivalCallsAfter,
                    "plannedRefreshReplay" to plannedRefreshTrace?.let { trace -> mapOf(
                        "frames" to trace.snapshot(), "timetableProviderCount" to timetableTrace.providerCount,
                        "boardingBufferSeconds" to context.environment.getProperty("eta.transit.boarding-buffer-seconds", Long::class.java, 60L),
                        "transferBufferSeconds" to context.environment.getProperty("eta.transit.transfer-buffer-seconds", Long::class.java, 0L),
                        "transferConfidenceMarginSeconds" to context.environment.getProperty("eta.transit.transfer-confidence-margin-seconds", Long::class.java, 60L),
                        "maxTravelMinutes" to context.environment.getProperty("schedule.traffic.max-travel-minutes", Int::class.java, 1440),
                    ) },
                    "requestedCoordinates" to requestedCoordinates,
                    "comparisonRequestedDepartureAt" to comparisonDepartureAt,
                    "firstBoardingSelectionTrace" to selectionTrace.snapshot(), "futureTimetablePlanTrace" to futurePlanTrace.snapshot(),
                    "plannedRideObservationTrace" to plannedRideTrace.snapshot(),
                    "timetableSelectionTrace" to timetableTrace.snapshot(),
                    "journeyTimingTrace" to journeyTimingTrace.snapshot(),
                    "journeyMatchTrace" to matchTrace.snapshot(),
                    "database" to "H2_MEMORY_ONLY", "providersMocked" to false,
                    "pushAcknowledgementMocked" to true, "clockMode" to "SYSTEM_WALL_CLOCK",
                    "memberId" to 296, "scheduleId" to 363, "processed" to processed,
                    "targetArrivalAt" to target, "evaluatedAt" to job.lastCheckedAt,
                    "source" to job.lastEtaSource, "stale" to job.lastEtaStale,
                    "failureReason" to job.lastEtaFailureReason,
                    "recommendedDepartureAt" to job.lastRecommendedDepartureAt,
                    "predictedArrivalAt" to job.lastPredictedArrivalAt,
                    "travelMinutes" to job.lastTravelMinutes, "nextCheckAt" to job.nextCheckAt,
                    "effectiveSnapshot" to snapshot, "latestHistoryId" to history.firstOrNull()?.id,
                    "historyCount" to context.getBean(ScheduleEtaEvaluationHistoryRepository::class.java).count(),
                    "alertMode" to "STANDARD",
                    "providerFetchedAt" to job.lastEtaProviderFetchedAt,
                    "etaRefreshDueAt" to job.lastEtaRefreshDueAt,
                    "etaSnapshotGraceMinutes" to context.environment.getProperty("schedule.traffic.departure-status-snapshot-grace-minutes", Long::class.java, 5L),
                    "alarmStates" to jdbc.queryForList("SELECT * FROM departure_alarm_sync_state WHERE member_id=296 AND schedule_id=363"),
                    "journeyAdapterCalls" to context.getBean(MeterRegistry::class.java)
                        .find("nolate.eta.transit.provider.duration").timers()
                        .filter { it.count() > 0 }.map { timer -> mapOf(
                            "provider" to timer.id.getTag("provider"), "outcome" to timer.id.getTag("outcome"),
                            "count" to timer.count(),
                        ) },
                    // Fixed-slot, process-local last failures, including original code and
                    // wall-clock time. Not a full trace; a later success does not erase them.
                    "providerFailures" to context.getBean(TransitProviderWireMetrics::class.java).failureDiagnostics(),
                    // Fixed metric tags explain wire failure vs local evidence rejection without
                    // credentials, full provider bodies, or another diagnostic HTTP request.
                    "walkingRefinement" to context.getBeansOfType(com.noLate.eta.infrastructure.odsay.OdsayWalkingTimeClient::class.java)
                        .values.singleOrNull()?.diagnostics(),
                    "providerWire" to context.getBean(MeterRegistry::class.java)
                        .find("nolate.eta.transit.provider.wire.duration").timers()
                        .filter { it.count() > 0 }.map { timer -> mapOf(
                            "provider" to timer.id.getTag("provider"),
                            "operation" to timer.id.getTag("operation"),
                            "outcome" to timer.id.getTag("outcome"), "count" to timer.count(),
                        ) })
                mapper.writeValue(output.resolve("evaluation-${++count}.json").toFile(), evidence)
                writeRequestTrace()
                println("REAL_ISOLATED_EVALUATED " + count)
                System.out.flush()
                if (requestTrace != null) break // At most one actual Worker comparison, no quota retry loop.
            } } finally {
                requestTrace?.close()
                matchTrace.close()
                journeyTimingTrace.close()
                timetableTrace.close()
                plannedRideTrace.close()
                plannedRefreshTrace?.close()
                automaticAlarmTrace?.close()
                futurePlanTrace.close()
                selectionTrace.close()
            }
        }
    }

    /** Copy only public calendar evidence with its original freshness; no production writes. */
    private fun copyPublicCalendar(settings: Properties, days: CalendarDayCacheRepository, holidays: PublicHolidayRepository) {
        val date = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val url = "jdbc:mysql://${settings.getProperty("MY_SQL_END_POINT")}:${settings.getProperty("MY_SQL_PORT", "3306")}/" +
            "${settings.getProperty("MY_SQL_DB_NAME")}?connectTimeout=3000&socketTimeout=5000"
        DriverManager.getConnection(url, settings.getProperty("MY_SQL_DB_USERNAME"), settings.getProperty("MY_SQL_DB_PASSWORD")).use { c ->
            c.isReadOnly = true
            c.autoCommit = false
            try {
                c.prepareStatement("SELECT holidays_synced_at,updated_at FROM calendar_day_cache WHERE solar_date=?").use { q ->
                    q.setObject(1, date)
                    q.executeQuery().use { rows ->
                        if (rows.next()) days.saveAndFlush(CalendarDayCache(date = date,
                            holidaysSyncedAt = rows.getTimestamp(1)?.toLocalDateTime(),
                            updatedAt = rows.getTimestamp(2).toLocalDateTime()))
                    }
                }
                c.prepareStatement("SELECT name,holiday_type,source,updated_at FROM public_holidays WHERE holiday_date=?").use { q ->
                    q.setObject(1, date)
                    q.executeQuery().use { rows -> while (rows.next()) {
                        holidays.saveAndFlush(PublicHoliday(holidayDate = date, name = rows.getString(1),
                            type = rows.getString(2), source = rows.getString(3),
                            updatedAt = rows.getTimestamp(4).toLocalDateTime()))
                    } }
                }
            } finally { c.rollback() }
        }
    }
}

class RealProviderEvidenceState {
    @Volatile var output: Path? = null
    @Volatile var armed = false
    @Volatile var successfulUiCreateCount = 0
    @Volatile var savedInput: Map<String, Any?>? = null
    val automaticTicks = java.util.concurrent.atomic.AtomicInteger()
    val unarmedTicks = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var beforeAutomaticTick: ((String) -> Unit)? = null
    @Volatile var afterAutomaticTick: ((String) -> Unit)? = null
    @Volatile var capture: ((Int, String) -> Unit)? = null
}

@TestConfiguration(proxyBeanMethods = false)
class RealProviderIsolationConfiguration {
    @Bean fun realProviderEvidenceState() = RealProviderEvidenceState()
    companion object {
        @Bean @JvmStatic fun automaticWorkerObserver(): BeanPostProcessor = object : BeanPostProcessor, org.springframework.core.PriorityOrdered {
            // Register the observed bean BEFORE ScheduledAnnotationBeanPostProcessor
            // captures its target. Otherwise the scheduled task keeps the original
            // object and bypasses both the observation and the evaluation bound.
            override fun getOrder() = org.springframework.core.Ordered.HIGHEST_PRECEDENCE
            override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
                if (System.getProperty("nolate.eta.real-automatic-delivery") != "true" || bean !is SchedulePushJobWorker) return bean
                if (java.lang.Boolean.getBoolean("nolate.eta.overnight-pair")) return bean
                val observed = spy(bean)
                doAnswer { invocation ->
                    val state = automaticState
                    if (state?.armed == true) {
                        val thread = Thread.currentThread().name
                        check(thread.startsWith("nolate-scheduler-"))
                        val tick = state.automaticTicks.incrementAndGet()
                        if (tick <= 3) {
                            try {
                                state.beforeAutomaticTick?.invoke(thread)
                                invocation.callRealMethod()
                                // Inline Mockito spies suppress interception of self-calls.
                                // Observe persisted history after the REAL scheduled entry,
                                // rather than assume its overloaded self-call is intercepted.
                                state.afterAutomaticTick?.invoke(thread)
                            } finally { if (tick >= 3) state.armed = false }
                        } else state.armed = false
                    } else state?.unarmedTicks?.incrementAndGet()
                    null
                }.whenever(observed).runDueJobs()
                return observed
            }
        }
        @Volatile private var automaticState: RealProviderEvidenceState? = null
    }
    @Bean @Primary
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = ["nolate.fixture.simulator-push"], havingValue = "false", matchIfMissing = true)
    fun isolatedPushAcknowledgement(): NotificationUseCase = mock {
        on { sendToMemberFenced(any(), any(), any(), any(), any(), any(), any()) } doReturn
            NotificationSendResult(requestedCount = 1, sentCount = 1)
        on { sendToMemberFencedWithNativeAlarmCoverage(any(), any(), any(), any(), any(), any(), any()) } doReturn
            NotificationSendResult(requestedCount = 1, sentCount = 1)
    }

    @Bean @Primary
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = ["nolate.fixture.simulator-push"], havingValue = "true")
    fun installedSimulatorPushClient(
        @org.springframework.beans.factory.annotation.Value("\${nolate.fixture.simulator-fingerprint-file}") registrationFile: Path,
    ): InstalledSimulatorPushClient = InstalledSimulatorPushClient(registrationFile)
    @Bean fun realProviderEvidenceFilter(
        state: RealProviderEvidenceState,
        mapper: ObjectMapper,
        walkingClients: org.springframework.beans.factory.ObjectProvider<com.noLate.eta.infrastructure.odsay.OdsayWalkingTimeClient>,
    ): FilterRegistrationBean<Filter> =
        FilterRegistrationBean<Filter>().apply { automaticState = state; setFilter(Filter { request, response, chain ->
            val http = request as HttpServletRequest
            val wrapped = ContentCachingResponseWrapper(response as HttpServletResponse)
            val readStartedAt = Instant.now()
            wrapped.setHeader("X-NoLate-Eta-Real-Isolation", "h2-real-providers")
            if (System.getProperty("nolate.eta.real-automatic-delivery") == "true") wrapped.setHeader("X-NoLate-Eta-Fixture", "h2-memory-only")
            try {
                chain.doFilter(request, wrapped)
                if (http.method == "POST" && http.requestURI == "/api/schedules" && wrapped.status in 200..299 &&
                    mapper.readTree(wrapped.contentAsByteArray).path("success").asBoolean()) {
                    state.successfulUiCreateCount++
                    state.output?.let { mapper.writeValue(it.resolve("ui-created.json").toFile(),
                        mapOf("successfulUiCreateCount" to state.successfulUiCreateCount,
                            "requestStartedAt" to readStartedAt, "observedAt" to Instant.now(),
                            "method" to "POST", "status" to wrapped.status, "response" to mapper.readTree(wrapped.contentAsByteArray))) }
                }
                if (http.method == "GET" && http.requestURI == "/api/schedules/363/departure-status" && wrapped.status == 200) {
                    val envelope = mapper.readTree(wrapped.contentAsByteArray)
                    if (envelope.path("success").asBoolean()) state.output?.let {
                        // 로컬 증거 파일에만 실제 API 조회 구간을 기록한다. HTTP 응답은 바꾸지 않는다.
                        val data = envelope.path("data").deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
                        data.putObject("_isolationReadWindow").apply {
                            put("startedAt", readStartedAt.toString())
                            put("finishedAt", Instant.now().toString())
                        }
                        mapper.writeValue(it.resolve("ui-status.json").toFile(), data)
                        if (System.getProperty("nolate.eta.real-automatic-delivery") == "true" &&
                            data.path("source").asText() == "LIVE_PROVIDER" && data.path("stale").isBoolean &&
                            !data.path("stale").asBoolean() && data.path("effectiveTransitRoute").isObject) {
                            // A later cleanup GET can legitimately see the same forecast after it expires.
                            synchronized(state) {
                                val firstLiveStatus = it.resolve("ui-accepted-status.json")
                                if (Files.notExists(firstLiveStatus)) mapper.writeValue(firstLiveStatus.toFile(), data)
                            }
                        }
                    }
                }
                if (http.method == "POST" && http.requestURI == "/api/routes/transit/timetable-preview") {
                    val data = runCatching { mapper.readTree(wrapped.contentAsByteArray).path("data") }.getOrNull()
                    state.output?.let {
                        val evidence = mapOf(
                            "observedAt" to Instant.now(), "httpStatus" to wrapped.status,
                            "preview" to data?.get("preview")?.takeUnless { it.isNull },
                            "missingEntranceWalk" to data?.get("missingEntranceWalk")?.takeUnless { it.isNull },
                            "walkingRefinement" to walkingClients.ifAvailable?.diagnostics(),
                        )
                        val previewFile = it.resolve("ui-timetable-preview.json").toFile()
                        if (!previewFile.exists()) mapper.writeValue(it.resolve("ui-timetable-preview-first.json").toFile(), evidence)
                        mapper.writeValue(previewFile, evidence)
                    }
                }
                if (http.method == "POST" && http.requestURI == "/api/routes/transit/bus-preview") {
                    val preview = runCatching {
                        mapper.readTree(wrapped.contentAsByteArray).path("data").path("preview")
                    }.getOrNull()
                    if (preview != null && !preview.isMissingNode && !preview.isNull) state.output?.let {
                        mapper.writeValue(it.resolve("ui-live-bus-preview.json").toFile(), preview)
                    }
                }
            } finally { wrapped.copyBodyToResponse() }
        }) }
}

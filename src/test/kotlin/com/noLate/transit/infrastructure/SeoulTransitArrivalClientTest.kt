package com.noLate.transit.infrastructure

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.eta.resilience.EtaCalculationDeadline
import com.noLate.eta.resilience.EtaProviderCircuitState
import com.noLate.eta.resilience.EtaProviderGuard
import com.noLate.eta.resilience.EtaProviderResiliencePolicy
import com.noLate.eta.resilience.StaticEtaProviderResiliencePolicyResolver
import com.noLate.global.observability.NoLateOperationalMetrics
import com.noLate.transit.domain.TransitArrivalDto
import com.noLate.transit.domain.TransitArrivalFreshnessEvidence
import com.noLate.transit.application.TransitArrivalService
import com.sun.net.httpserver.HttpServer
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.mockito.kotlin.mock

class SeoulTransitArrivalClientTest {
    @Test
    fun `실제 HTTP 어댑터 오류는 service fallback 뒤에도 안전한 코드로 남고 정상 회복은 유지한다`() {
        val body = AtomicReference("""{"code":"ERROR-337","message":"fixture-secret-message","total":0}""")
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                calls.incrementAndGet()
                val bytes = body.get().toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
        try {
            val registry = SimpleMeterRegistry()
            val metrics = TransitProviderWireMetrics(registry)
            val client = SeoulTransitArrivalClient("", "fixture-key", "",
                "http://127.0.0.1:${server.address.port}", "http://127.0.0.1:${server.address.port}",
                wireMetrics = metrics)
            val testClock = java.time.Clock.fixed(Instant.parse("2026-10-08T08:00:15Z"), java.time.ZoneOffset.UTC)
            val service = TransitArrivalService(client, mock<TagoTransitArrivalClient>(), clock = testClock)
            assertTrue(service.getSubwayArrivals("노원역", "4호선", null, "DOWN", 10).isEmpty())
            assertEquals(1, calls.get(), "Application error is not a normal empty-station alias retry")
            val failure = metrics.failureDiagnostics().single()
            assertEquals("ERROR-337", failure.code)
            assertEquals(1L, failure.failureCount)
            body.set("""{"realtimeArrivalList":[{"subwayId":"1004","statnNm":"노원",
                "statnId":"1004000411","btrainNo":"4012","btrainSttus":"일반","updnLine":"하행",
                "barvlDt":"180","recptnDt":"2026-10-08 17:00:00"}]}""")
            assertEquals("4012", service.getSubwayArrivals("노원", "4호선", null, "DOWN", 10).single().trainNumber)
            assertEquals(2, calls.get())
            assertEquals(listOf(failure), metrics.failureDiagnostics(), "Past error diagnostics are not a new failure")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 열차 종별은 명시된 일반 급행만 해석하고 식별자를 보존한다`() {
        listOf("일반" to false, "급행" to true, "특급" to true, "ITX" to true, "미확인" to null, "" to null)
            .forEach { (type, expectedExpress) ->
                val response = jacksonObjectMapper().readTree("""
                    {"realtimeArrivalList":[{"subwayId":"1004","statnNm":"서울역",
                    "statnId":"1004000426","btrainNo":"4012","btrainSttus":"$type",
                    "barvlDt":"180","recptnDt":"2026-10-04 15:00:00"}]}
                """.trimIndent())

                val arrival = createClient().parseSubwayArrivals(response, "4호선", null, null, 10).single()

                assertEquals(expectedExpress, arrival.express, "종별=$type")
                assertEquals("1004", arrival.subwayLineId)
                assertEquals("1004000426", arrival.subwayStationId)
                assertEquals("4012", arrival.trainNumber)
            }
    }
    @Test
    fun `서울 지하철 INFO-200은 빈 성공으로 다음 역명 후보를 조회하고 circuit을 열지 않는다`() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                calls.incrementAndGet()
                val body = """
                    {"RESULT":{"CODE":"INFO-200","MESSAGE":"해당하는 데이터가 없습니다."}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val registry = SimpleMeterRegistry()
        val deadline = EtaCalculationDeadline()
        val guard = EtaProviderGuard(
            policyResolver = StaticEtaProviderResiliencePolicyResolver(
                policies = mapOf(
                    "seoul_subway" to EtaProviderResiliencePolicy(
                        maxConcurrentCalls = 1,
                        maxQueuedCalls = 0,
                        maxQueueWait = Duration.ZERO,
                        failureThreshold = 1,
                        openDuration = Duration.ofSeconds(30),
                    )
                )
            ),
            calculationDeadline = deadline,
        )
        try {
            val client = SeoulTransitArrivalClient(
                commonApiKey = "",
                subwayApiKey = "key",
                busApiKey = "",
                subwayBaseUrl = "http://127.0.0.1:${server.address.port}",
                busBaseUrl = "http://127.0.0.1:${server.address.port}",
                calculationDeadline = deadline,
                operationalMetrics = NoLateOperationalMetrics(registry),
                providerGuard = guard,
                wireMetrics = TransitProviderWireMetrics(registry),
            )

            val arrivals = client.getSubwayArrivals("강남역", "2호선", null, null, 1)

            assertEquals(emptyList(), arrivals)
            assertEquals(2, calls.get())
            assertEquals(EtaProviderCircuitState.CLOSED, guard.snapshot("seoul_subway").circuitState)
            assertEquals(0, guard.snapshot("seoul_subway").consecutiveFailures)
            assertEquals(
                2L,
                registry.get("nolate.eta.transit.provider.wire.duration")
                    .tag("provider", "seoul_subway")
                    .tag("operation", "arrival")
                    .tag("outcome", "empty")
                    .timer()
                    .count(),
            )
            assertEquals(
                1L,
                registry.get("nolate.eta.transit.provider.duration")
                    .tag("provider", "seoul_subway")
                    .tag("outcome", "empty")
                    .timer()
                    .count(),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 지하철 HTTP 200 RESULT 오류는 wire application error와 circuit failure가 된다`() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                calls.incrementAndGet()
                val body = """
                    {"RESULT":{"CODE":"INFO-100","MESSAGE":"invalid key"}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val registry = SimpleMeterRegistry()
        val deadline = EtaCalculationDeadline()
        val guard = EtaProviderGuard(
            policyResolver = StaticEtaProviderResiliencePolicyResolver(
                policies = mapOf(
                    "seoul_subway" to EtaProviderResiliencePolicy(
                        maxConcurrentCalls = 1,
                        maxQueuedCalls = 0,
                        maxQueueWait = Duration.ZERO,
                        failureThreshold = 1,
                        openDuration = Duration.ofSeconds(30),
                    )
                )
            ),
            calculationDeadline = deadline,
        )
        try {
            val client = SeoulTransitArrivalClient(
                commonApiKey = "",
                subwayApiKey = "key",
                busApiKey = "",
                subwayBaseUrl = "http://127.0.0.1:${server.address.port}",
                busBaseUrl = "http://127.0.0.1:${server.address.port}",
                calculationDeadline = deadline,
                operationalMetrics = NoLateOperationalMetrics(registry),
                providerGuard = guard,
                wireMetrics = TransitProviderWireMetrics(registry),
            )

            assertFailsWith<TransitProviderApplicationException> {
                client.getSubwayArrivals("강남", "2호선", null, null, 1)
            }

            assertEquals(1, calls.get())
            assertEquals(EtaProviderCircuitState.OPEN, guard.snapshot("seoul_subway").circuitState)
            assertEquals(
                1L,
                registry.get("nolate.eta.transit.provider.wire.duration")
                    .tag("provider", "seoul_subway")
                    .tag("operation", "arrival")
                    .tag("outcome", "application_error")
                    .timer()
                    .count(),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 지하철 일일 한도 초과는 빈 도착 성공이 아니며 오류 원문을 노출하지 않는다`() {
        // 실제 공급자는 HTTP 200 안에 status 500과 ERROR-337을 반환한다.
        // 이 응답을 정상적인 차량 없음으로 해석하거나 원문을 예외에 넣지 않는다.
        val error = assertFailsWith<TransitProviderApplicationException> {
            createClient().parseSubwayArrivals(
                response = jacksonObjectMapper().readTree("""
                    {"status":500,"code":"ERROR-337","message":"fixture-secret-provider-message",
                     "link":"fixture-secret-link","developerMessage":"fixture-secret-detail","total":0}
                """.trimIndent()),
                lineName = "4호선",
                directionName = null,
                directionCode = "DOWN",
                limit = 10,
            )
        }
        assertTrue(error.message.orEmpty().contains("ERROR-337"))
        assertTrue(!error.message.orEmpty().contains("fixture-secret"))
    }

    @Test
    fun `서울 지하철 code와 도착목록이 모두 없는 malformed JSON은 빈 성공이 아니다`() {
        val client = createClient()

        listOf(
            "{}",
            """{"RESULT":{"CODE":"INFO-000"}}""",
            """{"RESULT":{"CODE":"INFO-000"},"realtimeArrivalList":{}}""",
        ).forEach { malformedResponse ->
            assertFailsWith<TransitProviderApplicationException> {
                client.parseSubwayArrivals(
                    response = jacksonObjectMapper().readTree(malformedResponse),
                    lineName = "2호선",
                    directionName = null,
                    directionCode = "DOWN",
                    limit = 1,
                    observedAt = Instant.parse("2026-08-01T08:05:00Z"),
                )
            }
        }
    }

    @Test
    fun `서울 버스 HTTP 200 header 오류는 빈 도착정보가 아니라 예외다`() {
        val client = createClient()

        assertFailsWith<TransitProviderApplicationException> {
            client.parseBusArrivals(
                response = """
                    <ServiceResult>
                      <msgHeader><headerCd>7</headerCd><headerMsg>invalid key</headerMsg></msgHeader>
                      <msgBody />
                    </ServiceResult>
                """.trimIndent(),
                routeName = "402",
                limit = 1,
            )
        }
    }

    @Test
    fun `서울 버스 정상 빈 station lookup은 negative cache로 고정되지 않는다`() {
        val stationCalls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/stationinfo/getStationByName") { exchange ->
                val attempt = stationCalls.incrementAndGet()
                val item = if (attempt == 1) "" else "<itemList><arsId>02005</arsId></itemList>"
                val body = """
                    <ServiceResult>
                      <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                      <msgBody>$item</msgBody>
                    </ServiceResult>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            createContext("/stationinfo/getStationByUid") { exchange ->
                val body = """
                    <ServiceResult>
                      <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                      <msgBody><itemList>
                        <rtNm>402</rtNm><stNm>서울역</stNm><arrmsg1>2분 후</arrmsg1><traTime1>120</traTime1>
                      </itemList></msgBody>
                    </ServiceResult>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            val client = SeoulTransitArrivalClient(
                commonApiKey = "",
                subwayApiKey = "",
                busApiKey = "key",
                subwayBaseUrl = "http://127.0.0.1:${server.address.port}",
                busBaseUrl = "http://127.0.0.1:${server.address.port}",
            )

            assertEquals(emptyList(), client.getBusArrivals(null, "서울역", "402", 1))
            assertEquals(1, client.getBusArrivals(null, "서울역", "402", 1).size)
            assertEquals(2, stationCalls.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 버스 Encoding 인증키를 decoding 키로 정규화해 정확히 한 번 인코딩한다`() {
        val stationQuery = AtomicReference<String>()
        val arrivalQuery = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/stationinfo/getStationByName") { exchange ->
                stationQuery.set(exchange.requestURI.rawQuery)
                val body = """
                    <ServiceResult>
                      <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                      <msgBody><itemList><arsId>02005</arsId></itemList></msgBody>
                    </ServiceResult>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            createContext("/stationinfo/getStationByUid") { exchange ->
                arrivalQuery.set(exchange.requestURI.rawQuery)
                val body = """
                    <ServiceResult>
                      <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                      <msgBody><itemList>
                        <rtNm>402</rtNm><stNm>서울역</stNm><arrmsg1>2분 후</arrmsg1><traTime1>120</traTime1>
                      </itemList></msgBody>
                    </ServiceResult>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            val client = SeoulTransitArrivalClient(
                commonApiKey = "",
                subwayApiKey = "",
                busApiKey = "decoded%2Bkey%2Fwith%3D%3D",
                subwayBaseUrl = "http://127.0.0.1:${server.address.port}",
                busBaseUrl = "http://127.0.0.1:${server.address.port}",
            )

            val arrivals = client.getBusArrivals(
                arsId = null,
                stationName = "서울역",
                routeName = "402",
                limit = 1,
            )

            assertEquals(1, arrivals.size)
            listOf(requireNotNull(stationQuery.get()), requireNotNull(arrivalQuery.get())).forEach { query ->
                val encodedKey = query.substringAfter("serviceKey=").substringBefore('&')
                assertTrue(!encodedKey.contains("%25", ignoreCase = true))
                assertEquals(
                    "decoded+key/with==",
                    URLDecoder.decode(encodedKey, StandardCharsets.UTF_8),
                )
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 버스는 저장된 정류장 번호로만 조회하고 성공 latency를 기록한다`() {
        val stationLookups = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/stationinfo/getStationByName") { exchange ->
                stationLookups.incrementAndGet()
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
            }
            createContext("/stationinfo/getStationByUid") { exchange ->
                val body = """
                    <ServiceResult><msgBody><itemList>
                      <rtNm>402</rtNm><stNm>서울역버스환승센터</stNm>
                      <arrmsg1>2분 후</arrmsg1><traTime1>120</traTime1>
                    </itemList></msgBody></ServiceResult>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/xml")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val registry = SimpleMeterRegistry()
        try {
            val client = SeoulTransitArrivalClient(
                commonApiKey = "",
                subwayApiKey = "",
                busApiKey = "key",
                subwayBaseUrl = "http://127.0.0.1:${server.address.port}",
                busBaseUrl = "http://127.0.0.1:${server.address.port}",
                operationalMetrics = NoLateOperationalMetrics(registry),
            )

            val arrivals = client.getBusArrivals(
                arsId = "02005",
                stationName = "서울역버스환승센터",
                routeName = "402",
                limit = 1,
            )

            assertEquals(1, arrivals.size)
            assertEquals("02005", arrivals.single().arsId)
            assertEquals(0, stationLookups.get())
            assertEquals(
                1L,
                registry.get("nolate.eta.transit.provider.duration")
                    .tag("provider", "seoul_bus")
                    .tag("outcome", "success")
                    .timer()
                    .count(),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `서울 버스 차량 유형 코드를 사용자 표시값으로 변환한다`() {
        assertEquals("일반", seoulBusVehicleType("0"))
        assertEquals("저상", seoulBusVehicleType("1"))
        assertEquals("굴절", seoulBusVehicleType("2"))
        assertEquals(null, seoulBusVehicleType(null))
        assertEquals(null, seoulBusVehicleType("9"))
    }

    @Test
    fun `서울 버스 XML에서 저상 막차 행선지와 도착 상태를 보존한다`() {
        val client = createClient()
        val arrivals = client.parseBusArrivals(
            response = """
                <ServiceResult>
                  <msgBody>
                    <itemList>
                      <rtNm>402</rtNm>
                      <stNm>서울역버스환승센터</stNm>
                      <adirection>후암약수터</adirection>
                      <staOrd>44</staOrd>
                      <sectOrd1>44</sectOrd1>
                      <arrmsg1>곧 도착</arrmsg1>
                      <traTime1>0</traTime1>
                      <isArrive1>1</isArrive1>
                      <isLast1>1</isLast1>
                      <busType1>1</busType1>
                      <stationNm1>장지공영차고지</stationNm1>
                    </itemList>
                  </msgBody>
                </ServiceResult>
            """.trimIndent(),
            routeName = "402번",
            limit = 2,
        )

        assertEquals(1, arrivals.size)
        assertEquals("장지공영차고지", arrivals.single().destinationName)
        assertEquals("저상", arrivals.single().vehicleType)
        assertEquals(true, arrivals.single().lowFloor)
        assertEquals(true, arrivals.single().lastTrain)
        assertEquals("ARRIVED", arrivals.single().arrivalStatus.name)
        assertEquals("도착", arrivals.single().arrivalMessage)
        assertEquals(null, arrivals.single().expectedAt)
        assertEquals(null, arrivals.single().waitSeconds)
        assertEquals(null, arrivals.single().sourceUpdatedAt)
        assertEquals(
            TransitArrivalFreshnessEvidence.LOCAL_RECEIPT_TIMESTAMP_ONLY,
            arrivals.single().freshnessEvidence,
        )
    }

    @Test
    fun `조회 정류소 도착 코드와 양수 예보가 충돌하면 도착 문구와 시각을 숨긴다`() {
        val arrivals = createClient().parseBusArrivals(
            response = """
                <ServiceResult><msgBody><itemList>
                  <rtNm>402</rtNm><staOrd>44</staOrd><mkTm>2026-08-01 17:00:00.0</mkTm>
                  <sectOrd1>44</sectOrd1><isArrive1>1</isArrive1><traTime1>90</traTime1><arrmsg1>곧 도착</arrmsg1>
                  <sectOrd2>44</sectOrd2><isArrive2>1</isArrive2><traTime2>0</traTime2><arrmsg2>2분 30초 후 도착</arrmsg2>
                </itemList></msgBody></ServiceResult>
            """.trimIndent(), routeName = "402", limit = 2,
        )

        assertEquals(listOf("UNKNOWN", "UNKNOWN"), arrivals.map { it.arrivalStatus.name })
        assertTrue(arrivals.all { it.expectedAt == null && it.arrivalMessage == null })
    }

    @Test
    fun `상류 정류소에 도착한 버스는 계속 예보하고 조회 정류소를 지난 버스는 예보를 종료한다`() {
        val arrivals = createClient().parseBusArrivals(
            response = """
                <ServiceResult><msgBody><itemList>
                  <rtNm>402</rtNm><staOrd>44</staOrd><mkTm>2026-08-01 17:00:00.0</mkTm>
                  <sectOrd1>43</sectOrd1><isArrive1>1</isArrive1><arrmsg1>2분 30초 후 도착</arrmsg1>
                  <sectOrd2>45</sectOrd2><isArrive2>0</isArrive2><traTime2>90</traTime2>
                </itemList></msgBody></ServiceResult>
            """.trimIndent(),
            routeName = "402",
            limit = 2,
        )

        assertEquals(listOf("IN_TRANSIT", "DEPARTED"), arrivals.map { it.arrivalStatus.name })
        assertEquals(listOf(150, null), arrivals.map { it.waitSeconds })
        assertEquals(listOf("2026-08-01T08:02:30Z", null), arrivals.map { it.expectedAt })
    }

    @Test
    fun `정류소 순번과 예정 초가 없는 임박 응답에 도착시각을 만들지 않는다`() {
        val arrival = createClient().parseBusArrivals(
            response = """
                <ServiceResult><msgBody><itemList>
                  <rtNm>402</rtNm><mkTm>2026-08-01 17:00:00.0</mkTm>
                  <isArrive1>1</isArrive1><traTime1>0</traTime1><arrmsg1>곧 도착</arrmsg1>
                </itemList></msgBody></ServiceResult>
            """.trimIndent(),
            routeName = "402",
            limit = 1,
        ).single()

        assertEquals("APPROACHING", arrival.arrivalStatus.name)
        assertEquals(null, arrival.waitSeconds)
        assertEquals(null, arrival.expectedAt)
    }

    @Test
    fun `출발대기인 차량은 서울시 응답에 양수 여행시간이 있어도 도착시각을 제공하지 않는다`() {
        val arrival = createClient().parseBusArrivals(
            response = """
                <ServiceResult><msgBody><itemList>
                  <rtNm>N37</rtNm><staOrd>3</staOrd><mkTm>2026-11-27 00:17:30.0</mkTm>
                  <sectOrd1>2</sectOrd1><isArrive1>2</isArrive1><traTime1>104</traTime1><arrmsg1>출발대기</arrmsg1>
                </itemList></msgBody></ServiceResult>
            """.trimIndent(),
            routeName = "N37",
            limit = 1,
        ).single()

        assertEquals("UNKNOWN", arrival.arrivalStatus.name)
        assertEquals("출발대기", arrival.arrivalMessage)
        assertEquals(null, arrival.waitSeconds)
        assertEquals(null, arrival.expectedAt)
    }

    @Test
    fun `실제 N37의 임박 문구와 함께 받은 83초 예보는 시계와 대기 표시에 사용한다`() {
        val arrival = createClient().parseBusArrivals(
            response = """
                <ServiceResult><msgBody><itemList>
                  <rtNm>N37</rtNm><staOrd>76</staOrd><mkTm>2026-11-27 00:23:20.0</mkTm>
                  <isArrive1>0</isArrive1><traTime1>83</traTime1><arrmsg1>곧 도착</arrmsg1>
                </itemList></msgBody></ServiceResult>
            """.trimIndent(),
            routeName = "N37",
            limit = 1,
        ).single()

        assertEquals("IN_TRANSIT", arrival.arrivalStatus.name)
        assertEquals(83, arrival.waitSeconds)
        assertEquals("2026-11-26T15:24:43Z", arrival.expectedAt)
    }

    @Test
    fun `서울 버스 공식 제공시각 mkTm을 원천 freshness와 도착예정 기준으로 사용한다`() {
        val client = createClient()
        val arrival = client.parseBusArrivals(
            response = """
                <ServiceResult>
                  <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                  <msgBody>
                    <itemList>
                      <rtNm>402</rtNm>
                      <stNm>서울역버스환승센터</stNm>
                      <mkTm>2026-08-01 17:00:00.0</mkTm>
                      <arrmsg1>2분 후</arrmsg1>
                      <traTime1>120</traTime1>
                    </itemList>
                  </msgBody>
                </ServiceResult>
            """.trimIndent(),
            routeName = "402",
            limit = 1,
        ).single()

        assertEquals("2026-08-01T08:00:00Z", arrival.sourceUpdatedAt)
        assertEquals("2026-08-01T08:02:00Z", arrival.expectedAt)
        assertEquals(
            TransitArrivalFreshnessEvidence.PROVIDER_SOURCE_TIMESTAMP,
            arrival.freshnessEvidence,
        )
    }

    @Test
    fun `서울 버스 제공시각 형식이 깨지면 로컬 수신 증거로 fail closed 한다`() {
        val client = createClient()
        val arrival = client.parseBusArrivals(
            response = """
                <ServiceResult>
                  <msgHeader><headerCd>0</headerCd><headerMsg>OK</headerMsg></msgHeader>
                  <msgBody>
                    <itemList>
                      <rtNm>402</rtNm>
                      <mkTm>not-a-provider-time</mkTm>
                      <arrmsg1>2분 후</arrmsg1>
                      <traTime1>120</traTime1>
                    </itemList>
                  </msgBody>
                </ServiceResult>
            """.trimIndent(),
            routeName = "402",
            limit = 1,
        ).single()

        assertEquals(null, arrival.sourceUpdatedAt)
        assertEquals(
            TransitArrivalFreshnessEvidence.LOCAL_RECEIPT_TIMESTAMP_ONLY,
            arrival.freshnessEvidence,
        )
    }

    @Test
    fun `ODsay 하행 코드로 반대 방향 지하철 도착정보를 제외한다`() {
        val client = createClient()
        val arrivals = listOf(
            subwayArrival(direction = "상행", destinationName = "당고개"),
            subwayArrival(direction = "하행", destinationName = "오이도"),
        )

        val filtered = client.filterSubwayDirection(
            arrivals = arrivals,
            directionName = "사당 방면",
            directionCode = "DOWN",
        )

        assertEquals(listOf("오이도"), filtered.map { it.destinationName })
    }

    @Test
    fun `방향 매칭이 불가능하면 빈 값 때문에 결과를 버리지 않는다`() {
        val client = createClient()
        val arrivals = listOf(
            subwayArrival(direction = null, destinationName = null),
            subwayArrival(direction = "상행", destinationName = "당고개"),
        )

        val filtered = client.filterSubwayDirection(
            arrivals = arrivals,
            directionName = "사당 방면",
            directionCode = null,
        )

        assertEquals(arrivals, filtered)
    }

    @Test
    fun `서울 지하철 expectedAt은 서버 수신시각이 아니라 recptnDt 원천시각에 대기초를 더한다`() {
        val client = createClient()
        val response = jacksonObjectMapper().readTree(
            """
                {
                  "realtimeArrivalList": [{
                    "subwayId": "1002",
                    "statnNm": "강남",
                    "updnLine": "하행",
                    "barvlDt": "120",
                    "recptnDt": "2026-08-01 17:00:00",
                    "arvlMsg2": "2분 후"
                  }]
                }
            """.trimIndent()
        )

        val arrival = client.parseSubwayArrivals(
            response = response,
            lineName = "2호선",
            directionName = null,
            directionCode = "DOWN",
            limit = 1,
            observedAt = Instant.parse("2026-08-01T08:05:00Z"),
        ).single()

        assertEquals("2026-08-01T08:00:00Z", arrival.sourceUpdatedAt)
        assertEquals("2026-08-01T08:02:00Z", arrival.expectedAt)
        assertEquals("2026-08-01T08:05:00Z", arrival.observedAt)
        assertEquals(
            TransitArrivalFreshnessEvidence.PROVIDER_SOURCE_TIMESTAMP,
            arrival.freshnessEvidence,
        )
    }

    @Test
    fun `서울 열차 숫자 예보가 없으면 명시된 분과 초만 계산하고 상태 알림을 도착시각으로 바꾸지 않는다`() {
        val response = jacksonObjectMapper().readTree(
            """{"realtimeArrivalList":[
                {"btrainNo":"4211","subwayId":"1004","statnNm":"동작","arvlCd":"99","arvlMsg2":"3분 25초 후 (이촌)","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4213","subwayId":"1004","statnNm":"동작","arvlCd":"4","barvlDt":"0","arvlMsg2":"전역 도착","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4215","subwayId":"1004","statnNm":"동작","arvlCd":"1","barvlDt":"0","arvlMsg2":"동작 도착","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4217","subwayId":"1004","statnNm":"동작","arvlMsg2":"3분 25초 후 도착","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4219","subwayId":"1004","statnNm":"동작","arvlMsg2":"도착 예정","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4221","subwayId":"1004","statnNm":"동작","arvlCd":"0","arvlMsg2":"곧 도착","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4223","subwayId":"1004","statnNm":"동작","arvlCd":"99","barvlDt":"133","arvlMsg2":"2분 후","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4225","subwayId":"1004","statnNm":"동작","arvlCd":"1","barvlDt":"133","arvlMsg2":"2분 후","recptnDt":"2026-11-28 00:23:00"},
                {"btrainNo":"4227","subwayId":"1004","statnNm":"동작","arvlCd":"2","barvlDt":"133","arvlMsg2":"출발","recptnDt":"2026-11-28 00:23:00"}
            ]}""",
        )
        val arrivals = createClient().parseSubwayArrivals(response, null, null, null, 10,
            Instant.parse("2026-11-27T15:23:15Z"))

        assertEquals(listOf(205, null, 0, 205, null, null, 133, null, null), arrivals.map { it.waitSeconds })
        assertEquals(listOf("IN_TRANSIT", "PREVIOUS_STOP", "ARRIVED", "IN_TRANSIT", "UNKNOWN", "APPROACHING",
            "IN_TRANSIT", "UNKNOWN", "DEPARTED"), arrivals.map { it.arrivalStatus.name })
        assertEquals("2026-11-27T15:26:25Z", arrivals.first().expectedAt)
        assertEquals("2026-11-27T15:23:00Z", arrivals[2].expectedAt)
        assertEquals("2026-11-27T15:25:13Z", arrivals[6].expectedAt)
        assertTrue(listOf(1, 4, 5, 7, 8).all { arrivals[it].expectedAt == null })
        assertEquals(listOf("전역 도착", "동작 도착", null, null), listOf(1, 2, 4, 7).map { arrivals[it].arrivalMessage })
    }

    @Test
    fun `종착역 결측은 같은 서울 응답에서 형식이 명확한 행선지로만 채운다`() {
        val response = jacksonObjectMapper().readTree(
            """
            {
              "realtimeArrivalList": [
                {"subwayId":"1004","statnNm":"사당","updnLine":"하행","btrainNo":"4335",
                 "bstatnNm":"-2","trainLineNm":"금정행 - 남태령방면","barvlDt":"510",
                 "recptnDt":"2026-11-20 00:00:35","btrainSttus":"일반","arvlCd":"99"},
                {"subwayId":"1004","statnNm":"사당","updnLine":"하행","btrainNo":"4336",
                 "bstatnNm":"-2","trainLineNm":"남태령방면"},
                {"subwayId":"1004","statnNm":"사당","updnLine":"하행","btrainNo":"4337",
                 "bstatnNm":"오이도","trainLineNm":"금정행 - 남태령방면"},
                {"subwayId":"1004","statnNm":"사당","updnLine":"하행","btrainNo":"4338",
                 "bstatnNm":"-2","trainLineNm":"금정행 - 남태령방면 - 다른방면"},
                {"subwayId":"1004","statnNm":"사당","updnLine":"하행","btrainNo":"4339","bstatnNm":"-2"}
              ]
            }
            """.trimIndent(),
        )
        val rows = createClient().parseSubwayArrivals(
            response, lineName = "4호선", directionName = null, directionCode = "DOWN", limit = 10,
            observedAt = Instant.parse("2026-11-19T15:01:03Z"),
        ).associateBy { requireNotNull(it.trainNumber) }

        assertEquals(mapOf("4335" to "금정", "4336" to null, "4337" to "오이도", "4338" to null, "4339" to null),
            rows.mapValues { (_, row) -> row.destinationName })
        assertEquals("2026-11-19T15:00:35Z", rows["4335"]?.sourceUpdatedAt)
        assertEquals("2026-11-19T15:09:05Z", rows["4335"]?.expectedAt)
    }

    @Test
    fun `서울 지하철 원천 관측시각이 없으면 로컬 수신시각만 있다는 증거를 보존한다`() {
        val client = createClient()
        val response = jacksonObjectMapper().readTree(
            """
                {
                  "realtimeArrivalList": [{
                    "subwayId": "1002",
                    "statnNm": "강남",
                    "updnLine": "하행",
                    "barvlDt": "120",
                    "arvlMsg2": "2분 후"
                  }]
                }
            """.trimIndent()
        )

        val arrival = client.parseSubwayArrivals(
            response = response,
            lineName = "2호선",
            directionName = null,
            directionCode = "DOWN",
            limit = 1,
            observedAt = Instant.parse("2026-08-01T08:05:00Z"),
        ).single()

        assertEquals(null, arrival.sourceUpdatedAt)
        assertEquals("2026-08-01T08:07:00Z", arrival.expectedAt)
        assertEquals(
            TransitArrivalFreshnessEvidence.LOCAL_RECEIPT_TIMESTAMP_ONLY,
            arrival.freshnessEvidence,
        )
    }

    private fun createClient() = SeoulTransitArrivalClient(
        commonApiKey = "",
        subwayApiKey = "",
        busApiKey = "",
        subwayBaseUrl = "http://localhost",
        busBaseUrl = "http://localhost",
    )

    private fun subwayArrival(
        direction: String?,
        destinationName: String?,
    ) = TransitArrivalDto(
        provider = "seoul-openapi",
        kind = "SUBWAY",
        direction = direction,
        destinationName = destinationName,
    )
}

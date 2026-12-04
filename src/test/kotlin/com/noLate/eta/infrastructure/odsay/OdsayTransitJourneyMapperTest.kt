package com.noLate.eta.infrastructure.odsay

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.eta.domain.TransitJourneySearchRequest
import com.noLate.eta.domain.TransitLegMode
import com.noLate.eta.domain.TransitLegTimingBasis
import com.noLate.eta.domain.TransitServiceClass
import com.noLate.transit.domain.TransitCityCodeNamespace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

class OdsayTransitJourneyMapperTest {
    private val objectMapper = jacksonObjectMapper()
    private val mapper = OdsayTransitJourneyMapper()
    private val fetchedAt = Instant.parse("2026-07-29T02:59:30Z")

    @Test
    fun `일요일의 평일 전용 버스만 제외하고 같은 정류장 대안을 사용한다`() {
        val restricted = """{"busNo":"8146(새벽맞춤버스.평일운행)","busID":2822539}"""
        val normal = """{"busNo":"360","busID":1440}"""
        fun route(start: String, end: String, lanes: String) = objectMapper.readTree(
            """{"result":{"paths":[{"pathType":2,"totalTime":6,"startDateTime":"$start","endDateTime":"$end",
                "rps":[{"trafficType":2,"duration":6,"startDateTime":"$start","endDateTime":"$end",
                         "startID":30,"endID":40,"lane":[$lanes]}]}]}}""",
        )
        val query = request().copy(departureAt = Instant.parse("2026-11-14T15:00:00Z"))
        val sunday = mapper.map(route("202611152223", "202611152229", "$restricted,$normal"), query, fetchedAt)
        assertEquals("1440", sunday.single().rideLegs.single().line?.providerRouteId)
        assertEquals(TransitLegTimingBasis.ROUTE_ESTIMATE, sunday.single().rideLegs.single().timingBasis)
        assertTrue(mapper.map(route("202611152223", "202611152229", restricted), query, fetchedAt).isEmpty())
        for ((start, end) in listOf(
            "202611150130" to "202611150136",
            "202611152357" to "202611160003",
            "202611160450" to "202611160456",
        )) {
            assertEquals("2822539", mapper.map(route(start, end, "$restricted,$normal"), query, fetchedAt)
                .single().rideLegs.single().line?.providerRouteId)
        }
    }

    @Test
    fun `maasRP의 표시용 시각과 대기 노선 및 정류장 식별자를 canonical 여정으로 보존한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": {
                      "pathType": "2",
                      "totalTime": "40",
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291240",
                      "rps": [
                        {
                          "trafficType": 3,
                          "duration": 5,
                          "startDateTime": "202607291200",
                          "endDateTime": "202607291205"
                        },
                        {
                          "trafficType": 2,
                          "duration": 20,
                          "waitingTime": 4,
                          "startDateTime": "202607291205",
                          "endDateTime": "202607291225",
                          "startID": 100,
                          "startLocalStationID": "SEOUL_NODE_1",
                          "startStationCityCode": 1000,
                          "startStationProviderCode": 1,
                          "startArsID": "02005",
                          "startName": "서울역버스환승센터",
                          "endID": 200,
                          "endLocalStationID": "SEOUL_NODE_2",
                          "endStationCityCode": 1000,
                          "endStationProviderCode": 1,
                          "endArsID": "22009",
                          "endName": "사당역",
                          "lane": {
                            "busNo": "402",
                            "busID": "12018",
                            "busLocalBlID": "100100057",
                            "busCityCode": 1000,
                            "busProviderCode": 1
                          }
                        },
                        {
                          "trafficType": 3,
                          "duration": 3,
                          "startDateTime": "202607291225",
                          "endDateTime": "202607291228"
                        },
                        {
                          "trafficType": 1,
                          "duration": 10,
                          "waitingTime": 2,
                          "startDateTime": "202607291228",
                          "endDateTime": "202607291238",
                          "startID": 226,
                          "startName": "사당",
                          "endID": 222,
                          "endName": "강남",
                          "way": "강남 방면",
                          "wayCode": 2,
                          "lane": [{
                            "name": "수도권 2호선",
                            "subwayCode": 2,
                            "subwayCityCode": 1000
                          }]
                        },
                        {
                          "trafficType": 3,
                          "duration": 2,
                          "startDateTime": "202607291238",
                          "endDateTime": "202607291240"
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()
        )

        val journeys = mapper.map(response, request(), fetchedAt)

        assertEquals(1, journeys.size)
        val journey = journeys.single()
        assertEquals("odsay", journey.provider)
        assertEquals(Instant.parse("2026-07-29T03:00:00Z"), journey.departureAt)
        assertEquals(Instant.parse("2026-07-29T03:40:00Z"), journey.arrivalAt)
        assertEquals(40, journey.totalMinutes)
        assertEquals(fetchedAt, journey.fetchedAt)
        assertEquals(5, journey.legs.size)

        val bus = journey.legs[1]
        assertEquals(TransitLegMode.BUS, bus.mode)
        assertEquals(20, bus.durationMinutes)
        assertEquals(4, bus.waitingMinutes)
        assertEquals(Instant.parse("2026-07-29T03:05:00Z"), bus.scheduledDepartureAt)
        assertEquals(Instant.parse("2026-07-29T03:25:00Z"), bus.scheduledArrivalAt)
        assertEquals(TransitLegTimingBasis.ROUTE_ESTIMATE, bus.timingBasis)
        assertEquals(TransitCityCodeNamespace.ODSAY_CID, bus.from?.cityCodeNamespace)
        assertEquals("12018", bus.line?.providerRouteId)
        assertEquals("100100057", bus.line?.localRouteId)
        assertEquals("1000", bus.line?.cityCode)
        assertEquals("1", bus.line?.providerCode)
        assertEquals("402", bus.line?.name)
        assertEquals(
            setOf("PROVIDER:odsay:100", "ARS:02005", "CITY:1000:SEOUL_NODE_1"),
            bus.from?.stableIds(journey.provider),
        )
        assertEquals(
            setOf("PROVIDER:odsay:200", "ARS:22009", "CITY:1000:SEOUL_NODE_2"),
            bus.to?.stableIds(journey.provider),
        )

        val subway = journey.legs[3]
        assertEquals(TransitLegMode.SUBWAY, subway.mode)
        assertEquals(TransitLegTimingBasis.ROUTE_ESTIMATE, subway.timingBasis)
        assertEquals("1000:2", subway.line?.providerRouteId)
        assertEquals("수도권 2호선", subway.line?.name)
        assertEquals(TransitServiceClass.LOCAL, subway.line?.serviceClass)
        assertEquals("강남 방면", subway.directionName)
        // 순환선의 공급자 상하행은 서울 시간표 방향 코드로 직접 복사하지 않는다.
        assertNull(subway.directionCode)
    }

    @Test
    fun `ODsay 급행 표기 계약으로 일반과 급행을 분류하고 상충 표기는 UNKNOWN으로 제한한다`() {
        val cases = listOf(
            "수도권 9호선(급행)" to TransitServiceClass.EXPRESS,
            "수도권 1호선 일반열차" to TransitServiceClass.LOCAL,
            "수도권 2호선" to TransitServiceClass.LOCAL,
            "수도권 9호선(급행)(일반)" to TransitServiceClass.UNKNOWN,
        )

        cases.forEach { (lineName, expectedClass) ->
            val response = objectMapper.readTree(
                """
                    {
                      "result": {
                        "paths": {
                          "pathType": 2,
                          "totalTime": 20,
                          "startDateTime": "202607291200",
                          "endDateTime": "202607291220",
                          "rps": {
                            "trafficType": 1,
                            "duration": 20,
                            "waitingTime": 3,
                            "startDateTime": "202607291200",
                            "endDateTime": "202607291220",
                            "startID": 226,
                            "startName": "서울역",
                            "endID": 222,
                            "endName": "사당",
                            "way": "사당 방면",
                            "wayCode": 2,
                            "lane": {
                              "name": "$lineName",
                              "subwayCode": 2,
                              "subwayCityCode": 1000
                            }
                          }
                        }
                      }
                    }
                """.trimIndent()
            )

            val serviceClass = mapper.map(response, request(), fetchedAt)
                .single()
                .legs
                .single()
                .line
                ?.serviceClass

            assertEquals(expectedClass, serviceClass, lineName)
        }
    }

    @Test
    fun `ODsay 지하철 노선명이 누락되면 serviceClass를 UNKNOWN으로 제한한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": {
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291220",
                      "rps": {
                        "trafficType": 1,
                        "duration": 20,
                        "startDateTime": "202607291200",
                        "endDateTime": "202607291220",
                        "startID": 226,
                        "startName": "서울역",
                        "endID": 222,
                        "endName": "사당",
                        "way": "사당 방면",
                        "wayCode": 2,
                        "lane": {
                          "subwayCode": 2,
                          "subwayCityCode": 1000
                        }
                      }
                    }
                  }
                }
            """.trimIndent()
        )

        val serviceClass = mapper.map(response, request(), fetchedAt)
            .single()
            .legs
            .single()
            .line
            ?.serviceClass

        assertEquals(TransitServiceClass.UNKNOWN, serviceClass)
    }

    @Test
    fun `공급자 오류가 최상위 배열이나 result 객체에 있으면 정상 경로로 처리하지 않는다`() {
        val errorResponses = listOf(
            """{"error":[{"code":"-99","message":"검색결과가 없습니다."}]}""",
            """{"result":{"error":{"code":"-8","msg":"입력값 오류"}}}""",
        )

        errorResponses.forEach { payload ->
            val error = assertThrows(IllegalStateException::class.java) {
                mapper.map(objectMapper.readTree(payload), request(), fetchedAt)
            }
            assertEquals("ODsay가 경로 조회 오류를 반환했습니다.", error.message)
            assertTrue(error.message.orEmpty().contains("ODsay"))
        }
    }

    @Test
    fun `시간 합계나 달력 날짜가 깨진 후보는 제외한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": [
                      {
                        "pathType": 2,
                        "totalTime": 30,
                        "startDateTime": "202607291200",
                        "endDateTime": "202607291230",
                        "rps": {"trafficType": 2, "duration": 20, "lane": {"busID": "1"}}
                      },
                      {
                        "pathType": 2,
                        "totalTime": 20,
                        "startDateTime": "202602301200",
                        "endDateTime": "202602301220",
                        "rps": {"trafficType": 2, "duration": 20, "lane": {"busID": "1"}}
                      }
                    ]
                  }
                }
            """.trimIndent()
        )

        assertTrue(mapper.map(response, request(), fetchedAt).isEmpty())
    }

    @Test
    fun `필수 duration이 깨진 구간 하나라도 있으면 해당 여정 전체를 제외한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": [{
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291220",
                      "rps": [
                        {"trafficType": 3, "duration": "invalid"},
                        {
                          "trafficType": 2,
                          "duration": 20,
                          "startID": 100,
                          "endID": 200,
                          "lane": {"busID": "12018", "busNo": "402"}
                        }
                      ]
                    }]
                  }
                }
            """.trimIndent()
        )

        assertTrue(mapper.map(response, request(), fetchedAt).isEmpty())
    }

    @Test
    fun `공급자 경로가 요청 departure보다 먼저 시작하면 같은 분이어도 제외한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": {
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291220",
                      "rps": {
                        "trafficType": 2,
                        "duration": 20,
                        "waitingTime": 3,
                        "startDateTime": "202607291200",
                        "endDateTime": "202607291220",
                        "startID": 100,
                        "endID": 200,
                        "lane": {"busID": "12018", "busNo": "402"}
                      }
                    }
                  }
                }
            """.trimIndent()
        )

        val requestAfterMinuteBoundary = request().copy(
            departureAt = Instant.parse("2026-07-29T03:00:30Z")
        )
        assertTrue(mapper.map(response, requestAfterMinuteBoundary, fetchedAt).isEmpty())
    }

    @Test
    fun `개별 구간은 유효해도 rps 사이에 숨은 시간 공백이 있으면 여정 전체를 제외한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": {
                      "pathType": 2,
                      "totalTime": 40,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291242",
                      "rps": [
                        {
                          "trafficType": 2,
                          "duration": 20,
                          "waitingTime": 3,
                          "startDateTime": "202607291200",
                          "endDateTime": "202607291220",
                          "startID": 100,
                          "endID": 200,
                          "lane": {"busID": "12018", "busNo": "402"}
                        },
                        {
                          "trafficType": 3,
                          "duration": 20,
                          "startDateTime": "202607291222",
                          "endDateTime": "202607291242"
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()
        )

        assertTrue(mapper.map(response, request(), fetchedAt).isEmpty())
    }

    @Test
    fun `시각 한쪽만 있는 rps는 환승 시간표로 신뢰하지 않고 제외한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": {
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291220",
                      "rps": {
                        "trafficType": 2,
                        "duration": 20,
                        "waitingTime": 3,
                        "startDateTime": "202607291200",
                        "startID": 100,
                        "endID": 200,
                        "lane": {"busID": "12018", "busNo": "402"}
                      }
                    }
                  }
                }
            """.trimIndent()
        )

        assertTrue(mapper.map(response, request(), fetchedAt).isEmpty())
    }

    @Test
    fun `구간 시간표와 duration이 서로 모순되면 실시간 보정에 사용하지 않는다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": [{
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607291200",
                      "endDateTime": "202607291220",
                      "rps": {
                        "trafficType": 2,
                        "duration": 20,
                        "waitingTime": 5,
                        "startDateTime": "202607291200",
                        "endDateTime": "202607291210",
                        "startID": 100,
                        "endID": 200,
                        "lane": {"busID": "12018", "busNo": "402"}
                      }
                    }]
                  }
                }
            """.trimIndent()
        )

        assertTrue(mapper.map(response, request(), fetchedAt).isEmpty())
    }

    @Test
    fun `자정을 넘는 한국 시간표를 정확한 Instant로 변환한다`() {
        val response = objectMapper.readTree(
            """
                {
                  "result": {
                    "paths": [{
                      "pathType": 2,
                      "totalTime": 20,
                      "startDateTime": "202607292355",
                      "endDateTime": "202607300015",
                      "rps": {
                        "trafficType": 1,
                        "duration": 20,
                        "waitingTime": 3,
                        "startDateTime": "202607292355",
                        "endDateTime": "202607300015",
                        "startID": 226,
                        "endID": 222,
                        "wayCode": 1,
                        "lane": {"name": "2호선", "subwayCode": 2, "subwayCityCode": 1000}
                      }
                    }]
                  }
                }
            """.trimIndent()
        )

        val journey = mapper.map(response, request(), fetchedAt).single()

        assertEquals(Instant.parse("2026-07-29T14:55:00Z"), journey.departureAt)
        assertEquals(Instant.parse("2026-07-29T15:15:00Z"), journey.arrivalAt)
        assertEquals(Instant.parse("2026-07-29T14:55:00Z"), journey.legs.single().scheduledDepartureAt)
        assertEquals(Instant.parse("2026-07-29T15:15:00Z"), journey.legs.single().scheduledArrivalAt)
    }

    @Test
    fun `시외 trafficType은 도보와 구분하고 원본 예상시각을 유지한다`() {
        listOf(4 to TransitLegMode.TRAIN, 5 to TransitLegMode.EXPRESS_BUS,
            6 to TransitLegMode.INTERCITY_BUS).forEach { (type, expected) ->
            val payload = objectMapper.readTree("""{"result":{"paths":[{
              "pathType":2,"pathSubType":4,"totalTime":90,
              "startDateTime":"202607291200","endDateTime":"202607291330",
              "rps":[{"trafficType":$type,"duration":90,
                "startDateTime":"202607291200","endDateTime":"202607291330",
                "startName":"서울남부","endName":"공주","lane":{"name":"시외 운행"}}]
            }]}}""")
            val leg = mapper.map(payload, request(), fetchedAt).single().legs.single()
            assertEquals(expected, leg.mode)
            assertTrue(leg.isRide)
            assertEquals(TransitLegTimingBasis.ROUTE_ESTIMATE, leg.timingBasis)
        }
    }

    @Test
    fun `명시 출구까지의 거리를 충족하지 못하는 끝 도보만 보완 대상으로 삼는다`() {
        val observed = requireNotNull(javaClass.getResourceAsStream("/eta/odsay-maas-walking-20261012.json"))
            .use { objectMapper.readTree(it) }.path("walks")
        val ride = objectMapper.readTree("""{
            "trafficType":1,"duration":48,"startID":411,"endID":230,
            "startDateTime":"202607291201","endDateTime":"202607291249",
            "startExitNo":"10","startExitY":37.656590053614906,"startExitX":127.06400007271506,
            "endExitNo":"2","endExitY":37.48392182495826,"endExitX":126.92989416822,
            "lane":{"name":"수도권 4호선","subwayCode":4,"subwayCityCode":1000}
        }""")
        val response = objectMapper.readTree("""{"result":{"paths":[{
            "pathType":2,"totalTime":50,"startDateTime":"202607291200","endDateTime":"202607291250"
        }]}}""")
        val path = response.path("result").path("paths").get(0) as com.fasterxml.jackson.databind.node.ObjectNode
        path.putArray("rps")
            .add(observed.first().deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
                .put("startDateTime", "202607291200").put("endDateTime", "202607291201"))
            .add(ride)
            .add(observed.last().deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>()
                .put("startDateTime", "202607291249").put("endDateTime", "202607291250"))
        val request = request().copy(originLat = 37.65636195, originLng = 127.06342739,
            destinationLat = 37.48426844, destinationLng = 126.92977778)
        val journey = mapper.map(response, request, fetchedAt).single()

        assertEquals(request.originLng, journey.entranceWalkEndpoints?.start?.lng)
        assertEquals(127.06400007271506, journey.entranceWalkEndpoints?.end?.lng)
        assertEquals(126.92989416822, journey.exitWalkEndpoints?.start?.lng)
        assertEquals(request.destinationLng, journey.exitWalkEndpoints?.end?.lng)
        assertNotNull(journey.exitWalkEndpoints?.originalEgressEndpoint)
        assertEquals(journey.legs.last().walkingGeometry?.pathEvidence?.steps?.last()?.coordinates?.last(),
            journey.exitWalkEndpoints?.originalEgressEndpoint)
        assertNull(journey.entranceWalkEndpoints?.originalEgressEndpoint)
        val alreadyAtDoor = mapper.map(response, request.copy(originLat = 37.656590053614906,
            originLng = 127.06400007271506), fetchedAt).single()
        assertNull(alreadyAtDoor.entranceWalkEndpoints)
        assertEquals("10", alreadyAtDoor.rideLegs.single().boardingStationExit?.number)
        assertEquals(journey.entranceWalkEndpoints?.end, alreadyAtDoor.rideLegs.single().boardingStationExit?.coordinate)
        assertEquals("2", alreadyAtDoor.rideLegs.single().alightingStationExit?.number)
        assertEquals(journey.exitWalkEndpoints?.start, alreadyAtDoor.rideLegs.single().alightingStationExit?.coordinate)
        // ODsay supplies these WGS84 coordinates independently of the optional exit number.
        (ride as com.fasterxml.jackson.databind.node.ObjectNode).remove("startExitNo")
        val unnamed = mapper.map(response, request, fetchedAt).single()
        assertNull(unnamed.rideLegs.single().boardingStationExit?.number)
        assertEquals(journey.rideLegs.single().boardingStationExit?.coordinate,
            unnamed.rideLegs.single().boardingStationExit?.coordinate)
        assertEquals(journey.entranceWalkEndpoints, unnamed.entranceWalkEndpoints)
        ride.put("startExitX", 0.0)
        assertNull(mapper.map(response, request, fetchedAt).single().rideLegs.single().boardingStationExit)
        // maasRP can end with the alighting station while still naming a numbered exit.
        (path.path("rps") as com.fasterxml.jackson.databind.node.ArrayNode).remove(2)
        path.put("totalTime", 49).put("endDateTime", "202607291249")
        val missingWalk = mapper.map(response, request, fetchedAt).single()
        assertEquals(journey.exitWalkEndpoints?.start, missingWalk.exitWalkEndpoints?.start)
        assertEquals(journey.exitWalkEndpoints?.end, missingWalk.exitWalkEndpoints?.end)
        assertNull(missingWalk.exitWalkEndpoints?.originalEgressEndpoint)

    }

    private fun request() = TransitJourneySearchRequest(
        originLat = 37.5547,
        originLng = 126.9726,
        destinationLat = 37.4979,
        destinationLng = 127.0276,
        departureAt = Instant.parse("2026-07-29T03:00:00Z"),
        maxTravelMinutes = 180,
    )
}

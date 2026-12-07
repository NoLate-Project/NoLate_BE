package com.noLate.admin

import org.springframework.web.client.RestClient

// Persist only these keys, never an actual URI. Several providers put credentials in the path.
enum class ProviderCall(val label: String, val endpoint: String? = null) {
    TMAP_CAR("TMAP 이동 시간 · 통합 집계"),
    TMAP_QUICK_SHARE("TMAP 빠른 공유 · 통합 집계"),
    TMAP_TRANSIT("TMAP 대중교통 경로", "POST /transit/routes"),
    GROQ("Groq 일정 분석·음성 교정", "POST /chat/completions"),
    TMAP_PREDICTION("TMAP 자동차 소요 시간 예측", "POST /tmap/routes/prediction"),
    TMAP_ROUTES("TMAP 자동차 경로", "POST /tmap/routes"),
    TMAP_WALK("TMAP 도보 경로", "POST /tmap/routes/pedestrian"),
    TMAP_PLACES("TMAP 장소 검색", "GET /tmap/pois"),
    KASI_LUNAR("한국천문연구원 음력", "GET /LrsrCldInfoService/getLunCalInfo"),
    KASI_HOLIDAY("한국천문연구원 공휴일", "GET /SpcdeInfoService/getRestDeInfo"),
    KAKAO_TOKEN("카카오 토큰 확인", "GET /v1/user/access_token_info"),
    KAKAO_PROFILE("카카오 계정 조회", "GET /v2/user/me"),
    NAVER_PROFILE("네이버 계정 조회", "GET /v1/nid/me"),
    NAVER_TOKEN("네이버 토큰 발급", "POST /oauth2/token"),
    NAVER_REVOKE("네이버 토큰 해지", "POST /oauth2.0/revoke"),
    APPLE_TOKEN("Apple 토큰 발급", "POST /auth/token"),
    APPLE_REVOKE("Apple 토큰 해지", "POST /auth/revoke"),
    SEOUL_POSITION("서울 지하철 열차 위치", "GET /{key}/json/realtimePosition/{range}/{line}"),
    SEOUL_ARRIVAL("서울 지하철 도착", "GET /{key}/json/realtimeStationArrival/{range}/{station}"),
    SEOUL_STATION("서울 지하철 역 검색", "GET /{key}/json/SearchInfoBySubwayNameService/{range}/{station}"),
    SEOUL_TIMETABLE("서울 지하철 시간표", "GET /{key}/json/SearchSTNTimeTableByIDService/{range}/{params}"),
    SEOUL_TRAIN("서울 열차 운행 정보", "GET /{key}/json/getTrainSch/{range}/{params}"),
    SEOUL_PATH("서울 지하철 최단 경로", "GET /getShtrmPath2"),
    SEOUL_COORDINATES("서울 지하철 역 좌표", "GET /cmm/cmm/fileDownload.do"),
    SEOUL_BUS_POSITION("서울 버스 위치", "GET /buspos/getBusPosByRouteSt"),
    SEOUL_BUS_STOPS("서울 버스 경유 정류소", "GET /busRouteInfo/getStaionByRoute"),
    SEOUL_BUS_PATH("서울 버스 노선 경로", "GET /busRouteInfo/getRoutePath"),
    SEOUL_BUS_ARRIVAL("서울 버스 노선별 도착", "GET /arrive/getArrInfoByRouteAll"),
    SEOUL_BUS_STOP_ID("서울 버스 정류소 번호 조회", "GET /stationinfo/getStationByUid"),
    SEOUL_BUS_STOP_NAME("서울 버스 정류소 이름 검색", "GET /stationinfo/getStationByName"),
    TAGO_STOPS("TAGO 버스 정류소 검색", "GET /BusSttnInfoInqireService/getSttnNoList"),
    TAGO_ARRIVALS("TAGO 버스 도착", "GET /ArvlInfoInqireService/getSttnAcctoArvlPrearngeInfoList"),
    TAGO_CITIES("TAGO 도시 코드", "GET /{service}/GetCtyCodeList"),
    TAGO_STATIONS("TAGO 철도역", "GET /TrainInfo/GetCtyAcctoTrainSttnList"),
    TAGO_EXPRESS_STOPS("TAGO 고속버스 터미널", "GET /ExpBusInfo/GetExpBusTrminlList"),
    TAGO_INTERCITY_STOPS("TAGO 시외버스 터미널", "GET /SuburbsBusInfo/GetSuberbsBusTrminlList"),
    TAGO_TRAIN("TAGO 열차 시간표", "GET /TrainInfo/GetStrtpntAlocFndTrainInfo"),
    TAGO_EXPRESS("TAGO 고속버스 시간표", "GET /ExpBusInfo/GetStrtpntAlocFndExpbusInfo"),
    TAGO_INTERCITY("TAGO 시외버스 시간표", "GET /SuburbsBusInfo/GetStrtpntAlocFndSuberbsBusInfo"),
    FCM_PUSH("Firebase 푸시 발송", "FirebaseMessaging.send"),
    FCM_ACTIVITY("Firebase 실시간 현황 발송", "FirebaseMessaging.send");

    fun operationFor(path: String): ProviderCall = when (this) {
        TMAP_CAR, TMAP_QUICK_SHARE -> match(path, TMAP_PREDICTION, TMAP_WALK, TMAP_ROUTES, TMAP_PLACES)
        KASI_LUNAR -> match(path, KASI_HOLIDAY)
        KAKAO_TOKEN -> match(path, KAKAO_PROFILE)
        NAVER_TOKEN -> match(path, NAVER_REVOKE)
        APPLE_TOKEN -> match(path, APPLE_REVOKE)
        SEOUL_TIMETABLE -> if ("/json/SearchInfoBySubwayNameService/" in path) SEOUL_STATION else this
        SEOUL_BUS_STOP_ID -> match(path, SEOUL_BUS_STOP_NAME)
        SEOUL_BUS_POSITION -> match(path, SEOUL_BUS_STOPS, SEOUL_BUS_PATH, SEOUL_BUS_ARRIVAL)
        TAGO_STOPS -> match(path, TAGO_ARRIVALS)
        TAGO_CITIES -> match(path, TAGO_STATIONS, TAGO_EXPRESS_STOPS, TAGO_INTERCITY_STOPS, TAGO_TRAIN, TAGO_EXPRESS, TAGO_INTERCITY)
        else -> this
    }

    private fun match(path: String, vararg options: ProviderCall): ProviderCall =
        options.firstOrNull { path.endsWith(requireNotNull(it.endpoint).substringAfter(' ')) } ?: this
}

internal fun RestClient.Builder.observeCalls(usage: ApiUsage?, operation: ProviderCall): RestClient.Builder =
    apply { if (usage != null) requestInterceptor(usage.outbound(operation)) }

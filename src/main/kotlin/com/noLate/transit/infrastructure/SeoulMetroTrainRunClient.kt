package com.noLate.transit.infrastructure

import com.noLate.admin.ApiUsage
import com.noLate.admin.ProviderCall
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.noLate.eta.domain.SeoulSubwayLine
import com.noLate.eta.domain.SeoulSubwayServiceDay
import com.noLate.eta.domain.TransitLegTimetable
import com.noLate.eta.domain.TransitServiceClass
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Duration

/** A single train's published stopping pattern for the selected service day. */
internal data class SeoulMetroTrainRun(
    val callsFromBoarding: List<SeoulMetroShortestPath.Station>,
    val alightingIndex: Int,
    val direction: Int,
)

internal class SeoulMetroTrainRunClient(
    private val key: String,
    baseUrl: String,
    allowInsecureHttp: Boolean,
    private val mapper: ObjectMapper,
    apiUsage: ApiUsage? = null,
) : AutoCloseable {
    private val origin = baseUrl.trimEnd('/')
    private val transport = SeoulSubwayTrainHttpTransport(acceptUtf8EncodingLabel = true, apiUsage = apiUsage, operation = ProviderCall.SEOUL_TRAIN)
    private data class Cached(val receivedAt: Instant, val run: SeoulMetroTrainRun)
    private val verifiedRuns = LinkedHashMap<Pair<TransitLegTimetable, String>, Cached>(16, 0.75f, true)

    init {
        validateTransitProviderEndpoint(TransitWireProvider.SEOUL_TIMETABLE, origin, true, allowInsecureHttp)
        require(key.isNotBlank() && key.length <= 256)
    }

    fun lookup(ride: TransitLegTimetable, week: String): SeoulMetroTrainRun? {
        if (ride.provider != "seoul-timetable" || ride.serviceClass != TransitServiceClass.LOCAL ||
            !ride.trainNumber.matches(Regex("[A-Za-z0-9]{1,16}"))) return null
        // Several screens may look up the same scheduled run after a new ETA evaluation.
        // Keep all dated service and endpoint fields, independent of when the ETA was fetched.
        val cacheKey = ride.copy(fetchedAt = Instant.EPOCH) to week
        val now = Instant.now()
        synchronized(verifiedRuns) {
            verifiedRuns[cacheKey]?.takeIf { now >= it.receivedAt && now < it.receivedAt.plus(CACHE_TTL) }
                ?.let { return it.run }
        }
        val direction = if (ride.line == SeoulSubwayLine.LINE_2) {
            if (ride.directionCode == "UP") "내선" else "외선"
        } else if (ride.directionCode == "UP") "상행" else "하행"
        val args = listOf(key, "json", "getTrainSch", "1", "200", "etrnYn", "N",
            direction, week, ride.line.displayName, ride.trainNumber)
        val path = args.joinToString("/") { URLEncoder.encode(it, StandardCharsets.UTF_8).replace("+", "%20") }
        val response = mapper.readTree(transport.fetch(URI.create("$origin/$path")))
        val result = parse(response, ride, week, direction) ?: return null
        synchronized(verifiedRuns) {
            verifiedRuns[cacheKey] = Cached(now, result)
            if (verifiedRuns.size > 128) verifiedRuns.remove(verifiedRuns.keys.first())
        }
        return result
    }

    override fun close() = transport.close()

    companion object {
        private val CACHE_TTL = Duration.ofMinutes(2)
        private data class Call(val station: SeoulMetroShortestPath.Station, val arrival: Instant?, val departure: Instant?)
        private val clockTime = Regex("(?:[01][0-9]|2[0-6]):[0-5][0-9]:[0-5][0-9]")

        private fun serviceTime(raw: String, date: LocalDate): Instant {
            require(clockTime.matches(raw))
            val (hour, minute, second) = raw.split(':').map(String::toInt)
            return date.atStartOfDay(SeoulSubwayServiceDay.zone).plusHours(hour.toLong())
                .plusMinutes(minute.toLong()).plusSeconds(second.toLong()).toInstant()
        }

        private fun JsonNode.text(key: String) = path(key).takeIf { it.isTextual }?.textValue()
        private fun JsonNode.requireText(key: String) = requireNotNull(text(key))

        /** getTrainSch can include retired versions of an otherwise identical train number. */
        fun parse(response: JsonNode, ride: TransitLegTimetable, week: String, direction: String): SeoulMetroTrainRun? {
            val data = response.path("response")
            val body = data.path("body")
            val rows = body.path("items").path("item")
            if (data.path("header").text("resultCode") != "00" || body.path("pageNo").asInt() != 1 ||
                !rows.isArray || rows.size() !in 2..200 || body.path("totalCount").asInt(-1) != rows.size()) return null
            val at = LocalDateTime.ofInstant(ride.boardingAt, SeoulSubwayServiceDay.zone)
            return runCatching {
                val active = rows.filter {
                    val start = LocalDateTime.parse(it.requireText("vldBgngDt"))
                    require(it.has("vldEndDt"))
                    val end = if (it["vldEndDt"].isNull) null else LocalDateTime.parse(it.requireText("vldEndDt"))
                    start <= at && (end == null || !LocalDateTime.ofInstant(ride.arrivalAt, SeoulSubwayServiceDay.zone).isAfter(end))
                }
                val first = active.first()
                val common = listOf("vldBgngDt", "vldEndDt", "dptreStnCd", "dptreStnNm", "arvlStnCd", "arvlStnNm", "brlnNm")
                require(first.requireText("arvlStnNm") == ride.terminalName)
                val calls = active.map { row ->
                    require(common.all { row.path(it) == first.path(it) } && row.text("trainno") == ride.trainNumber &&
                        row.text("wkndSe") == week && row.text("upbdnbSe") == direction &&
                        row.text("tmprTmtblYn") == "N" && row.text("etrnYn") == "N" &&
                        listOf("lineNm", "dptreLineNm", "arvlLineNm").all { row.text(it) == ride.line.displayName })
                    val code = row.requireText("stnCd")
                    val name = row.requireText("stnNm")
                    require(code.matches(Regex("[0-9]{4}")) && name.length in 1..80 && name == name.trim())
                    val a = row.text("trainArvlTm")?.let { serviceTime(it, ride.serviceDate) }
                    val d = row.text("trainDptreTm")?.let { serviceTime(it, ride.serviceDate) }
                    require((a != null || d != null) && (a == null || d == null || a <= d))
                    Call(SeoulMetroShortestPath.Station(code, ride.line.displayName, name), a, d)
                }.sortedBy { it.arrival ?: it.departure }
                require(calls.first().station.code == first.requireText("dptreStnCd") &&
                    calls.first().station.name == first.requireText("dptreStnNm") &&
                    calls.last().station.code == first.requireText("arvlStnCd") &&
                    calls.last().station.name == ride.terminalName &&
                    calls.zipWithNext().all { (a,b) -> a.departure != null && b.arrival != null && a.departure < b.arrival })
                val board = calls.indices.single { calls[it].station.code == ride.fromStationCode && calls[it].departure == ride.boardingAt }
                val end = calls.indices.single { calls[it].station.code == ride.toStationCode && calls[it].arrival == ride.arrivalAt }
                val remaining = calls.drop(board).map { it.station }
                require(end > board && remaining.size in 2..500 && remaining.distinctBy { it.code }.size == remaining.size)
                SeoulMetroTrainRun(remaining, end - board, if (ride.directionCode == "UP") 0 else 1)
            }.getOrNull()
        }
    }
}

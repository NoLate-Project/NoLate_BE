package com.noLate.transit.infrastructure

import com.noLate.transit.domain.SeoulBusRoutePathPoint
import com.noLate.transit.domain.SeoulBusRouteStop
import com.noLate.transit.domain.SeoulBusRideService
import com.noLate.transit.domain.TransitArrivalStatus
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Only fixed schema names and the response row ordinal, never provider values/URI/credentials. */
internal enum class SeoulBusCatalogField(val wireName: String) {
    ROUTE("busRouteId"), SEQUENCE("seq"), STATION("station"), SECTION("section"),
    ARS("arsId"), STATION_NO("stationNo"), NAME("stationNm"), DIRECTION("direction"),
    LONGITUDE("gpsX"), LATITUDE("gpsY"), SHAPE_ORDER("no"), UNKNOWN("UNKNOWN");

    companion object {
        fun schemaName(name: String) = entries.firstOrNull { it.wireName == name } ?: UNKNOWN
    }
}
internal enum class SeoulBusCatalogFieldIssue { ABSENT, EMPTY, DUPLICATE, NESTED, INVALID_NUMBER }
internal enum class SeoulBusCatalogNumberShape { NUMERIC_TOO_SHORT, NUMERIC_TOO_LONG, NON_NUMERIC }
internal class SeoulBusCatalogFieldException(
    val field: SeoulBusCatalogField, val rowOrdinal: Int, val issue: SeoulBusCatalogFieldIssue,
    val numberShape: SeoulBusCatalogNumberShape? = null,
) : IllegalArgumentException(if (issue == SeoulBusCatalogFieldIssue.EMPTY) "Missing Seoul catalog field" else "Invalid Seoul catalog field") {
    init { require(rowOrdinal in 1..20_000) { "Invalid catalog diagnostic ordinal" } }
}

/** Strict official getStaionByRoute/getRoutePath contract. No coordinate-system guessing. */
internal object SeoulBusRouteCatalogParser {
    const val MAX_RESPONSE_BYTES = 2_097_152
    private val id = Regex("[1-9][0-9]{8}")
    private val providerTime = Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?")
    private val seoul = ZoneId.of("Asia/Seoul")

    internal fun pairedArrivals(
        bytes: ByteArray, path: List<SeoulBusRouteStop>, receivedAt: Instant,
        onOutcome: (SeoulBusPairingOutcome) -> Unit = {},
    ): List<SeoulBusPairedArrival> {
        fun unavailable(reason: SeoulBusPairingOutcome): List<SeoulBusPairedArrival> {
            onOutcome(reason)
            return emptyList()
        }
        if (!isForwardBusPath(path)) return unavailable(SeoulBusPairingOutcome.INVALID_PATH)
        val board = path.first()
        val alight = path.last()
        val rows = rows(bytes, 999)
        val boardRow = rows.stopRow(board) ?: return unavailable(SeoulBusPairingOutcome.BOARDING_STOP_UNVERIFIED)
        val alightRow = rows.stopRow(alight) ?: return unavailable(SeoulBusPairingOutcome.ALIGHTING_STOP_UNVERIFIED)
        val updated = boardRow.sourceTime() ?: return unavailable(SeoulBusPairingOutcome.SOURCE_TIME_UNVERIFIED)
        val alightUpdated = alightRow.sourceTime() ?: return unavailable(SeoulBusPairingOutcome.SOURCE_TIME_UNVERIFIED)
        if (updated > receivedAt || alightUpdated > receivedAt) {
            return unavailable(SeoulBusPairingOutcome.SOURCE_TIME_UNVERIFIED)
        }
        if (updated != alightUpdated) {
            return unavailable(SeoulBusPairingOutcome.SOURCE_TIME_MISMATCH)
        }
        val boarding = boardRow.countdowns(board.sequence)
        val alighting = alightRow.countdowns(alight.sequence)
        if (boarding.isEmpty()) return unavailable(SeoulBusPairingOutcome.NO_BOARDING_PREDICTION)
        if (alighting.isEmpty()) return unavailable(SeoulBusPairingOutcome.NO_ALIGHTING_PREDICTION)
        if (boarding.keys.none(alighting::containsKey)) return unavailable(SeoulBusPairingOutcome.NO_COMMON_VEHICLE)
        val paired = boarding.mapNotNull { (vehicle, boardWait) ->
            val alightWait = alighting[vehicle]?.takeIf { it > boardWait } ?: return@mapNotNull null
            SeoulBusPairedArrival(updated.plusSeconds(boardWait), updated.plusSeconds(alightWait), updated, receivedAt,
                SeoulBusRideService.fromVehicle(board, alight, vehicle))
        }.sortedBy(SeoulBusPairedArrival::boardingAt)
        if (paired.isEmpty()) return unavailable(SeoulBusPairingOutcome.INVALID_TIME_ORDER)
        onOutcome(SeoulBusPairingOutcome.PAIRED)
        return paired
    }

    internal fun alightingForecast(
        bytes: ByteArray, stop: SeoulBusRouteStop, service: SeoulBusRideService, receivedAt: Instant,
    ): List<SeoulBusAlightingForecast> {
        if (stop.routeId != service.routeId || stop.direction != service.direction ||
            !service.alighting.matches(stop)) return emptyList()
        val row = rows(bytes, 999).stopRow(stop) ?: return emptyList()
        val updated = row.sourceTime()?.takeUnless { it > receivedAt } ?: return emptyList()
        val selectedSlot = (1..2).singleOrNull { service.matchesVehicle(row.field("vehId$it", optional = true)) }
            ?: return emptyList()
        val reading = row.stopTiming(stop.sequence, selectedSlot)
        if (reading.stopStatus == TransitArrivalStatus.ARRIVED) {
            return listOf(SeoulBusAlightingForecast(updated, updated, receivedAt, reportedAtStop = true))
        }
        val seconds = reading.waitSeconds ?: return emptyList()
        return listOf(SeoulBusAlightingForecast(updated.plusSeconds(seconds.toLong()), updated, receivedAt))
    }

    private fun List<CatalogRow>.stopRow(stop: SeoulBusRouteStop): CatalogRow? = singleOrNull {
        it.field("busRouteId") == stop.routeId && it.field("staOrd").toIntOrNull() == stop.sequence
    }?.takeIf { it.field("stId") == stop.stationId && it.field("arsId") == stop.arsId }

    internal fun isForwardBusPath(path: List<SeoulBusRouteStop>): Boolean {
        if (path.size < 2) return false
        val board = path.first()
        val alight = path.last()
        return board.direction.isNotBlank() &&
            board.arsId != null && alight.arsId != null && board.arsId != alight.arsId &&
            !board.publicStopNumberInvalid && !alight.publicStopNumberInvalid &&
            path.all { it.routeId == board.routeId && it.direction == board.direction } &&
            path.distinctBy(SeoulBusRouteStop::stationId).size == path.size &&
            path.zipWithNext().all { (previous, next) -> previous.sequence + 1 == next.sequence }
    }

    private fun CatalogRow.sourceTime(): Instant? = field("mkTm", optional = true)
        .takeIf(providerTime::matches)?.let {
            runCatching { LocalDateTime.parse(it.replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME) }
                .getOrNull()?.atZone(seoul)?.toInstant()
        }

    private fun CatalogRow.stopTiming(requestedOrder: Int, slot: Int) = readSeoulBusStopTiming(
        requestedOrder,
        field("sectOrd$slot", optional = true).toIntOrNull(),
        field("isArrive$slot", optional = true),
        field("traTime$slot", optional = true),
        field("arrmsg$slot", optional = true),
    )

    private fun CatalogRow.countdowns(requestedOrder: Int): Map<String, Long> {
        val vehicles = mutableSetOf<String>()
        val result = mutableMapOf<String, Long>()
        for (slot in 1..2) {
            val vehicle = field("vehId$slot", optional = true).takeIf(id::matches) ?: continue
            if (!vehicles.add(vehicle)) return emptyMap()
            val seconds = stopTiming(requestedOrder, slot).waitSeconds ?: continue
            result[vehicle] = seconds.toLong()
        }
        return result
    }

    fun stops(bytes: ByteArray, routeId: String, retainInvalidPublicNumbers: Boolean = false): List<SeoulBusRouteStop> {
        require(id.matches(routeId)) { "Invalid Seoul route identifier" }
        val result = rows(bytes, 999).map { row ->
            require(row.field("busRouteId") == routeId) { "Seoul route mismatch" }
            val sequence = row.field("seq").toIntOrNull()?.takeIf { it in 1..999 }
                ?: throw IllegalArgumentException("Invalid Seoul stop sequence")
            val station = row.field("station").also { require(id.matches(it)) { "Invalid Seoul station identifier" } }
            val section = row.field("section").let {
                if (it == "0") null else it.also { value ->
                    require(value.matches(Regex("[1-9][0-9]{8,9}"))) { "Invalid Seoul section identifier" }
                }
            }
            var invalidNumber = false
            fun number(name: String): String? = try { row.publicStopNumber(name) }
                catch (failure: SeoulBusCatalogFieldException) {
                    if (!retainInvalidPublicNumbers || failure.issue != SeoulBusCatalogFieldIssue.INVALID_NUMBER) throw failure
                    invalidNumber = true
                    null // Explicit diagnostic-only invalidity, not an inferred station number.
                }
            val ars = number("arsId")
            val stationNo = number("stationNo")
            require(ars == null || stationNo == null || stationNo == ars) { "Conflicting Seoul stop numbers" }
            SeoulBusRouteStop(routeId, sequence, station, if (invalidNumber) null else ars ?: stationNo,
                row.label("stationNm"), row.label("direction"), section,
                row.coordinate("gpsY", 33.0..39.5), row.coordinate("gpsX", 124.0..132.0), invalidNumber)
        }
        require(result.zipWithNext().all { (a, b) -> b.sequence == a.sequence + 1 }) { "Ambiguous Seoul stop sequence" }
        return result
    }

    fun path(bytes: ByteArray): List<SeoulBusRoutePathPoint> {
        val result = rows(bytes, 20_000).map { row ->
            val order = row.field("no").toIntOrNull()?.takeIf { it in 0..100_000 }
                ?: throw IllegalArgumentException("Invalid Seoul shape order")
            SeoulBusRoutePathPoint(order, row.coordinate("gpsY", 33.0..39.5), row.coordinate("gpsX", 124.0..132.0))
        }
        require(result.isEmpty() || result.size >= 2) { "Incomplete Seoul route shape" }
        require(result.zipWithNext().all { (a, b) -> b.order == a.order + 1 }) { "Ambiguous Seoul shape sequence" }
        return result
    }

    private fun rows(bytes: ByteArray, limit: Int): List<CatalogRow> {
        require(bytes.size <= MAX_RESPONSE_BYTES) { "Seoul catalog response too large" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder().apply {
            setErrorHandler(object : DefaultHandler() {
                override fun error(e: SAXParseException) { throw e }
                override fun fatalError(e: SAXParseException) { throw e }
            })
        }
        val doc = try { builder.parse(ByteArrayInputStream(bytes)) }
        catch (_: SAXException) { throw IllegalArgumentException("Invalid Seoul catalog XML") }
        val root = doc.documentElement
        val headers = root.getElementsByTagName("msgHeader")
        val bodies = root.getElementsByTagName("msgBody")
        require(root.tagName == "ServiceResult" && headers.length == 1 && bodies.length == 1 &&
            headers.item(0).parentNode == root && bodies.item(0).parentNode == root) { "Invalid Seoul catalog envelope" }
        val codes = root.getElementsByTagName("headerCd")
        val code = if (codes.length == 1 && codes.item(0).parentNode == headers.item(0)) codes.item(0).textContent.trim() else null
        if (code != "0") throw TransitProviderApplicationException(TransitWireProvider.SEOUL_BUS, code)
        val rows = root.getElementsByTagName("itemList")
        require(rows.length <= limit) { "Too many Seoul catalog rows" }
        return (0 until rows.length).map { index ->
            val row = rows.item(index)
            require(row.parentNode == bodies.item(0) && row is Element) { "Invalid Seoul catalog row envelope" }
            CatalogRow(row as Element, index + 1)
        }
    }

    private class CatalogRow(val element: Element, val ordinal: Int) {
        fun field(name: String, optional: Boolean = false): String {
            fun reject(issue: SeoulBusCatalogFieldIssue): Nothing =
                throw SeoulBusCatalogFieldException(SeoulBusCatalogField.schemaName(name), ordinal, issue)
            val nodes = element.getElementsByTagName(name)
            if (nodes.length == 0) {
                if (optional) return ""
                reject(SeoulBusCatalogFieldIssue.ABSENT)
            }
            if (nodes.length != 1) reject(SeoulBusCatalogFieldIssue.DUPLICATE)
            val node = nodes.item(0)
            if (node.parentNode != element || (0 until node.childNodes.length).any { node.childNodes.item(it) is Element }) {
                reject(SeoulBusCatalogFieldIssue.NESTED)
            }
            // Official optional arsId may be represented by an absent element or an empty tag.
            // Both use the stationNo fallback; duplicate/nested tags remain rejected above.
            return node.textContent.trim().also { if (it.isEmpty() && !optional) reject(SeoulBusCatalogFieldIssue.EMPTY) }
        }
        fun label(name: String) = field(name).also {
            require(it.length <= 128 && it.none(Char::isISOControl)) { "Invalid Seoul catalog label" }
        }
        fun publicStopNumber(name: String): String? {
            val value = field(name, optional = true)
            if (value.isEmpty() || value == "0" || value == "00000") return null
            if (!value.matches(Regex("[0-9]{5}"))) {
                val shape = if (value.any { it !in '0'..'9' }) SeoulBusCatalogNumberShape.NON_NUMERIC
                    else if (value.length < 5) SeoulBusCatalogNumberShape.NUMERIC_TOO_SHORT else SeoulBusCatalogNumberShape.NUMERIC_TOO_LONG
                throw SeoulBusCatalogFieldException(SeoulBusCatalogField.schemaName(name), ordinal,
                    SeoulBusCatalogFieldIssue.INVALID_NUMBER, shape)
            }
            return value
        }
        fun coordinate(name: String, bounds: ClosedFloatingPointRange<Double>) =
            field(name).toDoubleOrNull()?.takeIf { it.isFinite() && it in bounds }
                ?: throw IllegalArgumentException("Invalid Seoul WGS84 coordinate")
    }
}

internal data class SeoulBusPairedArrival(
    val boardingAt: Instant, val alightingAt: Instant, val sourceUpdatedAt: Instant, val receivedAt: Instant,
    val service: SeoulBusRideService? = null,
)

internal data class SeoulBusAlightingForecast(
    val alightingAt: Instant, val sourceUpdatedAt: Instant, val receivedAt: Instant, val reportedAtStop: Boolean = false,
)

internal enum class SeoulBusPairingOutcome {
    INVALID_PATH, BOARDING_STOP_UNVERIFIED, ALIGHTING_STOP_UNVERIFIED, SOURCE_TIME_UNVERIFIED, SOURCE_TIME_MISMATCH,
    NO_BOARDING_PREDICTION, NO_ALIGHTING_PREDICTION, NO_COMMON_VEHICLE, INVALID_TIME_ORDER, PAIRED,
}

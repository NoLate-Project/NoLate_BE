package com.noLate.journey.application

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.transit.infrastructure.SeoulMetroShortestPath
import com.noLate.transit.infrastructure.SeoulMetroShortestPathClient
import com.noLate.transit.infrastructure.SeoulMetroStationCoordinateCatalog
import com.noLate.transit.infrastructure.SeoulMetroTrainRun
import com.noLate.transit.domain.SeoulSubwayObservationLine
import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** Narrow on-demand alternative to a reviewed static catalog. Only a complete saved segment
 * and terminal-bound official path can yield a train pattern. Fresh train rows are checked
 * against each official code/name at match time, never against a sparse arrivals feed. The
 * cache is route-fingerprint scoped and short-lived; no IDs are written to the database. */
internal class LiveOfficialSubwayServicePatternCatalog @JvmOverloads constructor(
    private val path: (SeoulMetroShortestPathClient.Query) -> SeoulMetroShortestPath,
    private val coordinates: () -> SeoulMetroStationCoordinateCatalog,
    private val clock: Clock = Clock.systemUTC(),
    private val timetableRun: ((JourneyRouteSnapshot, Int, java.time.Instant) -> SeoulMetroTrainRun?)? = null,
) : SavedSubwayServicePatternCatalog {
    private data class Key(val routeFingerprint: String, val legIndex: Int)
    private data class Entry(val at: java.time.Instant, val pattern: JourneySubwayTrainStationMatcher.Pattern)
    private val cache = ConcurrentHashMap<Key, Entry>()
    private val mapper = jacksonObjectMapper()

    /** A train serving the saved stops may prove their order for GPS guidance. The live
     * train matcher keeps its own catalog and never receives this admission-only candidate. */
    fun forDeviceAdmission(officialRun: (JourneyRouteSnapshot, Int, java.time.Instant) -> SeoulMetroTrainRun?) =
        LiveOfficialSubwayServicePatternCatalog(path, coordinates, clock) { route, index, now ->
            timetableRun?.invoke(route, index, now) ?: officialRun(route, index, now)
        }

    override fun resolve(route: JourneyRouteSnapshot, legIndex: Int): JourneySubwayTrainStationMatcher.Pattern? =
        resolveAll(route, legIndex).singleOrNull()

    override fun resolveAll(route: JourneyRouteSnapshot, legIndex: Int): List<JourneySubwayTrainStationMatcher.Pattern> {
        val raw = JourneySubwaySavedLegEvidence.resolve(route, legIndex).evidence ?: return emptyList()
        val key = Key(route.fingerprint, legIndex)
        val now = clock.instant()
        cache[key]?.takeIf { now >= it.at && now < it.at.plus(CACHE_TTL) }?.let { return listOf(it.pattern) }
        val leg = try { mapper.readTree(route.legsJson).path(legIndex) }
            catch (_: Exception) { return emptyList() }
        val start = leg.path("startName").takeIf { it.isTextual }?.asText() ?: return emptyList()
        val end = leg.path("endName").takeIf { it.isTextual }?.asText() ?: return emptyList()
        val line = SavedSubwayOfficialPathComparison.canonicalLine(raw.routingLine,
            leg.path("lineName").takeIf { it.isTextual }?.asText())
        if (start == end || line == null)
            return emptyList()
        // The path endpoint can return no paths overnight. Noon is used only to obtain
        // today's service topology; current train position/freshness is never time-shifted.
        val atSeoul = LocalDateTime.ofInstant(now, ZoneId.of("Asia/Seoul")).toLocalDate().atTime(12, 0)
        val segment = try { path(SeoulMetroShortestPathClient.Query(start, end, atSeoul)) }
            catch (error: Exception) {
                if (timetableRun == null) throw error
                return listOfNotNull(fromTimetableRun(route, legIndex, raw, now))
            }
        if (SavedSubwayOfficialPathComparison.compare(route, legIndex, segment) == null) return emptyList()
        val savedCalls = listOf(segment.sections.first().departure) + segment.sections.map { it.arrival }
        if (savedCalls.size != raw.stations.size) return emptyList()
        val stationCoordinates = coordinates()
        if (!savedCalls.zip(raw.stations).all { (official, saved) ->
                stationCoordinates.corroborates(official, saved.latitude, saved.longitude)
            }) return emptyList()
        val terminal = segment.sections.map { it.terminalCode }.distinct().singleOrNull() ?: return emptyList()
        val full = try { path(SeoulMetroShortestPathClient.Query(segment.sections.first().departure.code,
            terminal, atSeoul, SeoulMetroShortestPathClient.StationValueType.CODE)) }
            catch (error: Exception) {
                if (timetableRun == null) throw error
                return listOfNotNull(fromTimetableRun(route, legIndex, raw, now))
            }
        val pattern = OfficialSubwaySavedLegPattern.resolve(route, legIndex, segment, full)
        if (pattern == null) {
            // On Seoul Line 2 the shortest path to the terminus can go around the ring in
            // the opposite direction. Resolve the scheduled train that actually serves the saved stops.
            if (line != "2호선" || full.reportedTransferCount != 0 ||
                full.sections.firstOrNull()?.departure != segment.sections.first().departure ||
                full.sections.lastOrNull()?.arrival?.code != terminal) return emptyList()
            val direction = segment.sections.map { it.direction }.distinct().singleOrNull()
            val opposite = when (direction) {
                "내선" -> "외선"
                "외선" -> "내선"
                else -> return emptyList()
            }
            if (full.sections.any { it.direction != opposite || it.departure.line != line ||
                    it.arrival.line != line || it.transfer != "N" || it.express != "N" }) return emptyList()
            val officialDirection = if (direction == "내선") 0 else 1
            val scheduled = fromTimetableRun(route, legIndex, raw, now)
            return listOfNotNull(scheduled?.takeIf { it.direction == officialDirection && it.terminalStationId == terminal })
        }
        if (cache.size >= 128) cache.clear()
        cache[key] = Entry(clock.instant(), pattern)
        return listOf(pattern)
    }

    private fun fromTimetableRun(route: JourneyRouteSnapshot, legIndex: Int, raw: JourneySubwaySavedLegEvidence.Evidence,
        now: java.time.Instant): JourneySubwayTrainStationMatcher.Pattern? {
        val run = timetableRun?.invoke(route, legIndex, now) ?: return null
        val calls = run.callsFromBoarding
        val segment = calls.take(run.alightingIndex + 1)
        val compared = SavedSubwayOfficialPathComparison.compareCalls(route, legIndex, segment) ?: return null
        val line = SeoulSubwayObservationLine.entries.singleOrNull { it.requestName == compared.line } ?: return null
        val reference = coordinates()
        if (!segment.zip(raw.stations).all { (station, saved) ->
            reference.corroborates(station, saved.latitude, saved.longitude)
        }) return null
        return JourneySubwayTrainStationMatcher.Pattern(line, run.direction, calls.last().code, 0, calls.map { it.code },
            0, run.alightingIndex, calls.map { it.name })
    }

    companion object { private val CACHE_TTL = Duration.ofMinutes(2) }
}

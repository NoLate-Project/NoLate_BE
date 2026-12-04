package com.noLate.transit.infrastructure

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.noLate.eta.domain.SeoulSubwayLine
import com.noLate.eta.domain.TransitLegTimetable
import com.noLate.eta.domain.TransitServiceClass
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SeoulMetroTrainRunClientTest {
    private val mapper = jacksonObjectMapper()
    private val ride = TransitLegTimetable("seoul-timetable", SeoulSubwayLine.LINE_2, LocalDate.parse("2026-12-01"),
        "2502", "UP", TransitServiceClass.LOCAL, "0226", "0230", "성수",
        Instant.parse("2026-12-01T14:46:30Z"), Instant.parse("2026-12-01T14:54:00Z"),
        Instant.parse("2026-12-01T13:46:33Z"))

    private fun stop(code: String, name: String, arrival: String?, departure: String?) =
        mapper.createObjectNode().put("stnCd", code).put("stnNm", name)
            .put("trainArvlTm", arrival).put("trainDptreTm", departure)
            .put("dptreStnCd", "0211").put("arvlStnCd", "0211")
            .put("dptreStnNm", "성수").put("arvlStnNm", "성수")
            .put("lineNm", "2호선").put("dptreLineNm", "2호선").put("arvlLineNm", "2호선")
            .put("trainno", "2502").put("wkndSe", "평일").put("upbdnbSe", "내선")
            .put("tmprTmtblYn", "N").put("etrnYn", "N")
            .put("vldBgngDt", "2025-01-01T03:00:00").putNull("vldEndDt")

    private fun response(change: (MutableList<ObjectNode>) -> Unit = {}): ObjectNode {
        val calls = mutableListOf(stop("0211", "성수", null, "23:14:00"),
            stop("0226", "사당", "23:45:30", "23:46:30"),
            stop("0230", "신림", "23:54:00", "23:54:30"),
            stop("0211", "성수", "24:43:00", null))
        change(calls)
        return mapper.createObjectNode().apply {
            putObject("response").apply {
                putObject("header").put("resultCode", "00")
                putObject("body").apply {
                    put("pageNo", 1).put("totalCount", calls.size)
                    putObject("items").putArray("item").addAll(calls)
                }
            }
        }
    }

    @Test fun `selects valid run from unordered records and retains midnight terminal after a loop`() {
        val data = response { calls ->
            calls.addAll(calls.map { it.deepCopy().put("vldEndDt", "2026-11-30T23:59:59") })
            calls.reverse()
        }
        val result = assertNotNull(SeoulMetroTrainRunClient.parse(data, ride, "평일", "내선"))
        assertEquals(listOf("0226", "0230", "0211"), result.callsFromBoarding.map { it.code })
        assertEquals(1, result.alightingIndex)
        assertEquals(0, result.direction)
    }

    @Test fun `rejects partial duplicate contradictory or unmatched train runs`() {
        val mutations = listOf<(MutableList<ObjectNode>) -> Unit>(
            { it.add(it[1].deepCopy()) }, { it[1].put("vldBgngDt", "2026-11-01T05:00:00") },
            { it[1].put("vldEndDt", "2026-12-01T23:50:00") }, { it[1].put("trainno", "2503") },
            { it[1].put("upbdnbSe", "외선") }, { it[1].put("wkndSe", "주말") },
            { it[1].put("etrnYn", "Y") }, { it[1].put("tmprTmtblYn", "Y") },
            { it[2].put("trainArvlTm", "23:53:59") }, { it[2].put("stnCd", "0229") },
            { it[2].put("lineNm", "4호선") }, { it.removeAt(it.lastIndex) },
        )
        mutations.forEachIndexed { index, change ->
            assertNull(SeoulMetroTrainRunClient.parse(response(change), ride, "평일", "내선"), "case $index")
        }
        val partial = response()
        (partial.path("response").path("body") as ObjectNode).put("totalCount", 5)
        assertNull(SeoulMetroTrainRunClient.parse(partial, ride, "평일", "내선"))
    }
}

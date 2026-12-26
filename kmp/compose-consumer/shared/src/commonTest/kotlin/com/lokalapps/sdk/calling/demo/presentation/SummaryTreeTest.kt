package com.lokalapps.sdk.calling.demo.presentation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SummaryTreeTest {
    private val json = Json.parseToJsonElement(
        """{"call_id":"call-1","provider":"stream","direction":"OUTGOING","connected":true,"duration_seconds":99,
        "time_to_connect_millis":5186,"ring_millis":3000,"error":null,"reconnect_count":1,
        "quality":{"local_talk_millis":18200,"downlink_loss_percent":{"average":2,"worst":14,"latest":0},"receive_kbps":null,"notes":["SPEECH_BY_SERVER"]},
        "provider_stats":{"jitter_millis":7.123456,"relayed":false},
        "timeline":{"events":[{"at_millis":458,"type":"RINGING","audio_route":null,"value":null},{"at_millis":75700,"type":"NO_AUDIO_ARRIVING","audio_route":null,"value":null}],
        "samples":[{"at_millis":5000,"round_trip_millis":50}],"sample_interval_millis":5000}}""",
    ).jsonObject

    @Test fun theFieldsViewPutsTheMainFieldsFirstUnderTheirKotlinNames() {
        val lines = summaryLines(json, fields = true, open = emptySet())
        assertEquals(
            listOf("callId", "provider", "direction", "durationSeconds", "timeToConnectMillis", "reconnectCount", "error", "2 more fields", "quality", "providerStats", "timeline"),
            lines.map { it.key },
        )
        val byKey = lines.associateBy { it.key }
        assertEquals("call-1", byKey.getValue("callId").value)
        assertEquals(ValueTone.FAIR, byKey.getValue("reconnectCount").tone)
        assertTrue(byKey.getValue("error").absent); assertEquals("none", byKey.getValue("error").value)
        // A closed group says what it holds.
        assertEquals("4 fields", byKey.getValue("quality").hint); assertEquals("2 keys", byKey.getValue("providerStats").hint)
        assertEquals("2 events · 1 unusual · 1 sample", byKey.getValue("timeline").hint); assertEquals(ValueTone.FAIR, byKey.getValue("timeline").tone)
    }

    @Test fun anOpenGroupShowsItsLinesWithAMeasureOnOneLineAndANullInWords() {
        val lines = summaryLines(json, fields = true, open = setOf("more", "quality", "provider_stats", "timeline", "timeline/events")).associateBy { it.path }
        assertEquals("connected", lines.getValue("connected").key); assertEquals(1, lines.getValue("connected").depth)
        val loss = lines.getValue("quality/downlink_loss_percent")
        assertEquals("downlinkLossPercent", loss.key); assertEquals("avg 2 · worst 14 · latest 0", loss.value); assertEquals(ValueTone.BAD, loss.tone)
        assertEquals("not measured", lines.getValue("quality/receive_kbps").value)
        // The provider's own keys stay as the provider wrote them.
        assertEquals("jitter_millis", lines.getValue("provider_stats/jitter_millis").key); assertEquals("7.12", lines.getValue("provider_stats/jitter_millis").value)
        val unusual = lines.getValue("timeline/events/[1]")
        assertEquals("NO_AUDIO_ARRIVING · 75.7 s", unusual.hint); assertEquals(ValueTone.BAD, unusual.tone)
        assertNull(lines["timeline/events/[1]/type"])
    }

    @Test fun theJsonViewKeepsTheKeysAndValuesAsAnAppSendsThem() {
        val closed = summaryLines(json, fields = false, open = emptySet())
        assertEquals("\"call_id\"", closed.first().key); assertEquals("\"call-1\"", closed.first().value)
        assertEquals("null", closed.single { it.path == "error" }.value)
        assertEquals("{ … }", closed.single { it.path == "quality" }.value)
        val open = summaryLines(json, fields = false, open = setOf("quality", "quality/downlink_loss_percent", "quality/notes"))
        // A measure stays an object, and each open group has its closing line.
        assertEquals("14", open.single { it.path == "quality/downlink_loss_percent/worst" }.value)
        assertEquals(ValueTone.BAD, open.single { it.path == "quality/downlink_loss_percent/worst" }.tone)
        assertTrue(open.single { it.path == "quality/notes" }.array)
        assertEquals(listOf("}", "]", "}"), open.filter { it.plain }.map { it.key })
    }

    @Test fun aLongListShowsItsFirstLinesAndSaysHowManyWereLeftOut() {
        val long = Json.parseToJsonElement("""{"timeline":{"samples":[${(0 until 100).joinToString(",") { """{"at_millis":${it * 5000}}""" }}]}}""").jsonObject
        val lines = summaryLines(long, fields = true, open = setOf("timeline", "timeline/samples"))
        assertEquals(60, lines.count { it.path.startsWith("timeline/samples/[") })
        assertEquals("40 more. Copy gives all.", lines.last().key)
    }
}

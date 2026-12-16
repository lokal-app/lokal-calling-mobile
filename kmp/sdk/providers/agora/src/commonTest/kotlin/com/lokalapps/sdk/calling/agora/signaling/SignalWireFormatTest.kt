package com.lokalapps.sdk.calling.agora.signaling

import com.lokalapps.sdk.calling.CallEndReason
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** Literal messages as they travel between phones. Installed apps depend on these exact bytes. */
class SignalWireFormatTest {
    private val protocol = CallProtocol()

    @Test fun anInvitationIsSentWithTheseExactFields() {
        val invite = Signal("c1", SignalAction.INVITE, "first", 31_000, metadata = buildJsonObject { put("caller_name", "Asha") })
        assertEquals("""{"call_id":"c1","action":"invite","channel_name":"first","expires_at":31000,"metadata":{"caller_name":"Asha"}}""", protocol.encode(invite))
    }

    @Test fun anEndCarriesItsReasonByName() {
        val end = Signal("c1", SignalAction.END, "first", 31_000, endReason = CallEndReason.LOCAL_HANGUP.name)
        assertEquals("""{"call_id":"c1","action":"end","channel_name":"first","expires_at":31000,"end_reason":"LOCAL_HANGUP"}""", protocol.encode(end))
    }

    @Test fun everyActionHasItsLowercaseWireName() {
        val names = SignalAction.entries.map { protocol.encode(Signal("c1", it, "first", 31_000)).substringAfter("\"action\":\"").substringBefore('"') }
        assertEquals(listOf("invite", "accept", "reject", "busy", "end", "ringing", "hold", "resume", "check"), names)
    }

    @Test fun aMessageWithUnknownFieldsIsStillRead() {
        val signal = assertNotNull(protocol.decode("""{"call_id":"c1","action":"accept","channel_name":"first","expires_at":31000,"version":1,"addedLater":true}"""))
        assertEquals(Signal("c1", SignalAction.ACCEPT, "first", 31_000), signal)
    }

    @Test fun unknownActionsUnsupportedVersionsAndMissingCallIdsAreIgnored() {
        assertNull(protocol.decode("""{"call_id":"c1","action":"transfer","channel_name":"first","expires_at":31000}"""))
        assertNull(protocol.decode("""{"call_id":"c1","action":"invite","channel_name":"first","expires_at":31000,"version":2}"""))
        assertNull(protocol.decode("""{"call_id":"","action":"invite","channel_name":"first","expires_at":31000}"""))
    }

    @Test fun publishIdsJoinTheCallIdAndTheLowercaseAction() {
        assertEquals("c1:invite", PublishMessageId.of("c1", SignalAction.INVITE))
        assertEquals("c1:accept", PublishMessageId.of("c1", SignalAction.ACCEPT))
        // A backend call ID may contain ':' itself, so IDs are compared whole.
        assertTrue(PublishMessageId.matches("room:7:invite", "room:7", SignalAction.INVITE))
        assertFalse(PublishMessageId.matches("room:7:invite", "room", SignalAction.INVITE))
        assertFalse(PublishMessageId.matches("room:7:invite", "room:7", SignalAction.ACCEPT))
    }
}

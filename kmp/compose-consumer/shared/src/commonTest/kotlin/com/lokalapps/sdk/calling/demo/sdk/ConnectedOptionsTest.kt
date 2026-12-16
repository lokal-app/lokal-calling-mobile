package com.lokalapps.sdk.calling.demo.sdk

import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.ConnectionState
import com.lokalapps.sdk.calling.PeerStatus
import kotlinx.serialization.json.*
import kotlin.test.*

/** The ring push expires with the invitation of the connection that is up now. */
class ConnectedOptionsTest {
    private fun data(timeout: Long?) = buildJsonObject {
        putJsonObject("settings") { timeout?.let { put("incoming_call_ring_timeout_millis", it) } }
        putJsonArray("providers") { addJsonObject { put("provider", "agora"); putJsonObject("provider_data") { put("user_id", "1001") } } }
    }
    private val options = ConnectedOptions()

    @Test fun theDefaultBeforeAnythingConnects() {
        assertEquals(30_000, options.invitationTimeoutMillis)
        options.appConnecting(); options.appConnected(data(null), accepted = true)
        assertEquals(30_000, options.invitationTimeoutMillis)
    }

    @Test fun anAcceptedAppConnectSetsIt() {
        options.appConnecting(); options.appConnected(data(60_000), accepted = true)
        assertEquals(60_000, options.invitationTimeoutMillis)
    }

    @Test fun aRejectedReconnectKeepsTheConnectedOne() {
        options.appConnecting(); options.appConnected(data(60_000), accepted = true)
        options.appConnecting(); options.appConnected(data(45_000), accepted = false)
        assertEquals(60_000, options.invitationTimeoutMillis)
    }

    @Test fun anAutomaticReconnectCountsOnceConnected() {
        options.appConnecting(); options.appConnected(data(30_000), accepted = true)
        // The document was edited to 60 s; the SDK reconnects by itself with it.
        options.connectionChanged(ConnectionState.DISCONNECTED)
        options.handedOver(data(60_000))
        options.connectionChanged(ConnectionState.CONNECTING)
        assertEquals(30_000, options.invitationTimeoutMillis)
        options.connectionChanged(ConnectionState.CONNECTED)
        assertEquals(60_000, options.invitationTimeoutMillis)
    }

    @Test fun anAutomaticHandoverThatNeverConnectsChangesNothing() {
        options.appConnecting(); options.appConnected(data(30_000), accepted = true)
        options.handedOver(data(60_000))
        options.connectionChanged(ConnectionState.DISCONNECTED)
        assertEquals(30_000, options.invitationTimeoutMillis)
    }

    @Test fun theAppsOwnConnectWinsOverEarlierAutomaticData() {
        for (connectedFirst in listOf(true, false)) {
            val options = ConnectedOptions()
            options.handedOver(data(60_000))
            options.appConnecting()
            // CONNECTED and the Accepted result can come in either order.
            if (connectedFirst) options.connectionChanged(ConnectionState.CONNECTED)
            options.appConnected(data(45_000), accepted = true)
            if (!connectedFirst) options.connectionChanged(ConnectionState.CONNECTED)
            assertEquals(45_000, options.invitationTimeoutMillis, "connectedFirst=$connectedFirst")
        }
    }

    @Test fun automaticDataFromBeforeADisconnectIsNotAdopted() {
        options.handedOver(data(60_000))
        options.cleared()
        // A later app connect brings the connection up.
        options.appConnecting()
        options.connectionChanged(ConnectionState.CONNECTED)
        options.appConnected(data(45_000), accepted = true)
        assertEquals(45_000, options.invitationTimeoutMillis)
    }

    @Test fun rawCallStateShowsThePeerAndWhenItConnected() {
        val json = CallState(CallStatus.Ongoing(CallPhase.RECONNECTING), connectedAtMillis = 1_000, peer = PeerStatus.RECONNECTING).toJson()
        assertEquals(JsonPrimitive("RECONNECTING"), json["peer"])
        assertEquals(JsonPrimitive(1_000L), json["connected_at_millis"])
    }
}

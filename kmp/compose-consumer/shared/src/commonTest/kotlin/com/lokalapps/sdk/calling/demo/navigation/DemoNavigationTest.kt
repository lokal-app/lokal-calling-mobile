package com.lokalapps.sdk.calling.demo.navigation

import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.sdk.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.ProviderConnection
import kotlin.test.*

class DemoNavigationTest {
    private val callId = "navigation-call"

    @Test fun rootBackExitsAndCredentialsBackReturnsToUserSelection() {
        assertEquals(BackAction.EXIT, backRequest(DemoRoute.USERS, CallState()).action)
        assertEquals(BackAction.USERS, backRequest(DemoRoute.CREDENTIALS, CallState()).action)
    }
    @Test fun connectionBackCancelsAndConnectedBackRequiresConfirmation() {
        val connecting = backRequest(DemoRoute.CONNECTING, CallState(), ProviderConnection(ConnectionState.CONNECTING))
        assertEquals(BackAction.CANCEL_CONNECTION, connecting.action)
        assertFalse(connecting.needsConfirmation)
        val connected = backRequest(DemoRoute.LOBBY, CallState(), ProviderConnection(ConnectionState.CONNECTED))
        assertEquals(BackAction.DISCONNECT, connected.action)
        assertTrue(connected.needsConfirmation)
    }
    @Test fun callBackTargetsExactCallAndDistinguishesIncomingIncludingPreparation() {
        for (phase in CallPhase.entries) {
            val call = CallState(status = CallStatus.Ongoing(phase))
            val request = backRequest(DemoRoute.CALL, call, callId = callId)
            assertEquals(BackAction.END_CALL, request.action)
            assertEquals(callId, request.callId)
            assertTrue(request.needsConfirmation)
            assertEquals(phase == CallPhase.INCOMING, request.incoming)
        }
    }
    @Test fun staleCallScreenAfterDisconnectReturnsToCredentials() {
        assertEquals(BackAction.CREDENTIALS, backRequest(DemoRoute.CALL, CallState()).action)
    }
    @Test fun terminalStatesNeverAskToEndTheFinishedCall() {
        val states = listOf(
            CallState(status = CallStatus.Ended(CallEndReason.LOCAL_HANGUP)),
            CallState(status = CallStatus.Failed(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Failed."))),
        )
        for (state in states) {
            val request = backRequest(DemoRoute.CALL, state, ProviderConnection(ConnectionState.CONNECTED))
            assertEquals(BackAction.DISCONNECT, request.action)
            assertNull(request.callId)
            assertEquals(BackAction.CREDENTIALS, backRequest(DemoRoute.CALL, state).action)
        }
    }
    @Test fun terminalMessageRemainsCorrelatedAfterProviderDisconnects() {
        val state = CallState(status = CallStatus.Ended(CallEndReason.NO_ANSWER))
        assertEquals("No answer.", state.displayMessage(ProviderConnection(ConnectionState.CONNECTED)))
        assertEquals("No answer.", state.displayMessage(ProviderConnection(ConnectionState.DISCONNECTED)))
    }
    @Test fun onlyAFailureIsShownAsAnError() {
        val refused = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "The token was refused.")
        val connected = ProviderConnection(ConnectionState.CONNECTED)
        // A call that failed, and a login that failed with no call.
        assertEquals(DemoStatus("The token was refused.", isError = true), CallState(status = CallStatus.Failed(refused)).displayStatus(connected))
        assertEquals(DemoStatus("The token was refused.", isError = true), CallState().displayStatus(ProviderConnection(ConnectionState.DISCONNECTED, refused)))
        // An ended call is no error, though the login failed since: the line is about the call.
        val ended = CallState(status = CallStatus.Ended(CallEndReason.NO_ANSWER))
        assertEquals(DemoStatus("No answer."), ended.displayStatus(ProviderConnection(ConnectionState.DISCONNECTED, refused)))
        assertFalse(CallState().displayStatus(connected).isError)
    }
}

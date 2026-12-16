package com.lokalapps.sdk.calling.demo.navigation

import com.lokalapps.sdk.calling.*
import kotlin.test.*

/** Where the SDK's state sends the screen, and when a back confirmation no longer applies. */
class SessionRouteTest {
    private val offline = ProviderConnection(ConnectionState.DISCONNECTED)
    private val connecting = ProviderConnection(ConnectionState.CONNECTING)
    private val reconnecting = ProviderConnection(ConnectionState.RECONNECTING)
    private val online = ProviderConnection(ConnectionState.CONNECTED)

    @Test fun anOngoingCallShowsTheCallScreenWhateverTheConnection() {
        for (connection in listOf(offline, connecting, online)) {
            for (current in DemoRoute.entries.filter { it != DemoRoute.CALL }) {
                assertEquals(DemoRoute.CALL, sessionRoute(current, callScreen = true, connection, userSelected = false))
            }
            assertNull(sessionRoute(DemoRoute.CALL, callScreen = true, connection, userSelected = true))
        }
    }

    @Test fun theAppShowsItsCallScreenForEveryOngoingPhase() {
        for (phase in CallPhase.entries) assertTrue(showsAppCallScreen(CallState(CallStatus.Ongoing(phase))), phase.name)
        assertFalse(showsAppCallScreen(CallState()))
        assertFalse(showsAppCallScreen(CallState(CallStatus.Ended(CallEndReason.LOCAL_HANGUP))))
    }

    @Test fun aCallRingingOnThePhonesOwnScreenHidesTheAppsCallScreen() {
        assertFalse(showsAppCallScreen(CallState(CallStatus.Ongoing(CallPhase.INCOMING), systemIncomingCallVisible = true)))
        // Once answered, the app's call screen shows, whatever the flag said.
        assertTrue(showsAppCallScreen(CallState(CallStatus.Ongoing(CallPhase.CONNECTING), systemIncomingCallVisible = true)))
    }

    @Test fun aReadyConnectionShowsTheLobby() {
        for (current in DemoRoute.entries.filter { it != DemoRoute.LOBBY }) {
            assertEquals(DemoRoute.LOBBY, sessionRoute(current, callScreen = false, online, userSelected = true))
        }
        assertNull(sessionRoute(DemoRoute.LOBBY, callScreen = false, online, userSelected = true))
    }

    @Test fun connectingOrReconnectingShowsTheConnectingScreen() {
        for (connection in listOf(connecting, reconnecting)) {
            assertEquals(DemoRoute.CONNECTING, sessionRoute(DemoRoute.CREDENTIALS, callScreen = false, connection, userSelected = true))
            assertNull(sessionRoute(DemoRoute.CONNECTING, callScreen = false, connection, userSelected = true))
        }
        assertEquals(DemoRoute.CONNECTING, sessionRoute(DemoRoute.LOBBY, callScreen = false, connecting, userSelected = true))
    }

    @Test fun reconnectingAfterBeingOnlineKeepsTheLobby() {
        assertNull(sessionRoute(DemoRoute.LOBBY, callScreen = false, reconnecting, userSelected = true))
        assertEquals(DemoRoute.LOBBY, sessionRoute(DemoRoute.CALL, callScreen = false, reconnecting, userSelected = true))
    }

    @Test fun withNoUserSelectedAnOfflineDeviceShowsUserSelection() {
        assertEquals(DemoRoute.USERS, sessionRoute(DemoRoute.CREDENTIALS, callScreen = false, offline, userSelected = false))
        assertEquals(DemoRoute.USERS, sessionRoute(DemoRoute.LOBBY, callScreen = false, offline, userSelected = false))
        assertNull(sessionRoute(DemoRoute.USERS, callScreen = false, offline, userSelected = false))
    }

    @Test fun anOfflineDeviceWithAUserLeavesSessionScreensForTheCredentials() {
        for (current in listOf(DemoRoute.CONNECTING, DemoRoute.LOBBY, DemoRoute.CALL)) {
            assertEquals(DemoRoute.CREDENTIALS, sessionRoute(current, callScreen = false, offline, userSelected = true))
        }
        // The user is choosing or editing: stay.
        assertNull(sessionRoute(DemoRoute.CREDENTIALS, callScreen = false, offline, userSelected = true))
        assertNull(sessionRoute(DemoRoute.USERS, callScreen = false, offline, userSelected = true))
    }

    @Test fun anEndCallConfirmationLastsOnlyWhileItsOwnCallIsOngoing() {
        val endCall = BackRequest(BackAction.END_CALL, callId = "a")
        assertTrue(endCall.stillApplies(ongoingCallId = "a", online))
        assertTrue(endCall.stillApplies(ongoingCallId = "a", offline))
        assertFalse(endCall.stillApplies(ongoingCallId = null, online))
        assertFalse(endCall.stillApplies(ongoingCallId = "b", online))
    }

    @Test fun aDisconnectConfirmationLastsOnlyWhileConnected() {
        val disconnect = BackRequest(BackAction.DISCONNECT)
        assertTrue(disconnect.stillApplies(ongoingCallId = null, online))
        assertTrue(disconnect.stillApplies(ongoingCallId = "a", online))
        assertFalse(disconnect.stillApplies(ongoingCallId = null, reconnecting))
        assertFalse(disconnect.stillApplies(ongoingCallId = null, offline))
    }
}

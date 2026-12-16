package com.lokalapps.sdk.calling.demo.navigation

import com.lokalapps.sdk.calling.demo.sdk.*

import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.ConnectionState
import com.lokalapps.sdk.calling.ProviderConnection

internal enum class DemoRoute(val path: String) {
    USERS("users"), CREDENTIALS("credentials"), CONNECTING("connecting"), LOBBY("lobby"), CALL("call")
}
internal enum class BackAction { EXIT, USERS, CREDENTIALS, CANCEL_CONNECTION, DISCONNECT, END_CALL }
internal data class BackRequest(val action: BackAction, val callId: String? = null, val incoming: Boolean = false) {
    val needsConfirmation get() = action == BackAction.DISCONNECT || action == BackAction.END_CALL
}
/** One policy for toolbar back, Android back and iOS gestures. SDK state takes precedence. */
internal fun backRequest(
    route: DemoRoute,
    state: CallState,
    connection: ProviderConnection = ProviderConnection(),
    callId: String? = null,
): BackRequest {
    val call = state.status as? CallStatus.Ongoing
    return when {
        call != null -> BackRequest(BackAction.END_CALL, callId, call.phase == CallPhase.INCOMING)
        connection.connecting -> BackRequest(BackAction.CANCEL_CONNECTION)
        connection.ready -> BackRequest(BackAction.DISCONNECT)
        route == DemoRoute.CREDENTIALS -> BackRequest(BackAction.USERS)
        route == DemoRoute.USERS -> BackRequest(BackAction.EXIT)
        else -> BackRequest(BackAction.CREDENTIALS)
    }
}

/**
 * Where the SDK's state sends the screen from [current], or null to stay. [callScreen] ([showsAppCallScreen]) shows
 * the call screen, a ready connection the lobby, a connecting one the connecting screen. Reconnecting after being online keeps the lobby,
 * since a call made then waits for the connection. Offline, the user picks a user or edits credentials.
 */
internal fun sessionRoute(current: DemoRoute, callScreen: Boolean, connection: ProviderConnection, userSelected: Boolean): DemoRoute? {
    val target = when {
        callScreen -> DemoRoute.CALL
        connection.ready -> DemoRoute.LOBBY
        connection.state == ConnectionState.RECONNECTING && current in listOf(DemoRoute.LOBBY, DemoRoute.CALL) -> DemoRoute.LOBBY
        connection.connecting -> DemoRoute.CONNECTING
        !userSelected -> DemoRoute.USERS
        current in listOf(DemoRoute.CONNECTING, DemoRoute.LOBBY, DemoRoute.CALL) -> DemoRoute.CREDENTIALS
        else -> return null
    }
    return target.takeIf { it != current }
}

/**
 * Whether the app shows its own call screen for [state]: while a call goes on, except while it rings on the phone's own
 * incoming-call screen (CallKit on iOS), which `systemIncomingCallVisible` tells.
 */
internal fun showsAppCallScreen(state: CallState): Boolean {
    val phase = (state.status as? CallStatus.Ongoing)?.phase ?: return false
    return phase != CallPhase.INCOMING || !state.systemIncomingCallVisible
}

/** Whether this pending confirmation still means what it asked: its own call still ongoing, or still connected. */
internal fun BackRequest.stillApplies(ongoingCallId: String?, connection: ProviderConnection): Boolean = when (action) {
    BackAction.END_CALL -> callId == ongoingCallId
    BackAction.DISCONNECT -> connection.ready
    else -> true
}

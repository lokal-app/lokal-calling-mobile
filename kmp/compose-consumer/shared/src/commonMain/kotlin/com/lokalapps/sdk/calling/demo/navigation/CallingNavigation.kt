package com.lokalapps.sdk.calling.demo.navigation

import com.lokalapps.sdk.calling.demo.controller.CallController

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.ProviderConnection

/**
 * The demo's NavController, moved by the SDK's state and by back requests, and the back request waiting for
 * confirmation. Owned by composition: [rememberCallingNavigation] makes it. The back stack stays the NavController's.
 */
@Stable
internal class CallingNavigation(
    val controller: NavHostController,
    private val entry: State<NavBackStackEntry?>,
    private val calls: CallController,
) {
    /** The screen showing now. */
    val route: DemoRoute get() = DemoRoute.entries.firstOrNull { it.path == entry.value?.destination?.route } ?: DemoRoute.USERS

    /** A back request waiting for the user to confirm it. */
    var confirmation by mutableStateOf<BackRequest?>(null)
        private set

    /** After choosing a user. */
    fun openCredentials() {
        controller.navigate(DemoRoute.CREDENTIALS.path) { launchSingleTop = true }
    }

    /** Toolbar back, Android back and the iOS back gesture. */
    fun requestBack(state: CallState, connection: ProviderConnection, callId: String?) {
        val request = backRequest(route, state, connection, callId = callId)
        if (request.needsConfirmation) confirmation = request else execute(request)
    }

    fun confirm(request: BackRequest) {
        confirmation = null
        execute(request)
    }

    fun dismissConfirmation() { confirmation = null }

    /**
     * Moves to the screen the SDK's state belongs on, then drops a confirmation that no longer applies.
     * Does nothing before the NavHost has a destination: navigating then throws.
     */
    fun follow(ongoingCallId: String?, callScreen: Boolean, connection: ProviderConnection, userSelected: Boolean) {
        val currentPath = controller.currentBackStackEntry?.destination?.route ?: return
        val current = DemoRoute.entries.firstOrNull { it.path == currentPath } ?: return
        when (sessionRoute(current, callScreen, connection, userSelected)) {
            DemoRoute.CALL -> {
                if (current == DemoRoute.USERS) showCredentials()
                showLobby()
                controller.navigate(DemoRoute.CALL.path) { launchSingleTop = true }
            }
            DemoRoute.LOBBY -> {
                if (current == DemoRoute.USERS) showCredentials()
                showLobby()
            }
            DemoRoute.CONNECTING -> {
                if (current == DemoRoute.USERS) showCredentials()
                controller.navigate(DemoRoute.CONNECTING.path) {
                    popUpTo(DemoRoute.CREDENTIALS.path)
                    launchSingleTop = true
                }
            }
            DemoRoute.USERS -> controller.navigate(DemoRoute.USERS.path) {
                popUpTo(DemoRoute.USERS.path) { inclusive = true }
                launchSingleTop = true
            }
            DemoRoute.CREDENTIALS -> showCredentials()
            null -> Unit
        }
        val pending = confirmation
        if (pending != null && !pending.stillApplies(ongoingCallId, connection)) confirmation = null
    }

    private fun execute(request: BackRequest) {
        when (request.action) {
            BackAction.END_CALL -> request.callId?.let(calls::endCall)
            BackAction.DISCONNECT -> calls.disconnect()
            BackAction.CANCEL_CONNECTION -> calls.cancelConnection()
            BackAction.USERS -> {
                calls.setup.deselectUser()
                controller.popBackStack(DemoRoute.USERS.path, false)
            }
            BackAction.CREDENTIALS -> showCredentials()
            BackAction.EXIT -> Unit // Root back is handled by the platform host.
        }
    }

    private fun showCredentials() {
        controller.navigate(DemoRoute.CREDENTIALS.path) {
            popUpTo(DemoRoute.USERS.path)
            launchSingleTop = true
        }
    }

    private fun showLobby() {
        if (!controller.popBackStack(DemoRoute.LOBBY.path, false)) {
            controller.navigate(DemoRoute.LOBBY.path) {
                popUpTo(DemoRoute.CREDENTIALS.path)
                launchSingleTop = true
            }
        }
    }
}

/** The navigation for [calls], following the SDK's [state], [call] and [connection], and the form's [userId]. */
@Composable
internal fun rememberCallingNavigation(
    calls: CallController,
    state: CallState,
    call: CallHandle?,
    connection: ProviderConnection,
    userId: String?,
): CallingNavigation {
    val controller = rememberNavController()
    val entry = controller.currentBackStackEntryAsState()
    val navigation = remember(controller, calls) { CallingNavigation(controller, entry, calls) }
    val callOngoing = state.status is CallStatus.Ongoing
    val ongoingCallId = call?.callId.takeIf { callOngoing }
    val callScreen = showsAppCallScreen(state)
    // Also keyed on the NavHost being ready: a smoke test can connect before it's composed (seen on iOS), and
    // navigating before then throws. The effect runs again once it is.
    LaunchedEffect(connection.state, ongoingCallId, callScreen, userId, entry.value == null) {
        navigation.follow(ongoingCallId, callScreen, connection, userSelected = userId != null)
    }
    return navigation
}

/** Opaque pages slide over a gently moving previous page on both mobile platforms. */
@Composable
internal fun DemoNavHost(controller: NavHostController, startDestination: String, modifier: Modifier = Modifier,
    builder: NavGraphBuilder.() -> Unit) {
    NavHost(controller, startDestination, modifier,
        enterTransition = { slideInHorizontally(tween(300, easing = FastOutSlowInEasing), initialOffsetX = { it }) },
        exitTransition = { slideOutHorizontally(tween(300, easing = FastOutSlowInEasing), targetOffsetX = { -it / 4 }) },
        popEnterTransition = { slideInHorizontally(tween(300, easing = FastOutSlowInEasing), initialOffsetX = { -it / 4 }) },
        popExitTransition = { slideOutHorizontally(tween(300, easing = FastOutSlowInEasing), targetOffsetX = { it }) },
        builder = builder)
}

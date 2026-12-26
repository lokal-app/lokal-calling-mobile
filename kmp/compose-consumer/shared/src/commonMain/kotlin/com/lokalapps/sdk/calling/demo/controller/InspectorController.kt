package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.timeline.*

import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CallingEvent
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.core.permissions.Permission
import com.lokalapps.sdk.core.permissions.PermissionState
import com.lokalapps.sdk.core.permissions.PermissionStep
import com.lokalapps.sdk.core.permissions.Permissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/** The Inspector: the timeline, the last `connect()` and `call()`, permissions, `providerStatus()` and the test data. */
class InspectorController internal constructor(private val session: DemoSession) {
    /** Everything recorded so far, oldest first. */
    internal val timeline = DemoTimeline.entries
    fun clearTimeline() = DemoTimeline.clear()

    private val connectExchange = MutableStateFlow<SdkExchange?>(null)
    /** The last `connect()`: its exact request and result. */
    internal val lastConnect = connectExchange.asStateFlow()
    internal fun connected(exchange: SdkExchange) { connectExchange.value = exchange }
    private val callExchange = MutableStateFlow<SdkExchange?>(null)
    /** The last `call()`: its exact request and the handle it returned. */
    internal val lastCall = callExchange.asStateFlow()
    internal fun called(exchange: SdkExchange) { callExchange.value = exchange }

    /** `providerStatus()` right now, as the JSON text the backend reads. The State tab also shows it indented. */
    internal fun providerStatusJson(): String = LokalCallingSdk.providerStatus().toJson()

    /** `configurableProviders()`, as the JSON text the backend reads. It changes only with an app update. */
    internal val configurableProvidersJson: String = LokalCallingSdk.configurableProviders().toJson()
    /** The same list, as indented JSON. */
    internal val configurableProviders: String = Json.parseToJsonElement(configurableProvidersJson).pretty()

    private val counts = MutableStateFlow(RequestCounts())
    /** How often the SDK asked the app for tokens and for connect data, and its last token request. */
    internal val requestCounts = counts.asStateFlow()
    internal fun credentialRequested(request: String) = counts.update { it.credentialRequested(request) }
    internal fun connectRequested() = counts.update { it.connectRequested() }

    private val states = Permission.entries.associateWith { MutableStateFlow(PermissionState.DENIED) }
    // Core's states as last read: at start, when the State tab opens, when the app comes back, and after asking.
    internal val microphonePermission = states.getValue(Permission.Microphone).asStateFlow()
    internal val notificationsPermission = states.getValue(Permission.Notifications).asStateFlow()
    internal val fullScreenPermission = states.getValue(Permission.FullScreen).asStateFlow()
    /** Asks for the microphone now, as an app may before its first call: the dialog only, never the settings page. */
    fun askMicrophone() = launchAsk(Permission.Microphone, dialogOnly = true)
    /** Asks for the microphone twice at once, for test D8. One prompt should answer both. */
    fun askMicrophoneTwice() { for (n in 1..2) launchAsk(Permission.Microphone, " #$n", dialogOnly = true) }
    internal suspend fun requestMicrophone() = ask(Permission.Microphone, dialogOnly = true)
    /** Android 13+ hides notifications until the user allows them, including the SDK's "Call in progress" one. */
    fun askNotifications() = launchAsk(Permission.Notifications)
    /**
     * Takes full screen's next step, as an app may after a call rang without it. There's no dialog, so it's one
     * settings page per tap: Android 14's setting, then Xiaomi's or vivo's own switch.
     */
    fun askFullScreen() = launchAsk(Permission.FullScreen)
    /** Takes the microphone's next step, the dialog or its settings page, as the turn-on-the-microphone dialog does. */
    fun openMicrophoneSettings() = launchAsk(Permission.Microphone)

    private fun launchAsk(permission: Permission<*>, suffix: String = "", dialogOnly: Boolean = false) {
        if (!session.disposed) session.scope.launch { ask(permission, suffix = suffix, dialogOnly = dialogOnly) }
    }
    /**
     * Asks Core for [permission] and records the step it offered and the state afterwards. A button tap is the user's
     * yes to that one step. With [dialogOnly], a settings page is left unopened, and for the microphone the app's own
     * "Turn on the microphone" dialog offers it instead.
     */
    private suspend fun ask(permission: Permission<*>, suffix: String = "", dialogOnly: Boolean = false) {
        var offered: PermissionStep<*>? = null
        val state = Permissions.request(permission) { step ->
            offered = step
            val goAhead = !dialogOnly || step is PermissionStep.ShowDialog
            DemoTimeline.answer("Permissions.request($permission) step$suffix", JsonPrimitive("$step: ${if (goAhead) "go ahead" else "left"}"), true)
            goAhead
        }
        states.getValue(permission).value = state
        DemoTimeline.answer("Permissions.request($permission)$suffix", JsonPrimitive(state.name), state == PermissionState.GRANTED)
        if (permission == Permission.Microphone && dialogOnly) blocked.value = offered is PermissionStep.OpenSettings
    }

    private val blocked = MutableStateFlow(false)
    /**
     * Whether to offer turning the microphone on: asking found only the settings page left, or a call failed
     * PERMISSION_REQUIRED. Cleared when they dismiss it, or come back with the microphone on.
     */
    internal val microphoneBlocked = blocked.asStateFlow()
    fun dismissMicrophoneBlocked() { blocked.value = false }
    init {
        session.scope.launch {
            LokalCallingSdk.events.collect { event ->
                if (event is CallingEvent.CallFailed && event.error.code == CallingErrorCode.PERMISSION_REQUIRED) {
                    states.getValue(Permission.Microphone).value = Permissions.state(Permission.Microphone)
                    blocked.value = true
                }
            }
        }
    }

    private val ringing = MutableStateFlow(LokalCallingSdk.canRingInBackground)
    /** `canRingInBackground` as last read: at start, when the State tab opens, and when the app comes to the front. */
    internal val canRingInBackground = ringing.asStateFlow()
    /** Reads the permissions again, without asking: the user may have changed them in settings. */
    fun refreshPermissions() {
        ringing.value = LokalCallingSdk.canRingInBackground
        if (session.disposed) return
        session.scope.launch {
            states.forEach { (permission, state) -> state.value = Permissions.state(permission) }
            // Back from settings with the microphone turned on: nothing to send them to.
            if (states.getValue(Permission.Microphone).value != PermissionState.DENIED) blocked.value = false
        }
    }
    init { refreshPermissions() }

    private val game = gameSound()
    private val gamePlaying = MutableStateFlow(false)
    /** Whether the test game sound plays. */
    internal val gameSoundPlaying = gamePlaying.asStateFlow()
    /** Plays a game's sound in a loop, or stops it, to test how a call meets the app's own sound. Main thread. */
    fun setGameSound(on: Boolean) {
        if (on == gamePlaying.value) return
        gamePlaying.value = on
        if (on) game.start { message, good ->
            DemoTimeline.answer("game sound", JsonPrimitive(message), good)
            // It couldn't start, or couldn't start again: the switch goes back to off.
            if (!good) { game.stop(); gamePlaying.value = false }
        } else game.stop()
        DemoTimeline.command("game sound = $on", null, JsonPrimitive(on))
    }

    /** The test documents that were edited, as typed. Others use their defaults. */
    internal val testDataEdits = session.documents.edits
    /** The config the defaults are built from: the form's, which also holds the connected user's. */
    internal fun testDataConfig(): DemoSetup? = session.form.state.value.setup() ?: session.callConfig
    /** A test document's default for [config], before any edit. */
    internal fun testDataDefault(document: TestDocument, config: DemoSetup): String = session.documents.defaultFor(document, config)
    internal fun saveTestData(document: TestDocument, text: String) = session.documents.save(document, text)
    internal fun resetTestData(document: TestDocument) = session.documents.reset(document)
    internal fun resetAllTestData() = session.documents.resetAll()
}

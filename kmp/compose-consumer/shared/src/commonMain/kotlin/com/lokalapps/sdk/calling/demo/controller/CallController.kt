package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.push.*
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.smoke.*
import com.lokalapps.sdk.calling.demo.timeline.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * The demo's root, kept for the app's whole life. It uses the SDK as an app does: the credential and connect
 * providers, connect, call and the call's commands. The screens' other parts live in [setup], [backendSettings]
 * and [inspector].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallController {
    init { DemoTimeline.install() }
    private val session = DemoSession()
    private val provider get() = session.provider
    private val message get() = session.message

    /** The Users and Credentials screens. */
    val setup = SetupController(session)
    /** How the backend the demo plays behaves. */
    val backendSettings = BackendSettings(session, setup)
    /** The Inspector's State and Test data tabs. */
    val inspector = InspectorController(session)

    /** The connect data for the app's own connect, given to the SDK when it asks. Null otherwise. */
    private var appRequest: ConnectRequest? = null
    init {
        // Set once for the app's whole life, so the SDK can connect and renew tokens with no screen open
        // (Android keeps the controller in its Application). The app's connect hands over its connect document,
        // edits included, as a backend fetch would; the SDK's own connects use the last connected user.
        LokalCallingSdk.setCredentialProvider { request -> tokenAnswer(request)?.let { CredentialAnswer.fromJson(it) } ?: error("No user has connected yet") }
        LokalCallingSdk.setConnectRequestProvider { appRequest?.also { appRequest = null; DemoTimeline.answer("connect data for the SDK", it.toJson(), true) } ?: connectRequestForLastUser() }
    }
    /** The connected session's invitation timeout, which the ring push's expiry follows. */
    private val connectedOptions = ConnectedOptions()
    /** Stands in for the backend's ring and cancel pushes. */
    private val pushes = DemoPushSimulation(ringMillis = { connectedOptions.invitationTimeoutMillis },
        pushData = { call, callerId -> provider.ringPushData(call, callerId) }, send = DemoTimeline::push,
        cancelReason = { backendSettings.cancelReason.value.code },
        caller = { callerId -> backendSettings.pushCaller.value.forCaller(userName(callerId)) })
    init { session.scope.launch { LokalCallingSdk.events.collect { pushes.onEvent(it) } } }
    // What the backend sent the app over the provider's connection, shown as it came.
    init { session.scope.launch { LokalCallingSdk.backendMessages.collect { DemoTimeline.answer("backend message", it.body, good = true) } } }

    // The provider to test.

    val configurationError: String? get() = provider.configurationError
    /** The provider the demo tests now. */
    val selectedProvider: StateFlow<String> = DemoProviders.selection.map { it.id }
        .stateIn(session.scope, SharingStarted.Eagerly, DemoProviders.selected.id)
    /** Every provider the demo has, with why it can't be used in this build, if it can't. */
    val providerChoices: List<ProviderChoice> get() = DemoProviders.all.map { ProviderChoice(it.id, it.name, it.configurationError) }
    /** Called with the provider's ID after the tester picks one, so the platform can save it for [restoreProvider]. */
    var onProviderChanged: ((String) -> Unit)? = null
    /** After a restart, before [restoreUser]: the provider picked last. */
    fun restoreProvider(id: String?) { id?.let { DemoProviders.select(it) }; backendSettings.providerChanged() }
    /**
     * Picks the provider to test. Only between connections: the setup, test data and last user belong to one
     * provider, so they start again from the new provider's defaults.
     */
    fun selectProvider(id: String) {
        if (connection.value.state != ConnectionState.DISCONNECTED && connection.value.state != ConnectionState.CLOSED) {
            message.value = "Disconnect before picking another provider."; return
        }
        if (!DemoProviders.select(id)) return
        setup.clear()
        session.documents.resetAll()
        session.callConfig = null
        backendSettings.providerChanged()
        onProviderChanged?.invoke(id)
        DemoTimeline.answer("provider", JsonPrimitive(id), true)
    }

    // Saved between launches by the platform.

    /** Called with the users and partners to save after each change; the platform hands them back to [restoreUsers]. */
    var onUsersChanged: ((String) -> Unit)? by setup::onUsersChanged
    /** After a restart, before [restoreUser]: the users added here and each user's partner. */
    fun restoreUsers(saved: String?) = setup.restoreUsers(saved)
    /** After a restart: picks the last connected user again, so the SDK can connect as them by itself. */
    fun restoreUser(userId: String?) = setup.restoreUser(userId)
    /** Called with each user that connects, so the platform can save it and restore it after a restart. */
    var onUserConnected: ((String) -> Unit)? = null

    // The SDK.

    private val onSpeaker = MutableStateFlow(LokalCallingSdk.options.startOnSpeaker)
    /** The SDK's app-wide option: whether calls start on the speaker or the earpiece. */
    val startOnSpeaker = onSpeaker.asStateFlow()
    fun setStartOnSpeaker(enabled: Boolean) {
        LokalCallingSdk.configure { startOnSpeaker = enabled }; onSpeaker.value = LokalCallingSdk.options.startOnSpeaker
        DemoTimeline.command("configure { startOnSpeaker = $enabled }", null, JsonPrimitive(onSpeaker.value))
    }
    private val ring = MutableStateFlow(LokalCallingSdk.options.ringtone)
    /** The SDK's saved ringtone: null for the phone's. */
    val ringtone = ring.asStateFlow()
    /** Rings with [TEST_RINGTONE], or with the phone's ringtone. */
    fun setTestRingtone(enabled: Boolean) {
        LokalCallingSdk.configure { ringtone = TEST_RINGTONE.takeIf { enabled } }; ring.value = LokalCallingSdk.options.ringtone
        DemoTimeline.command("configure { ringtone = ${ring.value} }", null, JsonPrimitive(ring.value))
    }
    val currentCall = LokalCallingSdk.currentCall
    val state = currentCall.flatMapLatest { it?.state ?: flowOf(CallState()) }
        .stateIn(session.scope, SharingStarted.Eagerly, currentCall.value?.state?.value ?: CallState())
    /** The current call's caller, as the SDK shows it: the ring push's name and photo, else the metadata's name. */
    val caller = currentCall.flatMapLatest { it?.caller ?: flowOf(Caller()) }
        .stateIn(session.scope, SharingStarted.Eagerly, currentCall.value?.caller?.value ?: Caller())
    /** The selected provider's connection. */
    val connection = combine(LokalCallingSdk.connections, DemoProviders.selection) { all, selected -> all[selected.provider] ?: ProviderConnection() }
        .stateIn(session.scope, SharingStarted.Eagerly, LokalCallingSdk.connections.value[provider.provider] ?: ProviderConnection())
    val status = session.message.asStateFlow()
    init { session.scope.launch { combine(state, connection) { call, listener -> call.displayMessage(listener) }.collect { message.value = it } } }
    init { session.scope.launch { connection.collect { connectedOptions.connectionChanged(it.state) } } }

    fun connect(selection: DemoSetup) {
        if (session.disposed) return
        session.scope.launch {
            val config = session.freshConfig(selection) ?: return@launch
            session.form.fill(config)
            session.callConfig = config
            onUserConnected?.invoke(config.userId)
            // Asks for the microphone early, as an app may. Connecting doesn't need it, so the demo connects
            // whatever the answer. If it's still missing, the SDK asks again when calling or answering.
            inspector.requestMicrophone()
            val connectData = session.readOrReport(TestDocument.CONNECT, config, "connect()") ?: return@launch
            // Read as an app does, where the backend's answer arrives.
            val request = readConnectData(connectData, "connect()") ?: return@launch
            val result = try { connectWith(request, connectData) } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    inspector.connected(SdkExchange(null, JsonPrimitive("Threw ${e::class.simpleName}: ${e.message}")))
                    DemoTimeline.threw("connect()", null, e); return@launch
                }
            result.error?.let { message.value = it.message }
        }
    }
    /**
     * Connects as an app does: `connect()` takes no data; the SDK asks the connect request provider, which hands
     * over [request]. The timeline shows that answer, then connect() with no input and its result.
     */
    private suspend fun connectWith(request: ConnectRequest, connectData: JsonObject): ConnectResult {
        connectedOptions.appConnecting()
        appRequest = request
        // The demo's own data, maybe edited: always applied, even when connected already.
        val result = try { LokalCallingSdk.connect(forceFetchConfig = true) } finally { appRequest = null }
        val outcome = (result as? ConnectResult.Applied)?.providers?.get(provider.provider)
        connectedOptions.appConnected(connectData, outcome == ProviderOutcome.Online)
        inspector.connected(SdkExchange(null, buildJsonObject {
            put("connectRequestProvider gave", request.toJson()); put("connect() returned", result.toJson())
        }))
        DemoTimeline.command("connect()", null, result.toJson(), result.error)
        return result
    }
    /** The backend's connect data, read as an app does. Null if it can't be read; the timeline and status line say why. */
    private fun readConnectData(connectData: JsonObject, call: String): ConnectRequest? = try {
        ConnectRequest.fromJson(connectData)
    } catch (e: InvalidBackendDataException) {
        DemoTimeline.notSent(call, TestDocument.CONNECT.title, e.message.orEmpty())
        message.value = "The connect data can't be read, so $call wasn't sent: ${e.message}"
        null
    }
    /** Automatic requests get new tokens from the provider; manual ones keep the entered tokens. */
    private suspend fun tokenAnswer(request: CredentialRequest): JsonObject? {
        val connected = session.callConfig ?: return null
        val renewal = backendSettings.tokenRenewal.value
        when (renewal.answer) {
            TokenAnswer.FRESH -> Unit
            TokenAnswer.NOTHING -> return JsonObject(emptyMap()).also { DemoTimeline.token(request, it) }
            TokenAnswer.INVALID -> return provider.invalidTokenAnswer.also { DemoTimeline.token(request, it) }
            TokenAnswer.ERROR -> IllegalStateException("The demo is set to fail token requests (Inspector, State, Token answers).")
                .also { DemoTimeline.threw("token answer", request.toJsonObject(), it) }.let { throw it }
        }
        return try {
            val fresh = session.backend.answer(request, connected, renewal.lifetimeSeconds ?: session.backend.lifetimeSeconds)
            // A token for a call's own settings (Agora's media token, for its channel) doesn't replace the user's own.
            if (provider.sameSettings(fresh, connected)) {
                session.callConfig = fresh
                if (setup.input.value.userId == fresh.userId) session.form.fill(fresh)
            }
            session.documents.read(TestDocument.TOKENS, fresh).also { DemoTimeline.token(request, it) }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DemoTimeline.threw("token answer", request.toJsonObject(), e); throw e }
    }
    /** For the SDK's own connects, with no screen open: the last connected user's connect document. */
    private suspend fun connectRequestForLastUser(): ConnectRequest? {
        val config = session.callConfig?.let { session.freshConfig(it) } ?: return null
        session.callConfig = config
        val data = session.readOrReport(TestDocument.CONNECT, config, "connect() by the SDK") ?: return null
        // A parse failure here is the SDK's to report, as for any app.
        return ConnectRequest.fromJson(data).also {
            connectedOptions.handedOver(data)
            DemoTimeline.answer("connect data for the SDK", it.toJson(), true)
        }
    }
    /** Calls the partner: new credentials, then whatever the backend makes for a call (a room, say), then `call()`. */
    @OptIn(ThrowsInvalidBackendData::class)
    fun call() {
        if (session.disposed) return
        val last = session.callConfig ?: return
        val steps = session.backendSteps
        session.scope.launch {
            val selected = session.freshConfig(last) ?: return@launch
            session.callConfig = selected
            session.form.fill(selected)
            val prepared = if (!session.capabilities.preparesCalls) selected else {
                message.value = "Making the call on ${provider.name}…"
                steps.set(BackendStep.Kind.CALL, BackendStep.State.RUNNING, "Making a room…")
                steps.run("prepare call", selected.toJson(), { why ->
                    message.value = "Couldn't prepare the call: $why"
                    steps.set(BackendStep.Kind.CALL, BackendStep.State.FAILED, why)
                }, job = { session.backend.prepareCall(selected) }, output = { it.toJson() })?.also {
                    steps.set(BackendStep.Kind.CALL, BackendStep.State.DONE, "Made for the last call")
                } ?: return@launch
            }
            val data = session.readOrReport(TestDocument.CALL, prepared, "call()") ?: return@launch
            // What the backend answers: a fresh call ID for every attempt, the provider, and the call document.
            val callData = JsonObject(mapOf("call_id" to JsonPrimitive("demo-${Random.nextLong().toULong()}"),
                "provider" to JsonPrimitive(provider.provider.code)) + data)
            // The push that wakes the other phone. It goes out once the call rings.
            pushes.callMade(callData, callerId = selected.userId)
            // Passed on as an app does, where the backend's answer arrives.
            val handle = try { LokalCallingSdk.call(callData) } catch (e: InvalidBackendDataException) {
                pushes.callNotMade(callData)
                DemoTimeline.notSent("call()", "Call data", e.message.orEmpty())
                message.value = "The call data can't be read, so no call started: ${e.message}"
                return@launch
            }
            val output = buildJsonObject { put("handle", handle.callId) }
            inspector.called(SdkExchange(callData, output))
            DemoTimeline.command("call()", callData, output, callId = handle.callId)
        }
    }

    /**
     * The SDK's call notification opened the app for [call] (`LokalCallingSdk.openedForCall`, Android). The call screen
     * follows `currentCall` anyway, so this only records it.
     */
    fun openedForCall(call: CallHandle) {
        DemoTimeline.command("openedForCall", JsonPrimitive(call.callId), JsonPrimitive("showing call ${call.callId}"), callId = call.callId)
    }

    // The call's commands.

    private fun ongoingCall(): CallHandle? = currentCall.value?.takeIf { it.state.value.status is CallStatus.Ongoing }
    private fun onCall(name: String, action: suspend (CallHandle) -> CommandResult) {
        val call = ongoingCall() ?: return
        session.command(name, callId = call.callId) { action(call) }
    }
    fun accept() = onCall("accept()") { it.accept() }
    fun reject() = onCall("reject()") { it.reject() }
    fun hangup() = onCall("hangup()") { it.hangup() }
    /** Plays the backend ending the call: the SDK should end it with ENDED_BY_SERVER on both phones. */
    fun endAsBackend() {
        val call = ongoingCall() ?: return
        session.scope.launch {
            session.backendSteps.run("end call", JsonPrimitive(call.callId), { why -> message.value = "The backend couldn't end the call: $why" },
                job = { session.backend.endCall(call.callId, call.context.call.providerData) }, output = { it })
        }
    }
    fun mute() = onCall("microphone.toggle()") { it.microphone.toggle() }
    /** The speaker button: the speaker, or back to the other choice. Only shown when there are two. */
    fun speaker() {
        val state = ongoingCall()?.state?.value ?: return
        val other = state.audioDevices.firstOrNull { it.route != AudioRoute.SPEAKER }?.route ?: return
        selectAudioRoute(if (state.audioRoute == AudioRoute.SPEAKER) other else AudioRoute.SPEAKER)
    }
    fun selectAudioRoute(route: AudioRoute) = onCall("audio.select(${route.name})") { it.audio.select(route) }
    /** Back from the call screen: declines a ringing call, else hangs up. Only if [id] is still the call. */
    fun endCall(id: String) {
        val call = currentCall.value?.takeIf { it.callId == id }
        if (call == null) { message.value = "Call is no longer active."; return }
        if ((call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING) session.command("reject()", callId = id) { call.reject() }
        else session.command("hangup()", callId = id) { call.hangup() }
    }

    // Disconnecting and shutting down.

    fun cancelConnection() = disconnect()
    /** Like logging out: the SDK stops reconnecting by itself until the next connect. */
    fun disconnect() {
        connectedOptions.cleared()
        session.command("disconnect(${provider.provider.code})") { LokalCallingSdk.disconnect(provider.provider) }
    }
    /** Leaving the app stops a running device smoke test. Calls and the connection carry on. */
    fun onBackground() { smoke?.cancel() }
    /** Back in the app, for example from its settings: the permissions may have changed there. */
    fun onForeground() = inspector.refreshPermissions()
    fun dispose() {
        if (session.disposed) return
        inspector.setGameSound(false)
        session.disposed = true; session.form.clear(); session.callConfig = null; session.scope.cancel(); LokalCallingSdk.shutdown()
    }

    // Device tests, started by the platform with a launch argument.

    private var smoke: Job? = null
    fun startDeviceSmokeTest(userId: String) = startTest(userId) { DeviceSmokeTestRunner(this, session.scope).start(it) }
    /** Test E10: shut down mid-call, connect again and call again at once. */
    fun startShutdownTest(userId: String) = startTest(userId) { ShutdownTestRunner(this, session.scope).start(it) }
    private fun startTest(userId: String, start: (DemoSetup) -> Job) {
        if (session.disposed) return
        session.scope.launch {
            val config = session.freshConfig(provider.newSetup(userId)) ?: return@launch
            smoke?.cancel()
            smoke = start(config)
        }
    }
    /**
     * Shuts the SDK down but keeps this controller, for test E10. Unlike [dispose], the demo can connect again.
     * The SDK releases in the background; until it's done, connect is rejected with PROVIDER_BUSY.
     */
    fun shutdownSdk() {
        if (session.disposed) return
        connectedOptions.cleared()
        LokalCallingSdk.shutdown()
        DemoTimeline.command("shutdown()", null, JsonPrimitive("requested"))
    }
    /** One connect, for the E10 runner, which retries it while the old session cleans up. Returns the provider's outcome. */
    internal suspend fun connectOnce(selection: DemoSetup): ProviderOutcome? {
        if (session.disposed) return null
        val config = session.freshConfig(selection) ?: return null
        session.form.fill(config)
        session.callConfig = config
        val connectData = session.readOrReport(TestDocument.CONNECT, config, "connect()") ?: return null
        val request = readConnectData(connectData, "connect()") ?: return null
        return (connectWith(request, connectData) as? ConnectResult.Applied)?.providers?.get(provider.provider)
    }
}

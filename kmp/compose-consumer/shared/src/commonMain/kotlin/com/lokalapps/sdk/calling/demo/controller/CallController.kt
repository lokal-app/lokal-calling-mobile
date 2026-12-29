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
        LokalCallingSdk.setCredentialProvider { request ->
            inspector.credentialRequested(request.toJsonObject().pretty())
            tokenAnswer(request)?.let { CredentialAnswer.fromJson(it) } ?: error("No user has connected yet")
        }
        LokalCallingSdk.setConnectRequestProvider {
            inspector.connectRequested()
            appRequest?.also { appRequest = null; DemoTimeline.answer("connect data for the SDK", it.toJson(), true) } ?: connectRequestForLastUser()
        }
    }
    /** The connected session's invitation timeout, which the ring push's expiry follows. */
    private val connectedOptions = ConnectedOptions()
    /** Stands in for the backend's ring and cancel pushes. */
    private val pushes = DemoPushSimulation(ringMillis = { connectedOptions.invitationTimeoutMillis },
        pushData = { callProvider, call, callerId -> (DemoProviders.of(callProvider) ?: provider).ringPushData(call, callerId) }, send = DemoTimeline::push,
        cancelReason = { backendSettings.cancelReason.value.code },
        caller = { callerId -> backendSettings.pushCaller.value.forCaller(userName(callerId)) })
    /** Which calls are this session's, for the summary bar. */
    private val summarySession = SessionStart()
    init { session.scope.launch { LokalCallingSdk.events.collect { summarySession.saw(it.callId); pushes.onEvent(it); backUp(it) } } }
    private val shownSummary = MutableStateFlow<CallSummary?>(null)
    /** The last finished call's summary, for the bar under the pages. Null before the first call, and once the tester closes the bar. */
    val lastSummary: StateFlow<CallSummary?> = shownSummary.asStateFlow()
    fun dismissSummary() { shownSummary.value = null }
    /** A connect or a disconnect: the bar is cleared, and a summary that comes late for an earlier call stays off it. */
    private fun newSummarySession() { summarySession.restart(); dismissSummary() }
    // Each finished call's summary, as an app would send it to its analytics. The demo shows it in the timeline and in a bar.
    init { session.scope.launch { LokalCallingSdk.callSummaries.collect {
        DemoTimeline.answer("call summary", JsonPrimitive(it.toString()), it.error == null, callId = it.callId)
        // The same as JSON on one log line, which tools/compare_call.py reads from both phones.
        DemoTimeline.answer("call summary json", it.logJson(), it.error == null, callId = it.callId)
        if (summarySession.has(it.callId)) shownSummary.value = it
    } } }
    // Every call the app sees, so one from before a disconnect is known when its summary comes late.
    init { session.scope.launch { LokalCallingSdk.currentCall.collect { call -> call?.let { summarySession.saw(it.callId) } } } }
    // The call in progress, read every two seconds, for the call screen's live graphs.
    init { session.scope.launch { LiveStats.follow() } }
    // Its state changes, as they happen, for the live call log.
    init { session.scope.launch { LiveStats.followLog() } }
    // What the backend sent the app over the provider's connection, shown as it came.
    init { session.scope.launch { LokalCallingSdk.backendMessages.collect { DemoTimeline.answer("backend message", it.body, good = true) } } }

    // The provider to test.

    val configurationError: String? get() = provider.configurationError
    /** The provider on screen: the first one picked. */
    val selectedProvider: StateFlow<String> = DemoProviders.selection.map { it.id }
        .stateIn(session.scope, SharingStarted.Eagerly, DemoProviders.selected.id)
    /** The providers this phone signs in to, by ID, in the order they were picked. None: nothing can connect. */
    val pickedProviders: StateFlow<List<String>> = DemoProviders.picked.map { picked -> picked.map { it.id } }
        .stateIn(session.scope, SharingStarted.Eagerly, DemoProviders.picked.value.map { it.id })
    /** Every provider the demo has, with why it can't be used in this build, if it can't. */
    val providerChoices: List<ProviderChoice> get() = DemoProviders.all.map { ProviderChoice(it.id, it.name, it.configurationError) }
    /** Called with the picked providers after the tester changes them, so the platform can save them for [restoreProvider]. */
    var onProviderChanged: ((String) -> Unit)? = null
    /** After a restart, before [restoreUser]: the providers picked last. */
    fun restoreProvider(saved: String?) {
        val ids = readPick(saved, DemoProviders.all.map { it.id })
        DemoProviders.pick(ids)
        ids.firstOrNull()?.let { DemoProviders.select(it) }
        backendSettings.providerChanged()
    }
    /**
     * Picks the provider with [id], or drops it if it was picked. Only between connections. The first one picked is
     * the one on screen. The setup, test data and last user belong to it, so when it changes they start again from
     * the new one's defaults.
     */
    fun toggleProvider(id: String) {
        if (LokalCallingSdk.connections.value.values.any { it.state != ConnectionState.DISCONNECTED && it.state != ConnectionState.CLOSED }) {
            message.value = DemoStatus("Disconnect before changing the providers."); return
        }
        val ids = toggledPick(pickedProviders.value, id)
        DemoProviders.pick(ids)
        // The backup switch is only on screen with two providers.
        if (ids.size < 2 && backendSettings.backup.value) backendSettings.setBackup(false)
        onProviderChanged?.invoke(savedPick(ids))
        DemoTimeline.answer("providers", JsonPrimitive(ids.joinToString().ifEmpty { "none" }), true)
        val first = ids.firstOrNull() ?: return
        if (!DemoProviders.select(first)) return
        setup.clear()
        session.documents.resetAll()
        session.callConfig = null
        backendSettings.providerChanged()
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
        optionsNow.value = LokalCallingSdk.options
        DemoTimeline.command("configure { startOnSpeaker = $enabled }", null, JsonPrimitive(onSpeaker.value))
    }
    private val optionsNow = MutableStateFlow(LokalCallingSdk.options)
    /** The SDK's app-wide options, as it holds them now. */
    val callOptions = optionsNow.asStateFlow()
    private fun optionSet(name: String, value: Boolean) { optionsNow.value = LokalCallingSdk.options; DemoTimeline.command("configure { $name = $value }", null, JsonPrimitive(value)) }
    /** Whether an incoming call rings while the app is on screen. */
    fun setForegroundRinging(on: Boolean) { LokalCallingSdk.configure { foregroundRingingEnabled = on }; optionSet("foregroundRingingEnabled", on) }
    /** Whether a call ends when the user swipes the app away. */
    fun setEndCallWhenAppClosed(on: Boolean) { LokalCallingSdk.configure { endCallWhenAppClosed = on }; optionSet("endCallWhenAppClosed", on) }
    /** Whether the call's notification has a hang-up button. */
    fun setHangUpInNotification(on: Boolean) { LokalCallingSdk.configure { showHangUpInNotification = on }; optionSet("showHangUpInNotification", on) }
    /** The app's call step handler and the backend's `call_step_mode`. */
    val acceptCheck = AcceptCheck(session)
    /** The app's call summary uploader, and how the demo's backend answers it. */
    val summaryUpload = SummaryUpload(session)
    private val ring = MutableStateFlow(LokalCallingSdk.options.ringtone)
    /** The SDK's saved ringtone: null for the phone's. */
    val ringtone = ring.asStateFlow()
    /** Rings with [TEST_RINGTONE], or with the phone's ringtone. */
    fun setTestRingtone(enabled: Boolean) {
        LokalCallingSdk.configure { ringtone = TEST_RINGTONE.takeIf { enabled } }; ring.value = LokalCallingSdk.options.ringtone
        optionsNow.value = LokalCallingSdk.options
        DemoTimeline.command("configure { ringtone = ${ring.value} }", null, JsonPrimitive(ring.value))
    }
    val currentCall = LokalCallingSdk.currentCall
    val state = currentCall.flatMapLatest { it?.state ?: flowOf(CallState()) }
        .stateIn(session.scope, SharingStarted.Eagerly, currentCall.value?.state?.value ?: CallState())
    /** The current call's caller, as the SDK shows it: the ring push's name and photo, else the metadata's name. */
    val caller = currentCall.flatMapLatest { it?.caller ?: flowOf(Caller()) }
        .stateIn(session.scope, SharingStarted.Eagerly, currentCall.value?.caller?.value ?: Caller())
    /**
     * The session's connection, which the screens follow: the provider on screen's, or another picked provider's
     * while that one is offline. So a phone signed in to one provider of two still reaches the lobby.
     */
    val connection = combine(LokalCallingSdk.connections, DemoProviders.selection, DemoProviders.picked) { all, selected, picked -> sessionConnection(all, selected, picked) }
        .stateIn(session.scope, SharingStarted.Eagerly, sessionConnection(LokalCallingSdk.connections.value, provider, DemoProviders.picked.value))
    private fun sessionConnection(all: Map<CallingProvider, ProviderConnection>, selected: DemoProvider, picked: List<DemoProvider>): ProviderConnection {
        val own = all[selected.provider] ?: ProviderConnection()
        if (own.ready) return own
        // One that is online comes before one still on its way.
        val others = picked.mapNotNull { all[it.provider] }
        return others.firstOrNull { it.ready } ?: own.takeIf { it.connecting } ?: others.firstOrNull { it.connecting } ?: own
    }
    /** Each picked provider's connection, in the order picked, for the lobby's call buttons. */
    val connections: StateFlow<List<ProviderStatus>> = combine(LokalCallingSdk.connections, DemoProviders.selection, DemoProviders.picked) { all, selected, picked -> statuses(all, selected, picked) }
        .stateIn(session.scope, SharingStarted.Eagerly, statuses(LokalCallingSdk.connections.value, provider, DemoProviders.picked.value))
    private fun statuses(all: Map<CallingProvider, ProviderConnection>, selected: DemoProvider, picked: List<DemoProvider>) =
        picked.map { ProviderStatus(it.name, all[it.provider] ?: ProviderConnection(), it === selected, it.configurationError, it.provider) }
    internal val status = session.message.asStateFlow()
    init { session.scope.launch { combine(state, connection) { call, listener -> call.displayStatus(listener) }.collect { message.value = it } } }
    init { session.scope.launch { connection.collect { connectedOptions.connectionChanged(it.state) } } }

    /** Connects again as the last connected user, so that changed connect data, such as the step mode, applies. */
    fun reconnect() { session.callConfig?.let(::connect) ?: DemoTimeline.answer("reconnect", JsonPrimitive("No user has connected yet."), false) }
    fun connect(selection: DemoSetup) {
        if (session.disposed) return
        // A call ended by a disconnect or a shutdown sends its summary after it. No session starts with an old one.
        newSummarySession()
        session.scope.launch {
            val config = session.freshConfig(selection) ?: return@launch
            session.form.fill(config)
            session.callConfig = config
            onUserConnected?.invoke(config.userId)
            // Asks for the microphone early, as an app may. Connecting doesn't need it, so the demo connects
            // whatever the answer. If it's still missing, the SDK asks again when calling or answering.
            inspector.requestMicrophone()
            val connectData = session.connectDocument(config, "connect()") ?: return@launch
            // Read as an app does, where the backend's answer arrives.
            val request = readConnectData(connectData, "connect()") ?: return@launch
            val result = try { connectWith(request, connectData) } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    inspector.connected(SdkExchange(null, JsonPrimitive(failureText("connect()", e))))
                    DemoTimeline.threw("connect()", null, e); return@launch
                }
            result.error?.let { message.value = DemoStatus(it.message, isError = true) }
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
        message.value = DemoStatus("The connect data can't be read, so $call wasn't sent: ${e.message}", isError = true)
        null
    }
    /** Automatic requests get new tokens from the provider; manual ones keep the entered tokens. */
    private suspend fun tokenAnswer(request: CredentialRequest): JsonObject? {
        // The request names its provider: each has its own backend and its own setup for the user.
        val asked = DemoProviders.of(request.provider) ?: return null
        if (asked.id in session.badTokens.value) return asked.invalidTokenAnswer.also { DemoTimeline.token(request, it) }
        if (asked !== provider) return otherTokenAnswer(asked, request)
        val connected = session.callConfig ?: return null
        val renewal = backendSettings.tokenRenewal.value
        when (renewal.answer) {
            TokenAnswer.FRESH -> Unit
            TokenAnswer.NOTHING -> return JsonObject(emptyMap()).also { DemoTimeline.token(request, it) }
            TokenAnswer.INVALID -> return provider.invalidTokenAnswer.also { DemoTimeline.token(request, it) }
            TokenAnswer.ERROR -> IllegalStateException("The demo is set to fail token requests (Inspector, State, Token answers).")
                .also { DemoTimeline.threw("token answer", request.toJsonObject(), it, unexpected = false) }.let { throw it }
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
        catch (e: Exception) { DemoTimeline.threw("token answer", request.toJsonObject(), e, unexpected = false); throw e }
    }
    /** A token answer for a provider other than the selected one. It has no test document, so the answer is never edited. */
    private suspend fun otherTokenAnswer(asked: DemoProvider, request: CredentialRequest): JsonObject? {
        // Only the connected user's own setup is used. A provider with none kept starts from its defaults.
        val connected = session.callConfig?.let { session.configFor(asked, it) } ?: return null
        val renewal = backendSettings.tokenRenewal.value
        when (renewal.answer) {
            TokenAnswer.FRESH -> Unit
            TokenAnswer.NOTHING -> return JsonObject(emptyMap()).also { DemoTimeline.token(request, it) }
            TokenAnswer.INVALID -> return asked.invalidTokenAnswer.also { DemoTimeline.token(request, it) }
            TokenAnswer.ERROR -> IllegalStateException("The demo is set to fail token requests (Inspector, State, Token answers).")
                .also { DemoTimeline.threw("token answer", request.toJsonObject(), it, unexpected = false) }.let { throw it }
        }
        return try {
            val fresh = asked.backend.answer(request, connected, renewal.lifetimeSeconds ?: asked.backend.lifetimeSeconds)
            if (asked.sameSettings(fresh, connected)) session.otherConfigs[asked.id] = fresh
            asked.tokenAnswer(fresh).also { DemoTimeline.token(request, it) }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DemoTimeline.threw("token answer", request.toJsonObject(), e, unexpected = false); throw e }
    }
    /** For the SDK's own connects, with no screen open: the last connected user's connect document. */
    private suspend fun connectRequestForLastUser(): ConnectRequest? {
        // With no provider picked there is nothing to sign in to. No data tells the SDK the user is logged out.
        if (DemoProviders.picked.value.isEmpty()) return null
        val config = session.callConfig?.let { session.freshConfig(it) } ?: return null
        session.callConfig = config
        val data = session.connectDocument(config, "connect() by the SDK") ?: return null
        // A parse failure here is the SDK's to report, as for any app.
        return ConnectRequest.fromJson(data).also {
            connectedOptions.handedOver(data)
            DemoTimeline.answer("connect data for the SDK", it.toJson(), true)
        }
    }
    /** Calls the partner on [provider], as a backend that picked it for this call would. */
    fun call(provider: CallingProvider) { session.router.routing = CallRouting.Only(provider); call() }
    /** Calls the partner on the provider the backend's own split picks. */
    fun callAsBackendPicks() { session.router.routing = CallRouting.Split(backendSettings.splitPercent.value); call() }

    /**
     * Calls the partner on the provider the last routing gives: new credentials, then whatever the backend makes for
     * a call (a room, say), then `call()`.
     */
    @OptIn(ThrowsInvalidBackendData::class)
    fun call() {
        if (session.disposed) return
        val last = session.callConfig ?: return
        // The backend picks the provider for each call; the app only passes its answer on.
        val callId = newCallId()
        val picked = session.router.newCall(callId)
        val target = DemoProviders.of(picked) ?: run { message.value = DemoStatus("The demo has no ${picked.code} provider.", isError = true); return }
        session.scope.launch { makeCall(target, callId, last) }
    }

    /** A fresh call ID for every attempt, a backup call included. */
    private fun newCallId() = "demo-${Random.nextLong().toULong()}"

    /**
     * Makes the call [callId] on [target] for [last]'s user. The selected provider uses the form's setup and the call
     * document, edits included. Another provider uses its own setup for the same user, and its default call data.
     */
    @OptIn(ThrowsInvalidBackendData::class)
    private suspend fun makeCall(target: DemoProvider, callId: String, last: DemoSetup) {
        val own = target === provider
        val steps = session.backendSteps
        val selected = if (own) (session.freshConfig(last) ?: return).also { session.callConfig = it; session.form.fill(it) }
            else session.issueFor(target, last) { message.value = DemoStatus(target.configurationError ?: "Couldn't get ${target.name} credentials: $it", isError = true) } ?: return
        val prepared = if (!target.backend.capabilities.preparesCalls) selected else {
            message.value = DemoStatus("Making the call on ${target.name}…")
            if (own) steps.set(BackendStep.Kind.CALL, BackendStep.State.RUNNING, "Making a room…")
            steps.run("prepare call", selected.toJson(), { why ->
                message.value = DemoStatus("Couldn't prepare the call: $why", isError = true)
                if (own) steps.set(BackendStep.Kind.CALL, BackendStep.State.FAILED, why)
            }, job = { target.backend.prepareCall(selected) }, output = { it.toJson() })?.also {
                if (own) steps.set(BackendStep.Kind.CALL, BackendStep.State.DONE, "Made for the last call")
            } ?: return
        }
        val data = if (own) session.readOrReport(TestDocument.CALL, prepared, "call()") ?: return
            else TestDocument.CALL.read(TestDocument.CALL.defaultFor(target, prepared))
        // What the backend answers: the call ID, the provider it picked, and the call document.
        // Both come after the document: an edit can't replace them, or the backup call would lose track of this one, or
        // call again on the provider that failed.
        val callData = JsonObject(data + ("provider" to JsonPrimitive(target.provider.code)) + ("call_id" to JsonPrimitive(callId))).let { made ->
            // The provider's last word on its own data, such as a room for this call alone.
            val providerData = (made["provider_data"] as? JsonObject)?.let { target.forCall(it, callId, prepared) } ?: return@let made
            JsonObject(made + ("provider_data" to if (target.id in session.badTokens.value) withBadTokens(providerData, target.invalidTokenAnswer) else providerData))
        }
        // The push that wakes the other phone. It goes out once the call rings.
        pushes.callMade(callData, callerId = selected.userId)
        // Passed on as an app does, where the backend's answer arrives.
        val handle = try { LokalCallingSdk.call(callData) } catch (e: InvalidBackendDataException) {
            pushes.callNotMade(callData)
            DemoTimeline.notSent("call()", "Call data", e.message.orEmpty())
            message.value = DemoStatus("The call data can't be read, so no call started: ${e.message}", isError = true)
            return
        }
        val output = buildJsonObject { put("handle", handle.callId) }
        inspector.called(SdkExchange(callData, output))
        DemoTimeline.command("call()", callData, output, callId = handle.callId)
    }

    /** The calls that connected, so a call that drops later gets no backup. */
    private val connectedCalls = mutableSetOf<String>()

    /**
     * Plays the backend's backup: when a call it made fails on its provider before connecting, it makes a new call,
     * with a new call ID, on the other provider. The SDK never does this itself. The failed call's cancel push has
     * already gone out by now, so the other phone stops ringing the old call.
     */
    private fun backUp(event: CallingEvent) {
        val status = when (event) {
            is CallingEvent.CallConnected -> { connectedCalls += event.callId; return }
            is CallingEvent.CallEnded -> CallStatus.Ended(event.reason)
            is CallingEvent.CallFailed -> CallStatus.Failed(event.error)
            else -> return
        }
        val finished = FinishedCall(event.callId, connectedCalls.remove(event.callId), status)
        // A backup needs a second picked provider to call on.
        if (DemoProviders.picked.value.size < 2) return
        val callId = newCallId()
        val target = session.router.backupCall(finished, callId)?.let { DemoProviders.of(it) }?.takeIf { it in DemoProviders.picked.value } ?: return
        val user = session.callConfig ?: return
        DemoTimeline.answer("backup call", JsonPrimitive("${event.callId} failed on ${event.call.provider.code}; calling again on ${target.provider.code} as $callId"), true, callId = callId)
        session.scope.launch {
            // Said first: a backup call that can't be made then writes its own error over this.
            message.value = DemoStatus("The call failed on ${event.call.provider.code}. The backend called again on ${target.provider.code}.")
            makeCall(target, callId, user)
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
        // The call's own provider, which need not be the one on screen.
        val backend = (DemoProviders.of(call.context.call.provider) ?: return).backend
        session.scope.launch {
            session.backendSteps.run("end call", JsonPrimitive(call.callId), { why -> message.value = DemoStatus("The backend couldn't end the call: $why", isError = true) },
                job = { backend.endCall(call.callId, call.context.call.providerData) }, output = { it })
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
        if (call == null) { message.value = DemoStatus("Call is no longer active."); return }
        if ((call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING) session.command("reject()", callId = id) { call.reject() }
        else session.command("hangup()", callId = id) { call.hangup() }
    }

    // Disconnecting and shutting down.

    fun cancelConnection() = disconnect()
    /** Like logging out, of every provider: the SDK stops reconnecting by itself until the next connect. */
    fun disconnect() {
        connectedOptions.cleared()
        newSummarySession()
        // Every picked one, even one that is offline: the SDK may still be trying to sign it in. Another only when it's signed in or on its way.
        val up = LokalCallingSdk.connections.value.filterValues { it.state != ConnectionState.DISCONNECTED && it.state != ConnectionState.CLOSED }.keys
        val picked = DemoProviders.picked.value.map { it.provider }
        DemoProviders.all.map { it.provider }.distinct().filter { it == provider.provider || it in picked || it in up }.forEach { each ->
            session.command("disconnect(${each.code})") { LokalCallingSdk.disconnect(each) }
        }
    }
    /** Leaving the app stops a running device smoke test. Calls and the connection carry on. */
    fun onBackground() { smoke?.cancel() }
    /** Back in the app, for example from its settings: the permissions may have changed there. */
    fun onForeground() = inspector.refreshPermissions()
    fun dispose() {
        if (session.disposed) return
        inspector.setGameSound(false)
        session.disposed = true; session.form.clear(); session.callConfig = null; session.otherConfigs.clear(); session.scope.cancel(); LokalCallingSdk.shutdown()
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
        val connectData = session.connectDocument(config, "connect()") ?: return null
        val request = readConnectData(connectData, "connect()") ?: return null
        return (connectWith(request, connectData) as? ConnectResult.Applied)?.providers?.get(provider.provider)
    }
}

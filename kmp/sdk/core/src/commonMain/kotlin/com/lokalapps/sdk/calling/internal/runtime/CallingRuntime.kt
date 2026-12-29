package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.internal.audio.*
import com.lokalapps.sdk.calling.internal.microphone.*
import com.lokalapps.sdk.calling.internal.phonecalls.*
import com.lokalapps.sdk.calling.internal.ringing.*
import com.lokalapps.sdk.calling.internal.summaries.*
import com.lokalapps.sdk.core.permissions.PermissionState
import com.lokalapps.sdk.core.logging.Log
import kotlin.concurrent.Volatile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Routes requests to providers, allows one call at a time and connects providers.
 * Each [RuntimeCall] manages its own call; providers own everything behind it.
 * Runtime state is confined to [scope]'s dispatcher.
 *
 * Sections, in order: providers, connections, background ringing, outgoing calls, incoming calls, the active call, shutdown.
 */
internal class CallingRuntime(
    private val scope: CoroutineScope,
    /** Where finished calls' summaries wait for the app's uploader. */
    summaryFiles: SummaryFiles,
    private val microphone: SystemMicrophone = platformMicrophone,
    private val phoneCalls: PhoneCalls = platformPhoneCalls,
    private val audioLog: AudioLog = platformAudioLog,
    private val incomingAlerts: () -> IncomingCallAlerts? = { PlatformIncomingCallAlerts.current },
    private val backgroundRinging: () -> Boolean = ::platformCanRingInBackground,
    private val backgroundAudio: () -> BackgroundAudio? = { PlatformBackgroundAudio.current },
    private val wallMillis: () -> Long = ::systemWallMillis,
    private val elapsedMillis: () -> Long = ::systemElapsedMillis,
) {
    private val providers = ProviderRegistry()

    /** The call [currentCall] shows the app: the active call, or else the last one to finish. */
    private val shown = MutableStateFlow<RuntimeCall?>(null)
    val currentCall: StateFlow<CallHandle?> = shown.asStateFlow()

    // Unbounded so tryEmit never drops for a slow subscriber; a call yields only a few lifecycle events.
    private val notifications = MutableSharedFlow<CallingEvent>(extraBufferCapacity = Channel.UNLIMITED)
    val events = notifications.asSharedFlow()
    private val summaries = MutableSharedFlow<CallSummary>(extraBufferCapacity = Channel.UNLIMITED)
    val callSummaries = summaries.asSharedFlow()
    private val summaryLosses = SummaryLosses()
    private val summarySync = CallSummarySync(
        CallSummaryStore(summaryFiles, wallMillis) { dropped ->
            Log.w { "A stored call summary was dropped: $dropped" }
            summaryLosses.note(dropped)
        },
        scope, callInProgress = { active != null }, losses = summaryLosses,
    )
    private val liveQuality = MutableStateFlow<CallQuality?>(null)
    val liveCallQuality: StateFlow<CallQuality?> = liveQuality.asStateFlow()
    private val liveStats = MutableStateFlow<JsonObject?>(null)
    val liveProviderStats: StateFlow<JsonObject?> = liveStats.asStateFlow()
    private val liveStatsJson = MutableStateFlow<String?>(null)
    /** [liveProviderStats] as JSON text, set with it. */
    val liveProviderStatsJson: StateFlow<String?> = liveStatsJson.asStateFlow()
    private fun setLiveStats(stats: JsonObject?) { liveStats.value = stats; liveStatsJson.value = stats?.toString() }
    private val fromBackend = MutableSharedFlow<BackendMessage>(extraBufferCapacity = Channel.UNLIMITED)
    /**
     * Messages from the backend that came while nobody listened, as when a push started the app and its own code
     * isn't running yet. The first listener gets them, in order, and then they're gone: a later listener gets only
     * what comes after. The newest [KEPT_BACKEND_MESSAGES] are kept, and a provider's are dropped when it's
     * disconnected, so one user's messages never reach the next.
     */
    private val keptFromBackend = ArrayDeque<BackendMessage>()
    // Each listener takes what was kept as it starts, before anything live, so only one listener gets them: the
    // first to ask. A listener is counted before it asks, so a message never falls between kept and live.
    val backendMessages: SharedFlow<BackendMessage> = fromBackend.onSubscription {
        withContext(confined) { takeKept() }.forEach { emit(it) }
    }

    /** Hands a backend message to the app's listeners, or keeps it for the first one. */
    private fun passOn(message: BackendMessage) {
        if (fromBackend.subscriptionCount.value > 0) { fromBackend.tryEmit(message); return }
        if (message.provider in disconnected) {
            Log.i { "Nobody listens to the backend's messages, and ${message.provider.code} was disconnected and isn't connected again yet; not kept: body=${message.body}" }
            return
        }
        keptFromBackend.addLast(message)
        if (keptFromBackend.size > KEPT_BACKEND_MESSAGES) {
            val dropped = keptFromBackend.removeFirst()
            Log.w { "Nobody listens to the backend's messages, and $KEPT_BACKEND_MESSAGES are kept already; dropped the oldest: provider=${dropped.provider.code}, body=${dropped.body}" }
        }
    }

    private fun takeKept(): List<BackendMessage> {
        if (keptFromBackend.isEmpty()) return emptyList()
        Log.i { "Giving the first listener the ${keptFromBackend.size} backend message(s) kept for it" }
        return keptFromBackend.toList().also { keptFromBackend.clear() }
    }

    /** Drops the kept messages of [provider], or of every provider. */
    private fun forgetKept(provider: CallingProvider? = null) {
        val before = keptFromBackend.size
        keptFromBackend.removeAll { provider == null || it.provider == provider }
        if (keptFromBackend.size != before) Log.i { "Dropped ${before - keptFromBackend.size} kept backend message(s): ${provider?.code ?: "every provider"} was disconnected" }
    }

    // Commands hop onto the runtime dispatcher but stay cancellable by their caller.
    private val confined = scope.coroutineContext.minusKey(Job)

    private val connectionStates = MutableStateFlow<Map<CallingProvider, ProviderConnection>>(emptyMap())
    val connections = connectionStates.asStateFlow()
    @Volatile private var credentialProvider: CallingCredentialProvider? = null
    private val acceptCheck = AcceptCheck(scope)
    /** Each provider's settings from its latest applied connect data. */
    private val appliedSettings = mutableMapOf<CallingProvider, CallingSettings>()
    /**
     * Counts each provider's connects and disconnects as they start. A connect that ends after a newer one started
     * doesn't keep its settings: a provider may answer them out of order.
     */
    private val connectTurns = mutableMapOf<CallingProvider, Int>()
    /**
     * Providers that were disconnected and haven't connected again yet. A message one still passes on is the old
     * user's, and isn't kept: a slow disconnect can't leak it to the next user. Only a connect the provider accepted
     * ends it, because until then the provider may still be passing on the old connection's messages.
     */
    private val disconnected = mutableSetOf<CallingProvider>()
    /** How many times each provider was told to disconnect, so a connect can tell whether one came after it began. */
    private val disconnects = mutableMapOf<CallingProvider, Int>()
    private fun disconnecting(provider: CallingProvider) {
        nextConnectTurn(provider)
        disconnects[provider] = (disconnects[provider] ?: 0) + 1
        disconnected += provider
        forgetKept(provider)
    }
    private fun nextConnectTurn(provider: CallingProvider): Int = ((connectTurns[provider] ?: 0) + 1).also { connectTurns[provider] = it }

    // Three call slots with different lifetimes; don't merge them.

    /** The call blocking all others until it finishes. */
    private var active: RuntimeCall? = null

    /** The call whose audio is being kept alive in the background, if any. */
    private var keptAlive: RuntimeCall? = null

    /** Outgoing calls not yet handed to a provider, for example waiting on the microphone prompt. */
    private val starting = mutableSetOf<RuntimeCall>()

    /** The latest ring pushes, by call ID, for their caller's name and photo: the push may come before its call. */
    private val ringPushes = linkedMapOf<String, CallPush>()

    /** When each of the latest ring pushes first arrived, by [elapsedMillis] and call ID, for the call's summary. */
    private val pushArrivals = linkedMapOf<String, Long>()

    /** The IDs of the last calls to finish here: a ring push for one of them comes too late to ring. */
    private val finishedCalls = linkedSetOf<String>()
    /**
     * The provider each of the latest call IDs belongs to: the first one a ring push named or a call came over. A call
     * stays on one provider for its whole life, so a push or a ring for its ID from another provider is dropped.
     */
    private val callOwners = linkedMapOf<String, CallingProvider>()

    /**
     * Whether [callId] is [provider]'s: no other provider had it first. A new ID becomes [provider]'s. A ring or push
     * from the wrong provider is the backend's mistake, and is reported: [what] names it.
     */
    private fun owns(provider: CallingProvider, callId: String, what: String): Boolean {
        val owner = callOwners[callId]
        if (owner == null) {
            callOwners[callId] = provider
            // The oldest goes, but never a live call's: its ID must stay its provider's until it ends.
            if (callOwners.size > MAX_CALL_OWNERS) {
                val live = setOfNotNull(active?.callId, keptAlive?.callId) + starting.map { it.callId }
                callOwners.keys.firstOrNull { it !in live }?.let(callOwners::remove)
            }
            return true
        }
        if (owner == provider) return true
        Log.unexpected("call_id_on_two_providers", mapOf("call_id" to callId, "provider" to provider.code, "owner" to owner.code, "what" to what)) {
            "Dropped a $what: the call is ${owner.code}'s, and this came over ${provider.code}, callId=$callId"
        }
        return false
    }

    /** Whether a call already rang with no platform ringing plugged in; that's reported once. */
    private var reportedNoRinging = false
    /** When a call last ended here, by [elapsedMillis]. Its audio may still be recording for a moment after. */
    private var lastCallEndedAt: Long? = null

    /** How many of the app's connects are asking for data or applying it now. The SDK's own connect waits for them. */
    private val appConnects = MutableStateFlow(0)
    private val autoConnect = AutoConnect(scope, connections, { apply(it, onlyThoseDown = true) }, { providers.configurable() }, appConnects).also { it.start() }

    /**
     * Changes the latest connect data makes to a provider with a call in progress, applied when the call ends:
     * the provider's new data, or null to disconnect it.
     */
    private val afterCall = mutableMapOf<CallingProvider, Pair<ProviderConnect, CallingSettings>?>()

    // Providers: registration, status and app-wide settings.

    fun register(handler: CallingProviderHandler) {
        if (!providers.register(handler)) return
        tellStartOnSpeaker(handler, startOnSpeaker)
        Log.d { "Registered provider ${handler.provider.code}" }
        // Listening at once: the provider keeps neither invitations nor messages, so one sent before this ran would be lost.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { handler.incomingCalls.collect { receiveInvitation(handler.provider, it) } }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            handler.pushedCallsNotRinging.collect { callId ->
                // Only a push this runtime holds, for this provider. A call that rings here after all is left alone.
                val push = ringPushes[callId]?.takeIf { it.provider == handler.provider } ?: return@collect
                if (active?.let { it.callId == callId && it.ringing } == true) return@collect
                pushCantRing(push, "${handler.provider.code} says the call is over")
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            handler.backendMessages.collect {
                Log.i { "Message from the backend: provider=${handler.provider.code}, body=$it" }
                passOn(BackendMessage(handler.provider, it))
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            handler.connection.collect { status -> connectionStates.update { it + (handler.provider to status) } }
        }
    }

    fun registerUnavailable(provider: CallingProvider, reasonCode: String, reasonMessage: String, metadata: ProviderMetadata) =
        providers.registerUnavailable(provider, reasonCode, reasonMessage, metadata)

    fun providerStatus(): ProviderStatusReport = providers.status()

    fun configurableProviders(): ConfigurableProviders = providers.configurable()

    /** App-wide: whether new calls start on the speaker. Given to every provider. */
    @Volatile var startOnSpeaker = false
        set(value) {
            field = value
            providers.registered.forEach { tellStartOnSpeaker(it, value) }
        }

    private fun tellStartOnSpeaker(handler: CallingProviderHandler, enabled: Boolean) {
        try {
            handler.setStartOnSpeaker(enabled)
        } catch (e: Exception) {
            Log.unexpected("provider_start_on_speaker_threw", mapOf("provider" to handler.provider.code), e) { "Provider setStartOnSpeaker threw: provider=${handler.provider.code}" }
        }
    }

    // Connections: the app's connect and disconnect, the SDK's own connects, and credentials.

    fun setConnectRequestProvider(provider: ConnectRequestProvider?) {
        Log.i { "Connect request provider ${if (provider == null) "removed" else "set"}" }
        autoConnect.setProvider(provider)
    }

    fun setCredentialProvider(provider: CallingCredentialProvider?) { credentialProvider = provider }

    /** Whether finished calls' summaries are kept for an uploader, also before the app has set one in this run. */
    fun keepCallSummaries(keep: Boolean) { scope.launch { summarySync.keeping = keep } }
    fun setCallSummaryUploader(uploader: CallSummaryUploader?) {
        Log.i { "Call summary uploader ${if (uploader == null) "removed" else "set"}" }
        scope.launch { summarySync.setUploader(uploader) }
    }
    fun setCallStepHandler(handler: CallStepHandler?) {
        Log.i { "Call step handler ${if (handler == null) "removed" else "set"}" }
        acceptCheck.handler = handler
    }

    /**
     * The app's connect: asks the app for the backend's latest data and applies it. Unless [forceFetchConfig], it
     * skips that when every provider the latest data lists is already connected.
     */
    suspend fun connect(forceFetchConfig: Boolean = false): ConnectResult = withContext(confined) {
        if (!forceFetchConfig) autoConnect.allConnected()?.let { connected ->
            Log.i { "Connect skipped: every provider the latest connect data lists is connected: ${connected.map { it.code }}" }
            // An app may call connect() each time it comes to the front: what waits gets its try then too.
            summarySync.start()
            return@withContext ConnectResult.Applied(connected.associateWith { ProviderOutcome.Online })
        }
        val snapshot = autoConnect.source
        val source = snapshot.provider ?: return@withContext noData(CallingErrorCode.INVALID_STATE, "No connect request provider is set.")
        appConnects.update { it + 1 }
        try { appConnect(source, snapshot) } finally { appConnects.update { it - 1 } }
    }

    /** The app's connect, once it has [source] to ask. */
    private suspend fun appConnect(source: ConnectRequestProvider, snapshot: AutoConnect.Source): ConnectResult {
        Log.i { "Connecting: asking the app for connect data" }
        val asked = autoConnect.stops
        val request = try { source.connectRequestInTime(providers.configurable()) }
            catch (e: CancellationException) { throw e }
            catch (e: ConnectDataTimeout) { return noData(CallingErrorCode.TIMEOUT, e.message.orEmpty()) }
            catch (e: InvalidBackendDataException) {
                Log.unexpected("unreadable_connect_data", throwable = e) { "The connect data can't be read: ${e.message}" }
                return ConnectResult.NoData(CallingError(CallingErrorCode.INVALID_CONFIGURATION, "The connect data can't be read: ${e.message}"))
            }
            catch (e: Exception) {
                Log.e(throwable = e) { "Connect request provider threw" }
                return noData(CallingErrorCode.PROVIDER_FAILURE, "The connect request provider failed: ${e.message}")
            }
            ?: return noData(CallingErrorCode.INVALID_STATE, "The connect request provider gave no data, for example because the user is logged out.")
        Log.d { "The app gave connect data: $request" }
        // A logout meanwhile: applying the data would sign the user back in.
        if (autoConnect.stops != asked || autoConnect.source !== snapshot) {
            return noData(CallingErrorCode.INVALID_STATE, "The app disconnected, shut down or replaced its connect request provider while the data was coming, so it wasn't applied.")
        }
        reportUnknownProviders(request)
        autoConnect.appConnecting(request)
        return ConnectResult.Applied(apply(request), request.unknownProviders).also {
            Log.i { "Connect done: $it" }
            // A login is a good moment to send what waited: the app's own session is likely fresh too.
            summarySync.start()
        }
    }

    private fun noData(code: CallingErrorCode, message: String) =
        ConnectResult.NoData(CallingError(code, message)).also { Log.w { "Not connecting: $message" } }

    /**
     * Makes [request] the full set of providers the user is on: each listed provider connects or takes its new
     * data, and a connected provider it doesn't list is disconnected. A provider with a call in progress gets its
     * change when the call ends. Used by the app's connect and the SDK's own. Runs on the runtime dispatcher.
     *
     * [onlyThoseDown] is the SDK's own connect: it is made for a provider that is down, so a listed provider that
     * is connected, or on its way, keeps the data it has. Its new data would only be a newer token, and a provider
     * that logs in again for one would drop its connection, and a ring with it, each time another provider retries.
     */
    private suspend fun apply(request: ConnectRequest, onlyThoseDown: Boolean = false): Map<CallingProvider, ProviderOutcome> = coroutineScope {
        val listed = request.providers.map { it.provider }.toSet()
        autoConnect.listed(listed)
        val listedTwice = request.providers.groupingBy { it.provider }.eachCount().filterValues { it > 1 }.keys
        val dropped = providers.registered.map { it.provider }.filter { it !in listed && (online(it) || it in afterCall) }
        val updates = request.providers.distinctBy { it.provider }.map { entry ->
            entry.provider to async {
                if (onlyThoseDown && online(entry.provider)) {
                    // Listed again: a disconnect that waited for the call's end is off. New data that waited stays.
                    if (entry.provider in afterCall && afterCall[entry.provider] == null) afterCall.remove(entry.provider)
                    Log.d { "Left as it is: provider=${entry.provider.code} is connected" }
                    ProviderOutcome.Online
                }
                else update(entry, request.settings, entry.provider in listedTwice)
            }
        }
        val drops = dropped.map { provider -> provider to async { drop(provider) } }
        (updates + drops).associate { (provider, pending) -> provider to pending.await() }
    }

    private fun online(provider: CallingProvider) = connections.value[provider]?.state.let {
        it == ConnectionState.CONNECTING || it == ConnectionState.CONNECTED || it == ConnectionState.RECONNECTING
    }

    /** Connects [entry]'s provider, or gives it new data. If its call in progress stops that, it waits for the call to end. */
    private suspend fun update(entry: ProviderConnect, settings: CallingSettings, listedTwice: Boolean): ProviderOutcome {
        // Only a connect that reaches the provider takes a turn: one refused before that changes nothing there.
        val reachesProvider = !listedTwice && providers[entry.provider] != null
        val turn = if (reachesProvider) nextConnectTurn(entry.provider) else connectTurns[entry.provider]
        val disconnectsBefore = disconnects[entry.provider]
        val result = connectProvider(entry, settings, listedTwice)
        // The provider is connected, so its messages are kept again. This holds for a connect a newer connect
        // overtook too, but not once a disconnect came after this connect began.
        if (result == CommandResult.Accepted && disconnects[entry.provider] == disconnectsBefore) disconnected -= entry.provider
        if (connectTurns[entry.provider] != turn) {
            Log.i { "A newer connect or disconnect started for ${entry.provider.code} meanwhile; this connect's settings aren't kept" }
            return when (result) {
                CommandResult.Accepted -> ProviderOutcome.Online
                is CommandResult.Rejected -> ProviderOutcome.Failed(result.error)
            }
        }
        if (result is CommandResult.Rejected && result.error.code == CallingErrorCode.PROVIDER_BUSY && active?.provider == entry.provider) {
            Log.i { "New connect data waits for the call in progress: provider=${entry.provider.code}, callId=${active?.callId}" }
            afterCall[entry.provider] = entry to settings
            return ProviderOutcome.AfterCall
        }
        afterCall.remove(entry.provider)
        if (result == CommandResult.Accepted) appliedSettings[entry.provider] = settings
        return when (result) {
            CommandResult.Accepted -> ProviderOutcome.Online
            is CommandResult.Rejected -> ProviderOutcome.Failed(result.error)
        }
    }

    /** Disconnects a provider the connect data no longer lists, once its call in progress, if any, ends. */
    private suspend fun drop(provider: CallingProvider): ProviderOutcome {
        // The turn is taken first, also when the disconnect waits for the call: an older connect still on its way
        // must not put its data over this.
        nextConnectTurn(provider)
        if (active?.provider == provider) {
            Log.i { "The connect data no longer lists ${provider.code}; disconnecting it when the call in progress ends: callId=${active?.callId}" }
            afterCall[provider] = null
            return ProviderOutcome.AfterCall
        }
        afterCall.remove(provider)
        disconnecting(provider)
        val handler = providers[provider] ?: return ProviderOutcome.Offline
        Log.i { "Disconnecting: provider=${provider.code}, the connect data no longer lists it" }
        val result = providerCommand(handler, "disconnect") { handler.disconnect() }
        return when (result) {
            CommandResult.Accepted -> ProviderOutcome.Offline
            is CommandResult.Rejected -> ProviderOutcome.Failed(result.error)
        }
    }

    /** [provider]'s call ended: applies the connect data that waited for it. */
    private fun applyAfterCall(provider: CallingProvider) {
        if (provider !in afterCall) return
        val pending = afterCall.remove(provider)
        scope.launch {
            Log.i { "The call ended: applying the latest connect data to ${provider.code}" }
            val outcome = if (pending == null) drop(provider) else update(pending.first, pending.second, listedTwice = false)
            Log.i { "Applied after the call: provider=${provider.code}, outcome=$outcome" }
        }
    }

    private suspend fun connectProvider(entry: ProviderConnect, settings: CallingSettings, listedTwice: Boolean): CommandResult {
        if (listedTwice) return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_CONFIGURATION, "Each provider may appear only once."))
        val handler = providers[entry.provider] ?: return CommandResult.Rejected(providers.unavailableError(entry.provider))
        Log.i { "Connecting: provider=${entry.provider.code}, data=${entry.providerData}, settings=$settings" }
        val result = providerCommand(handler, "connect") {
            handler.connect(entry.providerData, { data -> credentials(entry.provider, data) }, settings)
        }
        if (result is CommandResult.Rejected) Log.w { "Connect failed: provider=${entry.provider.code}, error=${result.error}" }
        else Log.i { "Connected: provider=${entry.provider.code}" }
        return result
    }

    private suspend fun credentials(provider: CallingProvider, data: JsonObject): JsonObject? {
        val source = credentialProvider ?: run {
            Log.unexpected("no_credential_provider", mapOf("provider" to provider.code, "data" to data.toString())) {
                "Credentials requested but no credential provider is set: provider=${provider.code}, data=$data"
            }
            return null
        }
        Log.d { "Asking the app for credentials: provider=${provider.code}, data=$data" }
        return try {
            val answer = source.credentials(CredentialRequest(provider, data)).data
            Log.d { "The app gave credentials: provider=${provider.code}, answer=$answer" }
            answer
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(throwable = e) { "Credential provider threw: provider=${provider.code}, data=$data" }
            null
        }
    }

    suspend fun disconnect(provider: CallingProvider): CommandResult = withContext(confined) {
        val handler = providers[provider] ?: return@withContext CommandResult.Rejected(providers.unavailableError(provider))
        Log.i { "Disconnecting: provider=${provider.code}" }
        // A logout: the user was on this provider and is on no other. Disconnecting one of two isn't one. A provider
        // whose connection dropped still counts: the user is on it until the app disconnects it.
        val logout = autoConnect.session() == setOf(provider)
        val began = wallMillis()
        // On purpose, so the SDK doesn't connect it again by itself.
        autoConnect.disconnected(provider)
        afterCall.remove(provider)
        disconnecting(provider)
        val result = providerCommand(handler, "disconnect") { handler.disconnect() }
        Log.d { "Disconnect: provider=${provider.code}, result=$result" }
        // A connect that began meanwhile is the next session. Its summaries, saved since, aren't this logout's to remove.
        if (logout) summarySync.logout(savedBy = if (autoConnect.session().isEmpty()) Long.MAX_VALUE else began)
        result
    }

    // Background ringing. Without full screen, a call ringing in the background is a call notification only.

    /** Whether a call can ring while none of the app's screens is visible. Any thread. */
    val canRingInBackground: Boolean get() = backgroundRinging()

    // Outgoing calls: admission before and after the microphone prompt.

    /**
     * The microphone for [call]'s [command] (call or accept), asking the user if it's missing. The app should have
     * settled the permission earlier, with Lokal Core's Permissions, so a call that has to ask is reported. An
     * unavailable microphone isn't: asking earlier wouldn't have helped, and Core reported what the app's build lacks.
     */
    private suspend fun microphoneFor(call: RuntimeCall, command: String): PermissionState {
        val before = microphone.state()
        if (before == PermissionState.GRANTED || before == PermissionState.UNAVAILABLE) return before
        Log.unexpected("microphone_not_ready", mapOf("command" to command, "provider" to call.provider.code, "call_id" to call.callId)) {
            "The microphone wasn't allowed before $command(): callId=${call.callId}. Ask earlier with Lokal Core's Permissions.request(Permission.Microphone)."
        }
        return withContext(confined) { microphone.request() }
    }

    fun call(request: CallRequest): CallHandle {
        val context = CallContext(request.callId, Call(request.provider, request.providerData), CallDirection.OUTGOING, request.metadata, request.callType)
        val call = newCall(context, CallPhase.PREPARING)
        Log.i { "Starting call: provider=${request.provider.code}, callId=${request.callId}, data=${request.providerData}, metadata=${request.metadata}, pushWakesCallee=${request.pushWakesCallee}" }
        scope.launch {
            starting += call
            // Shown while it prepares, which can take a while (the microphone prompt, a reconnect). Not over an active call.
            if (active == null) shown.value = call
            try {
                startOutgoing(call, request)
            } finally {
                starting -= call
            }
        }
        return call
    }

    private suspend fun startOutgoing(call: RuntimeCall, request: CallRequest) {
        // A returned handle can be hung up before this runs.
        if (call.completed) return
        if (request.callId.isBlank()) {
            return call.fail(CallingError(CallingErrorCode.INVALID_CONFIGURATION, "A backend call ID is required."))
        }
        val handler = providers[request.provider] ?: return call.fail(providers.unavailableError(request.provider))
        if (!owns(request.provider, request.callId, "call")) {
            return call.fail(CallingError(CallingErrorCode.INVALID_CONFIGURATION, "This call ID was already used on another provider."))
        }
        refusal(handler)?.let { refused ->
            // Not connected yet: wait for it, then fail with what's wrong by then.
            if (refused.code != CallingErrorCode.PROVIDER_UNAVAILABLE || !connected(call, handler)) return call.fail(refusal(handler) ?: refused)
        }
        if (call.completed) return
        microphoneFor(call, "call").let { if (it != PermissionState.GRANTED) return call.fail(microphoneRefused(it)) }
        // The prompt may have been showing: the user may have hung up, or another call may have started.
        if (call.completed) return
        refusal(handler)?.let { return call.fail(it) }
        val providerCall = try {
            handler.startCall(request.callId, request.providerData, request.metadata, request.pushWakesCallee, request.callType, request.caller)
        } catch (e: Exception) {
            Log.unexpected("provider_start_call_threw", mapOf("provider" to request.provider.code, "call_id" to request.callId), e) {
                "Provider contract violation: provider=${request.provider.code}, callId=${request.callId}, startCall() threw instead of failing the call"
            }
            return call.fail(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Provider call failed."))
        }
        // The user just tapped call, so the app is in the foreground: the only time Android allows this.
        keepAlive(call)
        activate(call, providerCall)
    }

    /**
     * Waits for [handler] to connect, so a call made while the connection is coming back doesn't fail. For example
     * the app just came back from the background, and the provider is reconnecting. A dropped provider the latest
     * connect data lists is connected at once. Returns false when it can't connect, or doesn't within
     * [CALL_CONNECT_WAIT_MILLIS], or [call] ended meanwhile. Stops waiting as soon as the SDK can't connect it any
     * more: the app gave no data, the data no longer lists it, or the app disconnected it or shut down.
     */
    private suspend fun connected(call: RuntimeCall, handler: CallingProviderHandler): Boolean {
        val provider = handler.provider
        // Connected but not ready for another reason: waiting won't help.
        if (connections.value[provider]?.state == ConnectionState.CONNECTED || !autoConnect.connectForCall(provider)) return false
        Log.i { "The call waits for ${provider.code} to connect: state=${connections.value[provider]?.state}, callId=${call.callId}" }
        // A dropped provider is DISCONNECTED until its connect starts. A DISCONNECTED after that is a failed connect.
        var started = false
        val ready = withTimeoutOrNull(CALL_CONNECT_WAIT_MILLIS) {
            combine(connections, call.state, autoConnect.changes) { states, _, _ -> states[provider]?.state }.first { state ->
                if (state != null && state != ConnectionState.DISCONNECTED) started = true
                call.completed || providers.readinessError(handler) == null || (started && state == ConnectionState.DISCONNECTED) ||
                    ((state == null || state == ConnectionState.DISCONNECTED) && !autoConnect.mayConnect(provider))
            }
            providers.readinessError(handler) == null
        } ?: false
        Log.i { "${provider.code} ${if (ready) "connected" else "didn't connect"} for the call: callId=${call.callId}" }
        return ready
    }

    /** Why [handler] can't start a call now, or null if it can. */
    private fun refusal(handler: CallingProviderHandler): CallingError? = when {
        active != null -> CallingError(CallingErrorCode.PROVIDER_BUSY, "Another call is active.")
        // The other call holds the microphone, so this one would fail once it joined.
        otherCallActive() -> CallingError(CallingErrorCode.PROVIDER_BUSY, "The phone is on another call.")
        else -> providers.readinessError(handler)
    }

    // Incoming calls: pushes, and invitations from providers.

    /** Takes the SDK's pushes; returns false for the app's own. Any thread. */
    fun handlePush(data: Map<String, String>): Boolean = when (val parsed = readPush(data)) {
        PushData.NotOurs -> false
        is PushData.Invalid -> {
            Log.unexpected("unreadable_call_push", mapOf("reason" to parsed.reason, "data" to data.toString())) { "Ignored call push: ${parsed.reason}, data=$data" }
            // iOS still requires a VoIP push to show a call before handlePush returns.
            try {
                incomingAlerts()?.unreadablePushed()
            } catch (e: Exception) {
                Log.unexpected("push_alert_failed", mapOf("action" to "unreadable"), e) { "Incoming call alert failed for an unreadable push" }
            }
            true
        }
        is PushData.Valid -> {
            Log.i { "Call push received: ${parsed.push.toJson()}" }
            parsed.push.reasonCode?.takeIf { it !in CallPush.KNOWN_REASONS }?.let {
                Log.unexpected("unknown_cancel_reason", mapOf("reason" to it, "call_id" to parsed.push.callId)) {
                    "Unknown cancel reason \"$it\"; the call ends CANCELLED: callId=${parsed.push.callId}"
                }
            }
            alertPush(parsed.push)
            // Read here: the ring time runs from the push, not from when this coroutine gets its turn.
            val arrived = elapsedMillis()
            scope.launch { receivePush(parsed.push, arrived) }
            true
        }
    }

    /** Tells the platform before handlePush returns, on the push's thread: iOS shows a VoIP push's call at once. */
    private fun alertPush(push: CallPush) {
        try {
            when (push.action) {
                CallPushAction.RING -> incomingAlerts()?.ringPushed(push, expired = wallMillis() - (push.expiresAt ?: 0) >= RING_CLOCK_ALLOWANCE_MILLIS)
                CallPushAction.CANCEL -> incomingAlerts()?.cancelPushed(push.callId, push.cancelReason, push.provider)
            }
        } catch (e: Exception) {
            Log.unexpected("push_alert_failed", mapOf("provider" to push.provider.code, "call_id" to push.callId, "action" to push.action.name.lowercase()), e) {
                "Incoming call alert failed for a push: callId=${push.callId}"
            }
        }
    }

    private fun receivePush(push: CallPush, arrived: Long) {
        // Not handed to either provider. What iOS shows for the call's own provider is left alone: it may still ring.
        // What it showed for this push goes. A call that already ended here has nothing left to ring at all.
        if (!owns(push.provider, push.callId, "${push.action.name.lowercase()} push")) {
            if (push.callId in finishedCalls) pushCantRing(push, "the call already ended") else pushNotOwned(push)
            return
        }
        if (push.action == CallPushAction.RING) {
            if (push.callId !in pushArrivals) {
                pushArrivals[push.callId] = arrived
                if (pushArrivals.size > MAX_RING_PUSHES) pushArrivals.remove(pushArrivals.keys.first())
            }
            ringPushes.remove(push.callId)
            ringPushes[push.callId] = push
            if (ringPushes.size > MAX_RING_PUSHES) ringPushes.remove(ringPushes.keys.first())
            // The call rang first, through Signaling: the push's name and photo replace what it showed.
            active?.takeIf { it.callId == push.callId && it.isIncoming }?.let { it.pushArrived(arrived); it.showCaller(callerOf(it.context, push, it.invited)) }
        }
        val expiresAt = push.expiresAt
        val now = wallMillis()
        // A missed call: the push came late, or the phone's clock is wrong by more than the allowance. How late tells which.
        if (push.action == CallPushAction.RING && expiresAt != null && now - expiresAt >= RING_CLOCK_ALLOWANCE_MILLIS) {
            return Log.unexpected("ring_push_expired", mapOf("provider" to push.provider.code, "call_id" to push.callId,
                "expires_at" to "$expiresAt", "now" to "$now", "late_by_millis" to "${now - expiresAt}")) {
                "Ignored call push: the call stopped ringing ${now - expiresAt} ms ago, expiresAt=$expiresAt, now=$now, callId=${push.callId}"
            }
        }
        // The push came after its call was over, or after the user answered it: nothing is left to ring. The provider
        // would drop it too, but iOS has already shown a call for it, which ends at once instead of ringing on.
        if (push.action == CallPushAction.RING && push.callId in finishedCalls) {
            Log.i { "Ignored call push: the call already ended here, callId=${push.callId}" }
            return pushCantRing(push, "the call already ended")
        }
        if (push.action == CallPushAction.RING && active?.let { it.callId == push.callId && !it.ringing } == true) {
            Log.i { "Ignored call push: the call was already answered, callId=${push.callId}" }
            return pushCantRing(push, "the call was already answered")
        }
        val handler = providers[push.provider] ?: run {
            Log.unexpected("push_provider_not_registered", mapOf("provider" to push.provider.code, "call_id" to push.callId)) {
                "Ignored call push: provider ${push.provider.code} isn't registered, callId=${push.callId}"
            }
            return pushCantRing(push, "${push.provider.code} isn't registered")
        }
        try {
            handler.receivePush(push)
        } catch (e: Exception) {
            Log.unexpected("provider_receive_push_threw", mapOf("provider" to push.provider.code, "call_id" to push.callId), e) {
                "Provider receivePush threw: provider=${push.provider.code}, callId=${push.callId}"
            }
        }
        // The call rings once the provider is connected.
        if (push.action == CallPushAction.RING) autoConnect.wake(push.provider) { why -> pushCantRing(push, why) }
    }

    /** A ring push's call surely won't ring: iOS ends the CallKit call it showed for the push, instead of ringing for nothing. */
    /** A ring push for another provider's call: iOS ends the call it showed for this push, and only that one. */
    private fun pushNotOwned(push: CallPush) {
        if (push.action != CallPushAction.RING) return
        try {
            incomingAlerts()?.pushNotOwned(push)
        } catch (e: Exception) {
            Log.unexpected("push_alert_failed", mapOf("provider" to push.provider.code, "call_id" to push.callId, "action" to "not_owned"), e) {
                "Incoming call alert failed for a push of another provider's call: callId=${push.callId}"
            }
        }
    }

    private fun pushCantRing(push: CallPush, why: String) {
        if (push.action != CallPushAction.RING) return
        Log.i { "The pushed call can't ring: $why, callId=${push.callId}" }
        try {
            incomingAlerts()?.notRinging(push.callId)
        } catch (e: Exception) {
            Log.unexpected("push_alert_failed", mapOf("provider" to push.provider.code, "call_id" to push.callId, "action" to "not_ringing"), e) {
                "Incoming call alert failed for a push that can't ring: callId=${push.callId}"
            }
        }
    }

    private fun receiveInvitation(provider: CallingProvider, providerCall: ProviderCall) {
        // The invitation may have ended before core saw it.
        if (providerCall.state.value !is ProviderCallState.Ongoing) return
        // Not answered, as busy or declined would tell the caller that about the real call. The provider's own ring
        // timeout ends it.
        if (!owns(provider, providerCall.context.callId, "ring")) return
        // The active call may have just ended without core seeing it yet: when both users call
        // each other at once, the provider cancels one call and rings for the other.
        active?.catchUp()
        val busyReason = when {
            active != null -> "another call is active"
            // Ringing over another call would only end in a busy microphone. The caller hears busy instead.
            otherCallActive() -> "the phone is on another call"
            else -> null
        }
        if (busyReason != null) return rejectAsBusy(provider, providerCall, busyReason)
        val context = providerCall.context
        val callContext = CallContext(context.callId, Call(provider, context.providerData), CallDirection.INCOMING, context.metadata, context.callType)
        val call = newCall(callContext, CallPhase.INCOMING, callerOf(callContext, ringPushes[context.callId], context.caller), context.caller)
        Log.i { "Incoming call: provider=${provider.code}, callId=${context.callId}, data=${context.providerData}, metadata=${context.metadata}" }
        // Choose native presentation before publishing the handle so the app cannot flash a second ringing screen.
        try {
            val alerts = incomingAlerts()
            if (alerts == null) reportNoRinging(context.callId)
            alerts?.ringing(call)
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("provider" to provider.code, "call_id" to context.callId), e) { "Incoming call alert failed: callId=${context.callId}" }
        }
        activate(call, providerCall)
        notifications.tryEmit(CallingEvent.IncomingCall(call))
        try {
            providerCall.ringing()
        } catch (e: Exception) {
            Log.unexpected("provider_ringing_threw", mapOf("provider" to provider.code, "call_id" to context.callId), e) {
                "Provider ringing threw: provider=${provider.code}, callId=${context.callId}"
            }
        }

    }

    private fun rejectAsBusy(provider: CallingProvider, providerCall: ProviderCall, busyReason: String) {
        Log.i { "Rejecting incoming call as busy, $busyReason: provider=${provider.code}, callId=${providerCall.context.callId}" }
        try {
            incomingAlerts()?.notRinging(providerCall.context.callId)
        } catch (e: Exception) {
            Log.unexpected("incoming_alert_failed", mapOf("provider" to provider.code, "call_id" to providerCall.context.callId), e) {
                "Incoming call alert failed: callId=${providerCall.context.callId}"
            }
        }
        scope.launch {
            try {
                providerCall.reject(RejectReason.BUSY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("provider_busy_reject_threw", mapOf("provider" to provider.code, "call_id" to providerCall.context.callId), e) {
                    "Provider busy reject threw: provider=${provider.code}, callId=${providerCall.context.callId}"
                }
            }
        }
    }

    // The active call: creating it, background audio, and finishing.

    private fun newCall(context: CallContext, firstPhase: CallPhase, caller: Caller = Caller(), invited: Caller = Caller()) =
        RuntimeCall(
            context, firstPhase, scope, caller = caller, invited = invited,
            notify = { notifications.tryEmit(it) },
            onFinished = ::callFinished,
            onAnswered = { call ->
                keepAlive(call)
                acceptCheck.accepted(call, settingsFor(call).callStepTimeoutMillis)
            },
            waitsForCheck = { call -> acceptCheck.waits(settingsFor(call)) },
            onRingHandled = { call -> incomingAlerts()?.handled(call.callId) },
            allowMicrophone = { call -> microphoneFor(call, "accept") },
            // Until the provider has the call, show the setting it will start with.
            startOnSpeaker = startOnSpeaker,
            elapsedMillis = elapsedMillis, wallMillis = wallMillis,
            // Read only for an incoming call, which is made on the SDK's own thread. call() may come from any thread.
            pushedAt = if (firstPhase == CallPhase.INCOMING) pushArrivals[context.callId] else null,
            onSummary = { summary ->
                Log.i { "Call summary: $summary" }
                summaries.tryEmit(summary)
                // The backend says how many samples the copy it is sent carries. The app's own listeners get them all.
                val maxSamples = (appliedSettings[context.call.provider] ?: CallingSettings()).callSummaryMaxSamples
                summarySync.add(summary.callId, summary.copy(timeline = summary.timeline.withAtMost(maxSamples)).toJson())
            },
            userId = { providers[context.call.provider]?.userId },
        )

    /** The backend's settings for [call]'s provider. */
    private fun settingsFor(call: RuntimeCall) = appliedSettings[call.provider] ?: CallingSettings()

    /** Makes [call] the one active call and lets it follow the provider's call. */
    private fun activate(call: RuntimeCall, providerCall: ProviderCall) {
        active = call
        shown.value = call
        call.follow(providerCall)
        scope.launch { holdForPhoneCalls(call, providerCall) }
        scope.launch { logAudio(call) }
        scope.launch { followQuality(call, providerCall) }
    }

    /** Shows the provider's numbers for [call] as [liveCallQuality] until the call ends. */
    private suspend fun followQuality(call: RuntimeCall, providerCall: ProviderCall) = coroutineScope {
        liveQuality.value = null; setLiveStats(null)
        // A provider's numbers never stop a call: a fault in them ends only its watcher.
        val following = launch {
            try {
                providerCall.liveQuality.collect { if (active === call) liveQuality.value = it; if (it != null) call.sample(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("live_quality_failed", mapOf("call_id" to call.callId), e) { "The provider's live quality stopped: callId=${call.callId}, problem=$e" }
            }
        }
        val followingStats = launch {
            try {
                providerCall.liveProviderStats.collect { if (active === call) setLiveStats(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("live_stats_failed", mapOf("call_id" to call.callId), e) { "The provider's live numbers stopped: callId=${call.callId}, problem=$e" }
            }
        }
        call.state.first { it.status !is CallStatus.Ongoing }
        following.cancel(); followingStats.cancel()
        // Unless another call took over meanwhile. One that is only shown, and not yet active, follows nothing yet.
        if (shown.value === call || active.let { it == null || it === call }) { liveQuality.value = null; setLiveStats(null) }
    }

    /** Logs the phone's audio until [call] ends, to see how the app's own sound and other apps' calls meet it. */
    private suspend fun logAudio(call: RuntimeCall) = coroutineScope {
        val logging = launch { audioLog.follow(call.callId) }
        call.state.first { it.status !is CallStatus.Ongoing }
        logging.cancel()
    }

    /**
     * Holds [call] while the user is on another answered call, a phone call or another app's, and resumes it after,
     * so taking one doesn't end it. Watches until the call ends. No time limit: either side can still hang up.
     */
    private suspend fun holdForPhoneCalls(call: RuntimeCall, providerCall: ProviderCall) {
        val held = MutableStateFlow(false)
        // What the watcher is told: the call's microphone is off. A provider that records while held keeps it on.
        val microphoneOff = MutableStateFlow(false)
        call.state.combine(phoneCalls.answered(microphoneOff)) { state, answered -> state to answered }
            // Stops once the call ends, which also stops watching other calls.
            .transformWhile { (state, answered) ->
                val phase = (state.status as? CallStatus.Ongoing)?.phase ?: return@transformWhile false
                emit((phase == CallPhase.IN_CALL || phase == CallPhase.RECONNECTING) && answered)
                true
            }
            .distinctUntilChanged()
            // Stops too if the provider can't hold the call.
            .takeWhile { onPhone ->
                if (onPhone == held.value) return@takeWhile true
                Log.i { "${if (onPhone) "Another call was answered; holding" else "The other call ended; resuming"} the call: callId=${call.callId}" }
                val result = call.hold(onPhone)
                if (result is CommandResult.Accepted) {
                    held.value = onPhone
                    microphoneOff.value = onPhone && !providerCall.recordsWhileOnHold
                }
                else Log.w { "The provider couldn't hold the call; it carries on: callId=${call.callId}, result=$result" }
                result is CommandResult.Accepted
            }
            .collect()
    }

    /** Keeps [call]'s audio alive in the background until it ends. Started by the user calling or answering. */
    private fun keepAlive(call: RuntimeCall) {
        if (call.completed || keptAlive === call) return
        keptAlive = call
        withBackgroundAudio("start") { it.callStarted(call) }
    }

    /**
     * The user closed the app: Android removed it from Recents, or iOS is about to end it. With [endCall], hangs up
     * the call the user placed or answered. On the main thread, the hang-up starts before this returns, which matters
     * on iOS, where the app ends right after.
     */
    fun appClosed(endCall: Boolean) {
        scope.launch {
            val call = keptAlive ?: return@launch Log.i { "App closed with no call in progress" }
            if (!endCall) return@launch Log.i { "App closed; the call goes on, as endCallWhenAppClosed is off: callId=${call.callId}" }
            Log.i { "App closed; hanging up, as endCallWhenAppClosed is on: callId=${call.callId}" }
            val result = call.hangup()
            Log.d { "Hang-up on app close: callId=${call.callId}, result=$result" }
        }
    }

    private fun withBackgroundAudio(name: String, action: (BackgroundAudio) -> Unit) {
        val audio = backgroundAudio() ?: return
        try {
            action(audio)
        } catch (e: Exception) {
            Log.unexpected("background_audio_failed", mapOf("step" to name), e) { "Background audio $name failed" }
        }
    }

    private fun callFinished(call: RuntimeCall) {
        finishedCalls.remove(call.callId)
        finishedCalls += call.callId
        if (finishedCalls.size > MAX_FINISHED_CALLS) finishedCalls.remove(finishedCalls.first())
        lastCallEndedAt = elapsedMillis()
        if (keptAlive === call) {
            keptAlive = null
            withBackgroundAudio("stop") { it.callEnded() }
        }
        val wasActive = active === call
        if (wasActive) {
            active = null
            applyAfterCall(call.provider)
        }
        // A refused second attempt keeps its own outcome without replacing the active call.
        if (wasActive || active == null) shown.value = call
    }

    // Shutdown.

    /**
     * Asks every provider to release its resources. Providers end their calls with DISPOSED, and so does core
     * for a call no provider has yet. A microphone prompt for such a call stays open until the user answers;
     * a new call or permission request meanwhile waits for that answer and shares it.
     */
    fun shutdown() {
        Log.i { "Shutting down every provider" }
        scope.launch {
            val logout = autoConnect.session().isNotEmpty()
            autoConnect.stop()
            afterCall.clear()
            // As after a disconnect: a message still on its way isn't kept for a later listener.
            providers.registered.forEach { disconnecting(it.provider) }
            forgetKept()
            starting.toList().forEach {
                Log.i { "Ending a call still being set up: callId=${it.callId}" }
                it.end(CallEndReason.DISPOSED)
            }
            for (handler in providers.registered) {
                try {
                    handler.dispose()
                } catch (e: Exception) {
                    Log.unexpected("provider_dispose_threw", mapOf("provider" to handler.provider.code), e) { "Provider cleanup failed: provider=${handler.provider.code}" }
                }
            }
            if (logout) summarySync.logout()
        }
    }

    /**
     * A call rings with no platform ringing: Calling's startup hook didn't run, as when an app removes AndroidX App
     * Startup's provider. The call rings with no notification or sound, and on Android a call loses its microphone in
     * the background, as the foreground service is missing too.
     */
    private fun reportNoRinging(callId: String) {
        if (reportedNoRinging) return
        reportedNoRinging = true
        Log.unexpected("core_startup_hook_missing", mapOf("check" to "ringing", "call_id" to callId)) {
            "No ringing for an incoming call: Calling's startup hook didn't run, callId=$callId"
        }
    }

    /** Whether a call outside this SDK holds the phone. Right after a call here, its own audio may still be recording. */
    private fun otherCallActive(): Boolean {
        val ended = lastCallEndedAt
        return phoneCalls.active(ownAudioEnding = ended != null && elapsedMillis() - ended < OWN_AUDIO_ENDING_MILLIS)
    }

    private suspend fun providerCommand(handler: CallingProviderHandler, name: String, action: suspend () -> CommandResult): CommandResult =
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.unexpected("provider_command_threw", mapOf("provider" to handler.provider.code, "command" to name), e) { "Provider $name threw: provider=${handler.provider.code}" }
            CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Provider $name failed."))
        }
}

/** The backend listed providers this SDK doesn't know, though the app told it which ones it includes. */
internal fun reportUnknownProviders(request: ConnectRequest) {
    if (request.unknownProviders.isEmpty()) return
    Log.unexpected("unknown_provider_in_connect_data", mapOf("providers" to request.unknownProviders.joinToString(","))) {
        "Skipped providers this SDK doesn't know: ${request.unknownProviders}"
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
private fun systemWallMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

private val processStart = kotlin.time.TimeSource.Monotonic.markNow()
/** Milliseconds since the process started, from a clock that never jumps. */
private fun systemElapsedMillis(): Long = processStart.elapsedNow().inWholeMilliseconds

/** What a push's data turned out to be. */
internal sealed interface PushData {
    /** Not the SDK's: the app handles it. */
    data object NotOurs : PushData
    /** The SDK's, but unusable. */
    data class Invalid(val reason: String) : PushData
    data class Valid(val push: CallPush) : PushData
}

internal fun readPush(data: Map<String, String>): PushData {
    val value = data[CallPush.DATA_KEY] ?: return PushData.NotOurs
    val push = try {
        val json = CallPush.json.parseToJsonElement(value).jsonObject
        val callId = (json[Keys.CALL_ID] as? JsonPrimitive)?.contentOrNull.orEmpty()
        CallPush.json.decodeFromJsonElement(CallPush.serializer(), withUsableCaller(json, CallerSource.RING_PUSH, callId))
    } catch (e: Exception) { return PushData.Invalid("unreadable: ${e.message}") }
    return when {
        push.version > CallPush.VERSION -> PushData.Invalid("version ${push.version} is newer than ${CallPush.VERSION}")
        push.callId.isBlank() -> PushData.Invalid("no call ID")
        // Never ring a type this SDK can't make, such as video from a newer backend, as audio.
        push.callTypeCode != null && CallType.fromCode(push.callTypeCode) == null ->
            PushData.Invalid("call_type \"${push.callTypeCode}\" isn't a type this SDK makes")
        push.action == CallPushAction.RING && push.expiresAt == null -> PushData.Invalid("a ring needs expiresAt")
        else -> PushData.Valid(push)
    }
}

/** How many ring pushes are kept for their caller's name and photo. */
private const val MAX_RING_PUSHES = 20

/** How many call IDs' providers are remembered. */
private const val MAX_CALL_OWNERS = 40

/** How many finished calls are remembered, so a late ring push for one of them doesn't ring. */
private const val MAX_FINISHED_CALLS = 20
/** How long after a call ends here its audio may still be recording. Agora's engine takes about 250 ms to release. */
private const val OWN_AUDIO_ENDING_MILLIS = 2_000L

/** How long a new call waits for its provider to connect, as long as Agora's connection timeout. */
private const val CALL_CONNECT_WAIT_MILLIS = 15_000L
/** How many of the backend's messages are kept while nobody listens. */
private const val KEPT_BACKEND_MESSAGES = 20


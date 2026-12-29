package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlin.concurrent.Volatile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/**
 * One process listener with an internal session: a [CallCoordinator], created on the first connect and
 * replaced only after [dispose]. Registration does not create native clients.
 * Call objects and their routing are confined to [scope]'s dispatcher, the same one the session uses.
 */
internal class AgoraCallingHandler(
    private val transport: () -> AgoraTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : CallingProviderHandler {
    override val provider = CallingProvider.AGORA
    override val metadata = agoraMetadata
    private val current = MutableStateFlow<SessionCallState>(SessionCallState.Idle)
    internal val state = current.asStateFlow()
    private val connectionStatus = MutableStateFlow(ProviderConnection())
    override val connection: StateFlow<ProviderConnection> = connectionStatus.asStateFlow()
    override val userId: String? get() = configuration?.userId

    override fun readiness(): ProviderReadiness =
        if (connectionStatus.value.ready) ProviderReadiness.Ready
        else ProviderReadiness.NotReady(NOT_CONNECTED, "Connect Agora before making calls.")

    // Set by core; each new call reads it when it's created.
    @Volatile private var startOnSpeaker = false
    override fun setStartOnSpeaker(enabled: Boolean) { startOnSpeaker = enabled }

    override fun receivePush(push: CallPush) {
        scope.launch {
            when (push.action) {
                CallPushAction.RING -> {
                    val data = try { AgoraPayloadReader.read(AgoraPushPayload.serializer(), push.providerData) }
                        catch (e: Exception) {
                            return@launch reportUnexpected("unreadable_push_provider_data", mapOf("call_id" to push.callId, "push" to push.toJson()), e) {
                                "Ignored call push: unreadable provider data (${e.message}), push=${push.toJson()}"
                            }
                        }
                    val expiresAt = push.expiresAt ?: return@launch
                    session().ringFromPush(data.callerId, Signal(push.callId, SignalAction.INVITE, data.channel, expiresAt, metadata = push.metadata),
                        data.rtcToken?.takeIf { it.isNotBlank() })
                }
                // Created if needed, as for a ring: pushes can arrive out of order, and the session must
                // remember the cancel so the call's ring push or invitation, arriving later, doesn't ring.
                CallPushAction.CANCEL -> session().cancelFromPush(push.callId, push.cancelReason)
            }
        }
    }

    // Replaced on every connect; the session asks through it for as long as it lives.
    @Volatile private var credentialSource: CredentialSource? = null

    override suspend fun connect(providerData: JsonObject, credentials: CredentialSource, settings: CallingSettings): CommandResult {
        val payload = try { AgoraPayloadReader.read(AgoraConnectPayload.serializer(), providerData) }
            catch (e: Exception) {
                reportUnexpected("invalid_connect_data", mapOf("provider_data" to providerData.toString()), e) { "Invalid Agora connect payload: $providerData, problem=$e" }
                return rejected(CallingErrorCode.INVALID_CONFIGURATION, "Invalid Agora connect payload: ${AgoraPayloadReader.problem(e)}.")
            }
        credentialSource = credentials
        return prepare(payload.configuration(settings))
    }
    /** The call in progress, measured so far. One call at a time, so every call object shares it. */
    internal val liveQuality = MutableStateFlow<CallQuality?>(null)
    /** Its own Agora numbers so far, shared the same way. */
    internal val liveProviderStats = MutableStateFlow<JsonObject?>(null)
    private val calls = AgoraCallStore { context, state -> AgoraProviderCall(context, state, this) }
    override val incomingCalls: SharedFlow<ProviderCall> = calls.incomingCalls
    private val forApp = MutableSharedFlow<JsonObject>(extraBufferCapacity = Channel.UNLIMITED)
    override val backendMessages: SharedFlow<JsonObject> = forApp.asSharedFlow()
    private fun updateState(target: CallCoordinator) {
        if (session !== target) return
        publishState(target.handlerState.value)
        connectionStatus.value = target.connection.value
    }

    private fun publishState(snapshot: SessionCallState) {
        current.value = snapshot
        calls.route(snapshot)
    }

    override fun startCall(callId: String, providerData: JsonObject, metadata: JsonObject?, pushWakesCallee: Boolean, callType: CallType, caller: Caller): ProviderCall {
        val attempt = AgoraProviderCall(ProviderCallContext(callId, providerData, metadata = metadata, callType = callType, caller = caller), ProviderCallState.Ongoing(CallPhase.PREPARING, audioRoute = if (startOnSpeaker) AudioRoute.SPEAKER else AudioRoute.EARPIECE), this)
        calls.register(attempt)
        attempt.setup = scope.launch {
            val outcome = try {
                // Hang-up and cleanup drop the attempt from calls at once, before its queued work can run.
                call(callId, providerData, metadata, pushWakesCallee, callType, caller, wanted = { calls.isWanted(attempt) })
            } catch (e: CancellationException) {
                calls.finish(attempt, ProviderCallState.Ended(CallEndReason.CANCELLED))
                throw e
            } catch (e: Exception) {
                reportUnexpected("call_setup_threw", mapOf("call_id" to callId), e) { "Agora call setup threw: callId=$callId" }
                rejected(CallingErrorCode.PROVIDER_FAILURE, "Agora call setup failed.")
            }
            if (outcome is CommandResult.Rejected) calls.finish(attempt, ProviderCallState.Failed(outcome.error))
        }
        return attempt
    }

    internal suspend fun hangupCall(attempt: AgoraProviderCall): CommandResult =
        if (attempt.published) hangup(attempt.context.callId) else stopSetup(attempt, ProviderCallState.Ended(CallEndReason.CANCELLED))

    /** Ends the call as core decided: [outcome] is Ended with its reason, or Failed with its error. */
    internal suspend fun endCall(attempt: AgoraProviderCall, outcome: ProviderCallState): CommandResult {
        if (!attempt.published) return stopSetup(attempt, outcome)
        val callId = attempt.context.callId
        return control { end(callId, (outcome as? ProviderCallState.Ended)?.reason, (outcome as? ProviderCallState.Failed)?.error) }
    }

    /** Setup is still running: stop it rather than signal a call the session has not started. */
    private suspend fun stopSetup(attempt: AgoraProviderCall, outcome: ProviderCallState): CommandResult {
        calls.finish(attempt, outcome)
        attempt.setup?.cancelAndJoin()
        return CommandResult.Accepted
    }
    private val preparation = Mutex()
    private var preparing: Deferred<CommandResult>? = null
    private var cleanup: Job? = null
    // Invalidates preparation already waiting for the mutex when cleanup starts.
    private var lifecycleVersion = 0
    private val cleaning get() = cleanup?.isActive == true
    private var session: CallCoordinator? = null
    private var configuration: AgoraConnectionConfig? = null
    private var observers = emptyList<Job>()

    private fun session(): CallCoordinator = session ?: CallCoordinator(
        transport(), scope, SystemCallClock(), CredentialSource { credentialSource?.request(it) }, startOnSpeaker = { startOnSpeaker },
    ).also { created ->
        session = created
        observers = listOf(
            scope.launch(start = CoroutineStart.UNDISPATCHED) { created.handlerState.collect { if (session === created) publishState(it) } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) { created.connection.collect { if (session === created) connectionStatus.value = it } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) { created.liveQuality.collect { if (session === created) liveQuality.value = it } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) { created.liveProviderStats.collect { if (session === created) liveProviderStats.value = it } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) { created.backendMessages.collect { if (session === created) forApp.emit(it) } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                created.updates.collect {
                    if (session !== created) return@collect
                    // Deliver the buffered outcome first, then the current snapshot. When calls cross, one call
                    // ends and another rings in the same step; core must see the end before the new invitation.
                    calls.route(it, current = false)
                    updateState(created)
                }
            },
        )
    }
    private fun rejected(code: CallingErrorCode, message: String) = CommandResult.Rejected(CallingError(code, message))

    suspend fun prepare(config: AgoraConnectionConfig): CommandResult = withContext(scope.coroutineContext.minusKey(Job)) {
        // A connect right after shutdown() or disconnect() waits for that release, then connects.
        while (cleaning) cleanup?.join()
        val version = lifecycleVersion
        preparation.withLock {
            if (version != lifecycleVersion || cleaning) return@withLock setupStopped()
            coroutineScope {
                val task = async(start = CoroutineStart.LAZY) {
                    val agora = session()
                    val prior = configuration
                    if (agora.connection.value.ready && prior == config) return@async CommandResult.Accepted
                    if (agora.connection.value.ready && prior != null && config.sameLoginAs(prior)) {
                        // The same user: a new login token is renewed in place, and new settings apply to calls from
                        // now on, so the user stays online. Works during a call too.
                        if (config.credentials.rtmToken != prior.credentials.rtmToken) {
                            Log.i { "Connect with a new token for the same user: renewing it in place" }
                            val renewed = agora.renew(config.credentials, AgoraCredentialScope.SIGNALING)
                            if (renewed is CommandResult.Rejected) return@async renewed
                        }
                        if (config.options != prior.options) agora.execute { agora.useOptions(config.options) }
                        configuration = config
                        return@async CommandResult.Accepted
                    }
                    if (prior == config && agora.connection.value.state == ConnectionState.RECONNECTING) {
                        // Agora is already reconnecting with this same data. Wait for it rather than log in again.
                        val settled = withTimeoutOrNull(config.options.connectionTimeoutMillis) {
                            agora.connection.first { it.state != ConnectionState.RECONNECTING }
                        }
                        if (settled == null) return@async rejected(CallingErrorCode.TIMEOUT, "Agora is still reconnecting.")
                        if (settled.ready) return@async CommandResult.Accepted
                        // Agora gave up: log in again below.
                    }
                    if (agora.handlerState.value is SessionCallState.Ongoing) return@async rejected(CallingErrorCode.PROVIDER_BUSY, "An Agora call is already active.")
                    try {
                        if (agora.connection.value.state != ConnectionState.DISCONNECTED) agora.execute { agora.disconnect() }
                        configuration = config
                        val result = agora.execute { agora.connect(config) }
                        if (result is CommandResult.Rejected) return@async result
                        val next = withTimeout(config.options.connectionTimeoutMillis.coerceAtMost(Long.MAX_VALUE - 1_000) + 1_000) {
                            agora.connection.first { !it.connecting }
                        }
                        connectionStatus.value = next
                        if (next.ready) CommandResult.Accepted
                        else CommandResult.Rejected(next.error ?: CallingError(CallingErrorCode.PROVIDER_FAILURE, "Agora did not connect."))
                    } catch (_: TimeoutCancellationException) {
                        withContext(NonCancellable) { agora.execute { agora.disconnect() } }
                        rejected(CallingErrorCode.TIMEOUT, "Agora connection timed out.")
                    } catch (e: CancellationException) {
                        withContext(NonCancellable) { agora.execute { agora.disconnect() } }
                        throw e
                    }
                }
                preparing = task
                task.start()
                try {
                    val result = task.await()
                    if (version == lifecycleVersion) result else setupStopped()
                }
                catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    setupStopped()
                } finally {
                    if (preparing === task) preparing = null
                }
            }
        }
    }
    private fun cleanupBusy() = rejected(CallingErrorCode.PROVIDER_BUSY, "Agora cleanup is in progress.")
    private fun setupStopped() = rejected(CallingErrorCode.DISPOSED, "Agora setup was stopped by cleanup.")
    /**
     * Starts an outgoing call on the connected session. Calls never log in by themselves.
     * [wanted] is checked when the session runs the call, which may be later, after the work queued before it.
     * A call no longer wanted by then never reaches the other phone.
     */
    internal suspend fun call(callId: String, providerData: JsonObject, metadata: JsonObject? = null, pushWakesCallee: Boolean = true,
        callType: CallType = CallType.AUDIO, caller: Caller = Caller(), wanted: () -> Boolean = { true }): CommandResult = withContext(scope.coroutineContext.minusKey(Job)) {
        val payload = try { AgoraPayloadReader.read(AgoraCallPayload.serializer(), providerData) }
            catch (e: Exception) {
                reportUnexpected("invalid_call_data", mapOf("call_id" to callId, "provider_data" to providerData.toString()), e) { "Invalid Agora call payload: $providerData, problem=$e" }
                return@withContext rejected(CallingErrorCode.INVALID_CONFIGURATION, "Invalid Agora call payload: ${AgoraPayloadReader.problem(e)}.")
            }
        val request = AgoraCallRequest(callId, payload.peerId, payload.channel, payload.rtcToken, metadata, pushWakesCallee, callType, caller)
        if (cleaning) return@withContext cleanupBusy()
        val target = session?.takeIf { connectionStatus.value.ready }
            ?: return@withContext CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_UNAVAILABLE, "Connect Agora before making calls.", NOT_CONNECTED))
        target.execute {
            if (wanted()) target.startCall(request)
            else rejected(CallingErrorCode.INVALID_STATE, "The call ended before it started.").also { Log.i { "Not starting call: it ended during setup, callId=$callId" } }
        }.also { updateState(target) }
    }
    private suspend fun control(action: suspend CallCoordinator.() -> CommandResult): CommandResult = withContext(scope.coroutineContext.minusKey(Job)) {
        if (cleaning) return@withContext cleanupBusy()
        val target = session ?: return@withContext rejected(CallingErrorCode.INVALID_STATE, "Agora is not connected.")
        target.execute { target.action() }.also { updateState(target) }
    }
    internal suspend fun accept(callId: String) = control { accept(callId) }
    internal fun ringing(callId: String) { session?.ringing(callId) }
    internal suspend fun rejectCall(callId: String, reason: RejectReason) = control { reject(callId, reason) }
    internal suspend fun hangup(callId: String) = control { hangup(callId) }
    internal suspend fun setMicrophoneMuted(callId: String, muted: Boolean) = control { setMicrophoneMuted(callId, muted) }
    internal suspend fun setOnHold(callId: String, onHold: Boolean) = control { setOnHold(callId, onHold) }
    internal suspend fun selectAudioRoute(callId: String, route: AudioRoute) = control { selectAudioRoute(callId, route) }
    private suspend fun cleanupConnection(action: suspend CallCoordinator.() -> CommandResult): CommandResult {
        if (cleaning) return cleanupBusy()
        lifecycleVersion++
        val target = session
        val pending = preparing
        pending?.cancel()
        val task = scope.async(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) {
                pending?.cancelAndJoin()
                val result = target?.execute { target.action() } ?: CommandResult.Accepted
                if (session === target) {
                    if (target != null) updateState(target)
                    configuration = null
                }
                result
            }
        }
        cleanup = task
        task.start()
        return task.await()
    }
    override suspend fun disconnect(): CommandResult = withContext(scope.coroutineContext.minusKey(Job)) {
        calls.endPending(CallEndReason.CANCELLED)
        session?.dropPushes()
        cleanupConnection { disconnect() }
    }
    override fun dispose() {
        calls.endPending(CallEndReason.DISPOSED)
        val target = session
        lifecycleVersion++
        val pending = preparing
        pending?.cancel()
        val previousCleanup = cleanup
        if (target != null) updateState(target)
        val finalDurationSeconds = target?.durationSeconds
        val finalStats = target?.takeStats()
        // Before the coordinator closes: its close can run at once, and its ended state has no numbers left to
        // carry. The ended state below does.
        observers.forEach { it.cancel() }; observers = emptyList()
        target?.dispose()
        session = null
        configuration = null
        val ongoing = current.value as? SessionCallState.Ongoing
        if (ongoing != null) publishState(SessionCallState.Ended(ongoing.context, CallEndReason.DISPOSED, finalDurationSeconds ?: 0, finalStats))
        connectionStatus.value = ProviderConnection(ConnectionState.CLOSED)
        cleanup = scope.launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) {
                pending?.cancelAndJoin()
                previousCleanup?.join()
                target?.awaitDisposed()
            }
        }.also { it.start() }
    }

    companion object {
        internal const val NOT_CONNECTED = "not_connected"
        private var registered: AgoraCallingHandler? = null
        fun register(transport: () -> AgoraTransport) {
            if (registered != null) return
            val handler = AgoraCallingHandler(transport)
            registered = handler
            LokalCallingSdk.register(handler)
        }
    }
}

internal val ProviderConnection.ready: Boolean get() = state == ConnectionState.CONNECTED
internal val ProviderConnection.connecting: Boolean get() = state == ConnectionState.CONNECTING || state == ConnectionState.RECONNECTING

package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallingEvent
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.InvalidBackendDataException
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.ThrowsInvalidBackendData
import com.lokalapps.sdk.calling.openedForCall
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val CONNECTIONS_CHANGE_EVENT = "onConnectionsChange"
private const val CALLING_EVENT = "onCallingEvent"
private const val CURRENT_CALL_CHANGE_EVENT = "onCurrentCallChange"
private const val OPENED_FOR_CALL_EVENT = "onOpenedForCall"
private const val BACKEND_MESSAGE_EVENT = "onBackendMessage"
private const val CALL_SUMMARY_EVENT = "onCallSummary"
private const val LIVE_CALL_QUALITY_CHANGE_EVENT = "onLiveCallQualityChange"
private const val LIVE_PROVIDER_STATS_CHANGE_EVENT = "onLiveProviderStatsChange"

/** How long a summary waits for its call's last event to go to JS. The SDK sends the two together, so this is ample. */
private const val LAST_EVENT_WAIT_MILLIS = 2_000L
/** A call with no summary stays in the list of ended calls, so the list is bounded. */
private const val ENDED_CALLS_KEPT = 32

internal class UnknownCallingProviderException(code: String) :
    CodedException("No Calling provider '$code'. Known: ${CallingProvider.entries.joinToString { it.code }}.")

internal class UnknownAudioRouteException(route: String) :
    CodedException("No audio route '$route'. Known: ${AudioRoute.entries.joinToString { it.name }}.")

internal class InvalidCallDataException(cause: Exception) : CodedException("The call data can't be read: ${cause.message}", cause)

/** Calling's API for JS. */
class LokalCallingModule : Module() {
    private val moduleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var connectionsJob: Job? = null
    private var eventsJob: Job? = null
    private var currentCallJob: Job? = null
    private var backendMessagesJob: Job? = null
    private var openedJob: Job? = null
    private var summariesJob: Job? = null
    private var liveQualityJob: Job? = null
    private var liveStatsJob: Job? = null
    /** The calls whose last event went to JS. A summary waits for its call here, so JS gets the two in the SDK's order. */
    private val endedCalls = MutableStateFlow<List<String>>(emptyList())
    private val calls by lazy { CallRegistry(moduleScope) { event, body -> appContext.eventEmitter(this)?.emit(event, body) } }

    @OptIn(ThrowsInvalidBackendData::class)
    override fun definition() = ModuleDefinition {
        Name("LokalCalling")
        Events(
            CONNECTIONS_CHANGE_EVENT,
            CALLING_EVENT, CURRENT_CALL_CHANGE_EVENT, CALL_STATE_CHANGE_EVENT, CALLER_CHANGE_EVENT, CALL_RELEASED_EVENT,
            OPENED_FOR_CALL_EVENT, BACKEND_MESSAGE_EVENT, CALL_SUMMARY_EVENT, LIVE_CALL_QUALITY_CHANGE_EVENT, LIVE_PROVIDER_STATS_CHANGE_EVENT,
        )

        // JS went away, for example on a reload.
        OnDestroy {
            moduleScope.cancel()
        }

        // The Calling SDK's version.
        Function("sdkVersion") { LokalCallingSdk.configurableProviders().callingSdkVersion }

        Function("providerStatus") { LokalCallingSdk.providerStatus().toBridgeRecord() }
        Function("configurableProviders") { LokalCallingSdk.configurableProviders().toBridgeRecord() }
        Function("providerStatusJson") { LokalCallingSdk.providerStatus().toJson() }
        Function("configurableProvidersJson") { LokalCallingSdk.configurableProviders().toJson() }

        // Permissions are Core's: LokalCore.requestPermission in JS.
        Function("canRingInBackground") { LokalCallingSdk.canRingInBackground }

        Function("options") { LokalCallingSdk.options.toBridgeRecord() }
        Function("configure") { changes: OptionsChangesRecord -> changes.apply() }

        AsyncFunction("connect") Coroutine { forceFetchConfig: Boolean -> LokalCallingSdk.connect(forceFetchConfig).toBridgeRecord() }
        AsyncFunction("disconnect") Coroutine { code: String -> LokalCallingSdk.disconnect(provider(code)).toBridgeRecord() }
        Function("shutdown") { LokalCallingSdk.shutdown() }

        // A push the app's JS received. True when it's a calling push, which the SDK then handles.
        Function("handlePush") { data: Map<String, String> -> LokalCallingSdk.handlePush(data) }

        Function("connections") { LokalCallingSdk.connections.value.toBridgeRecords() }

        OnStartObserving(CONNECTIONS_CHANGE_EVENT) {
            if (connectionsJob?.isActive == true) return@OnStartObserving
            connectionsJob = moduleScope.launch {
                LokalCallingSdk.connections.collect { connections ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(
                        CONNECTIONS_CHANGE_EVENT,
                        ConnectionsChangeRecord().also { it.connections = connections.toBridgeRecords() },
                    )
                }
            }
        }

        OnStopObserving(CONNECTIONS_CHANGE_EVENT) {
            connectionsJob?.cancel()
            connectionsJob = null
        }

        // Calls. JS holds handle IDs; the registry maps them to the SDK's handles and sends their state and caller.
        // The call data as JSON text (Core's bridgeJsonText): Expo's converter can't take a null nested inside an object.
        Function("call") { callDataJson: String ->
            val handle = try {
                LokalCallingSdk.call(callDataJson)
            } catch (e: InvalidBackendDataException) {
                throw InvalidCallDataException(e)
            }
            calls.record(handle)
        }
        Function("currentCall") { LokalCallingSdk.currentCall.value?.let(calls::record) }

        AsyncFunction("accept") Coroutine { id: String -> command(id) { accept() } }
        AsyncFunction("reject") Coroutine { id: String -> command(id) { reject() } }
        AsyncFunction("hangup") Coroutine { id: String -> command(id) { hangup() } }
        AsyncFunction("setMuted") Coroutine { id: String, muted: Boolean -> command(id) { microphone.setMuted(muted) } }
        AsyncFunction("toggleMute") Coroutine { id: String -> command(id) { microphone.toggle() } }
        AsyncFunction("selectAudioRoute") Coroutine { id: String, route: String ->
            val audioRoute = AudioRoute.entries.firstOrNull { it.name == route } ?: throw UnknownAudioRouteException(route)
            command(id) { audio.select(audioRoute) }
        }

        OnStartObserving(CALLING_EVENT) {
            if (eventsJob?.isActive == true) return@OnStartObserving
            eventsJob = moduleScope.launch {
                LokalCallingSdk.events.collect { event ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(CALLING_EVENT, event.toBridgeRecord(calls.record(event.handle)))
                    if (event is CallingEvent.CallEnded || event is CallingEvent.CallFailed) {
                        endedCalls.update { (it + event.handle.context.callId).takeLast(ENDED_CALLS_KEPT) }
                    }
                }
            }
        }

        OnStopObserving(CALLING_EVENT) {
            eventsJob?.cancel()
            eventsJob = null
        }

        OnStartObserving(CURRENT_CALL_CHANGE_EVENT) {
            if (currentCallJob?.isActive == true) return@OnStartObserving
            currentCallJob = moduleScope.launch {
                LokalCallingSdk.currentCall.collect { call ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(
                        CURRENT_CALL_CHANGE_EVENT,
                        CurrentCallChangeRecord().also { it.call = call?.let(calls::record) },
                    )
                }
            }
        }

        // Only while JS listens: the SDK keeps a link that comes before, as when a push started the app, and gives it
        // once, as the current call if it's still going on.
        OnStartObserving(OPENED_FOR_CALL_EVENT) {
            if (openedJob?.isActive == true) return@OnStartObserving
            openedJob = moduleScope.launch {
                LokalCallingSdk.openedForCall.collect { call ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(OPENED_FOR_CALL_EVENT, OpenedForCallRecord().also { it.call = calls.record(call) })
                }
            }
        }

        OnStopObserving(OPENED_FOR_CALL_EVENT) {
            openedJob?.cancel()
            openedJob = null
        }

        OnStopObserving(CURRENT_CALL_CHANGE_EVENT) {
            currentCallJob?.cancel()
            currentCallJob = null
        }

        OnStartObserving(BACKEND_MESSAGE_EVENT) {
            if (backendMessagesJob?.isActive == true) return@OnStartObserving
            backendMessagesJob = moduleScope.launch {
                LokalCallingSdk.backendMessages.collect { message ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(BACKEND_MESSAGE_EVENT, message.toBridgeRecord())
                }
            }
        }

        OnStopObserving(BACKEND_MESSAGE_EVENT) {
            backendMessagesJob?.cancel()
            backendMessagesJob = null
        }

        // A finished call's summary and the call in progress's numbers, as the SDK's own JSON text: one writer, in
        // Kotlin, gives Android, iOS and JS the same keys.
        Function("liveCallQuality") { LokalCallingSdk.liveCallQuality.value?.toJson() }

        OnStartObserving(CALL_SUMMARY_EVENT) {
            if (summariesJob?.isActive == true) return@OnStartObserving
            summariesJob = moduleScope.launch {
                LokalCallingSdk.callSummaries.collect { summary ->
                    // The events have their own collector, so nothing else keeps a summary behind its call's last
                    // event. With no listener for the events there is nothing to wait for. A summary whose event
                    // never comes, as when JS reloaded between the two, is sent after the wait.
                    if (eventsJob?.isActive == true) withTimeoutOrNull(LAST_EVENT_WAIT_MILLIS) { endedCalls.first { summary.callId in it } }
                    endedCalls.update { it - summary.callId }
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(CALL_SUMMARY_EVENT, JsonTextRecord().also { it.json = summary.toJson() })
                }
            }
        }

        OnStopObserving(CALL_SUMMARY_EVENT) {
            summariesJob?.cancel()
            summariesJob = null
        }

        OnStartObserving(LIVE_CALL_QUALITY_CHANGE_EVENT) {
            if (liveQualityJob?.isActive == true) return@OnStartObserving
            liveQualityJob = moduleScope.launch {
                LokalCallingSdk.liveCallQuality.collect { quality ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(LIVE_CALL_QUALITY_CHANGE_EVENT, JsonTextRecord().also { it.json = quality?.toJson() })
                }
            }
        }

        OnStopObserving(LIVE_CALL_QUALITY_CHANGE_EVENT) {
            liveQualityJob?.cancel()
            liveQualityJob = null
        }

        // The provider's own numbers of the call in progress, as JSON text. Their keys differ by provider.
        Function("liveProviderStats") { LokalCallingSdk.liveProviderStats.value?.toString() }

        OnStartObserving(LIVE_PROVIDER_STATS_CHANGE_EVENT) {
            if (liveStatsJob?.isActive == true) return@OnStartObserving
            liveStatsJob = moduleScope.launch {
                LokalCallingSdk.liveProviderStats.collect { stats ->
                    appContext.eventEmitter(this@LokalCallingModule)?.emit(LIVE_PROVIDER_STATS_CHANGE_EVENT, JsonTextRecord().also { it.json = stats?.toString() })
                }
            }
        }

        OnStopObserving(LIVE_PROVIDER_STATS_CHANGE_EVENT) {
            liveStatsJob?.cancel()
            liveStatsJob = null
        }
    }

    private suspend fun command(id: String, run: suspend CallHandle.() -> CommandResult): CommandResultRecord =
        (calls.get(id)?.run() ?: calls.released(id)).toBridgeRecord()

    private fun provider(code: String): CallingProvider = CallingProvider.fromCode(code) ?: throw UnknownCallingProviderException(code)
}

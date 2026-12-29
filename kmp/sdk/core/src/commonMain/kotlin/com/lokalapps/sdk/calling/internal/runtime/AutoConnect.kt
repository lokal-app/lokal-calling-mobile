package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.min

/**
 * Connects by itself, with no screen needed. Each attempt gets fresh data from the app's [ConnectRequestProvider]
 * and applies it whole, as the app's connect does. Confined to [scope]'s dispatcher.
 *
 * When it connects:
 * - A call push arrives: once, at once.
 * - The user calls out: at once. Also before any connect data was applied, for an app that forgot to connect, and
 *   once more when the latest data doesn't list the call's provider.
 * - A connection the latest connect data lists drops for good: again and again, with growing delays, until the app
 *   disconnects it.
 *
 * When it doesn't:
 * - The app's provider gave no data (null: the user logged out): not until the app connects or sets another provider.
 *   A provider that throws (the backend failed) is asked again later.
 * - The provider is reconnecting by itself.
 * - It's signed in on another device: reconnecting would sign that device out.
 * - It failed with INVALID_CONFIGURATION: trying again fails the same way. A call push still tries once.
 * - The app disconnected it on purpose: not until the app connects it again.
 *
 * While the app's own connect is asking for data, it waits for that first, and asks only if the provider is still down.
 */
internal class AutoConnect(
    private val scope: CoroutineScope,
    private val connections: StateFlow<Map<CallingProvider, ProviderConnection>>,
    private val apply: suspend (ConnectRequest) -> Unit,
    /** What the app's connect request provider is told this app includes. */
    private val configurable: () -> ConfigurableProviders,
    /** How many of the app's connects are asking for data or applying it now. */
    private val appConnects: StateFlow<Int> = MutableStateFlow(0),
    private val retryDelays: List<Long> = RETRY_DELAYS,
) {
    internal class Source(val provider: ConnectRequestProvider?)

    // The app's source of connect data.

    private val sources = MutableStateFlow(Source(null))
    /** Identity also fences removal followed by reinstatement of the same callback. */
    val source: Source get() = sources.value
    /** The provider that last gave no data. No retries while it's the one set, until the app connects. */
    private var gaveNoData: ConnectRequestProvider? = null

    // Which providers to connect.

    /** Providers the latest connect data in this process lists. */
    private val wanted = mutableSetOf<CallingProvider>()
    /** Whether any connect data was applied in this process. Until then, nobody knows which providers the user is on. */
    private var dataApplied = false
    /** Providers a call is asking fresh connect data for now. The latest data may not list them; the data on its way may. */
    private val askedForCall = mutableSetOf<CallingProvider>()
    /** Providers the app disconnected on purpose. */
    private val leftAlone = mutableSetOf<CallingProvider>()
    /** The app shut the SDK down: nothing connects until the app connects again. */
    private var stopped = false

    // The work in progress, and what makes it stale.

    /** The attempt running now, or the retries after it. */
    private var retrying: Job? = null
    /**
     * Changes when the app connects, disconnects or shuts down. The app's data can take a while to come;
     * data asked for before such a change is stale, for example the previous user's.
     */
    private var epoch = 0
    /**
     * Changes when the app disconnects or shuts down. The app's own connect drops data asked for before such a
     * change, so a logout isn't undone by the data still coming. Unlike [epoch], another connect doesn't change it.
     */
    var stops = 0
        private set

    private val changesMutable = MutableStateFlow(0)
    /** Changes when [mayConnect] may have changed: new data, no data, a new source, a disconnect or a shutdown. */
    val changes: StateFlow<Int> = changesMutable.asStateFlow()
    private fun changed() = changesMutable.update { it + 1 }

    /** Any thread. Data still coming from a replaced or removed provider is dropped. */
    fun setProvider(provider: ConnectRequestProvider?) {
        // ==, not ===: a Swift provider gets a new Kotlin wrapper each time it's passed in, and == compares the Swift object.
        sources.update { if (it.provider == provider) it else Source(provider) }
        changed()
    }

    /** The app connects: these providers may be connected by this class again, also after a shutdown. */
    fun appConnecting(request: ConnectRequest) {
        leftAlone -= request.providers.map { it.provider }.toSet()
        stopped = false
        gaveNoData = null
        epoch++
        changed()
    }

    /** Connect data was applied: only [providers] are connected again after a drop. */
    fun listed(providers: Set<CallingProvider>) {
        dataApplied = true
        wanted.clear()
        wanted += providers
        changed()
    }

    /**
     * The providers the latest connect data lists, when each is connected and the app disconnected none, so the
     * app's connect can skip the backend. Null when there's no such data, or any of them isn't connected.
     */
    fun allConnected(): Set<CallingProvider>? {
        if (stopped || wanted.isEmpty()) return null
        if (wanted.any { it in leftAlone || connections.value[it]?.state != ConnectionState.CONNECTED }) return null
        return wanted.toSet()
    }

    /**
     * The providers the user is on: those the latest connect data lists, less those the app disconnected. One that
     * dropped is still among them. Empty after a shutdown, and before any connect data.
     */
    fun session(): Set<CallingProvider> = if (stopped) emptySet() else wanted - leftAlone

    fun disconnected(provider: CallingProvider) {
        leftAlone += provider
        epoch++
        stops++
        changed()
    }

    /** Until the app connects again. */
    fun stop() {
        stopped = true
        epoch++
        stops++
        retrying?.cancel()
        changed()
    }

    /**
     * A call push arrived: connects [provider] now unless it's connected or on its way, so the call can ring.
     * Not a provider the app disconnected, or one signed in on another device. [cantRing] hears why when the call
     * surely won't ring, so iOS can end the call it already shows instead of letting it ring for nothing.
     */
    fun wake(provider: CallingProvider, cantRing: (String) -> Unit = {}) {
        if (stopped) return cantRing("the SDK was shut down")
        if (provider in leftAlone) {
            Log.i { "Not connecting for a call push: the app disconnected ${provider.code}" }
            return cantRing("the app disconnected ${provider.code}")
        }

        val connection = connections.value[provider]
        if (connection.onItsWay()) return
        if (connection?.error?.code == CallingErrorCode.SIGNED_IN_ELSEWHERE) {
            Log.i { "Not connecting for a call push: ${provider.code} is signed in on another device" }
            return cantRing("${provider.code} is signed in on another device")
        }

        connectNow("a call push arrived", pushed = provider, cantRing = cantRing)
    }

    /**
     * The user is calling out on [provider]. Returns true if it's on its way: connecting, reconnecting, or down and
     * now connecting at once. False when connecting by itself can't help.
     *
     * A provider that is down connects in three cases:
     * - The latest connect data lists it: it dropped, so it's connected again.
     * - No connect data was applied yet: the app forgot to connect, or its first connect is still asking for data.
     * - The latest connect data doesn't list it: the backend's call data names it, so its connect data may by now.
     *
     * Each asks the app for fresh data once. Data that doesn't list the provider fails the call.
     */
    fun connectForCall(provider: CallingProvider): Boolean {
        if (stopped || provider in leftAlone) return false

        val connection = connections.value[provider]
        if (connection.onItsWay()) return true
        if (connection?.error?.code in LEFT_ALONE) return false

        val source = sources.value.provider
        if (source == null) {
            if (!dataApplied) reportCallBeforeConnect(provider, canConnect = false)
            return false
        }
        if (source === gaveNoData) return false

        val appIsConnecting = appConnects.value > 0
        when {
            !dataApplied && !appIsConnecting -> reportCallBeforeConnect(provider, canConnect = true)
            dataApplied && provider !in wanted ->
                Log.i { "A call names ${provider.code}, which the latest connect data doesn't list; asking the app for fresh data" }
        }
        askedForCall += provider
        connectNow("a call is starting", target = provider, called = provider)
        return true
    }

    /** The app called before it connected. Reported so its developers add the connect, even when the call works. */
    private fun reportCallBeforeConnect(provider: CallingProvider, canConnect: Boolean) {
        val extras = mapOf("provider" to provider.code, "connect_request_provider" to if (canConnect) "set" else "none")
        Log.unexpected("call_before_connect", extras) {
            if (canConnect) "A call was made before connect(); connecting ${provider.code} for it. Call connect() once the user is signed in."
            else "A call was made before connect(), and the app set no connect request provider, so ${provider.code} can't connect for it"
        }
    }

    /**
     * Whether connecting by itself may still bring [provider] up: connect data may list it, the app didn't
     * disconnect it or shut down, and the app's source of data still gives data. A backend that failed may still,
     * for a listed provider: it's tried again.
     */
    fun mayConnect(provider: CallingProvider): Boolean {
        val source = sources.value.provider
        val hasData = source != null && source !== gaveNoData
        return !stopped && provider !in leftAlone && hasData && mayBeListed(provider)
    }

    /**
     * Whether connect data lists [provider], or still may: a call is asking for fresh data now. Once that ask is
     * over, a provider the data doesn't list won't come up, also when no data was applied at all.
     */
    private fun mayBeListed(provider: CallingProvider) =
        provider in wanted || provider in askedForCall

    /**
     * Connects at once, then carries on with the usual retries if that didn't work. [target] is the provider to
     * bring up. [pushed] or [called] is set when a call push or a call out asked for it.
     */
    private fun connectNow(
        why: String,
        pushed: CallingProvider? = null,
        target: CallingProvider? = pushed,
        called: CallingProvider? = null,
        cantRing: (String) -> Unit = {},
    ) {
        // Waiting out a retry delay would miss the call.
        val previous = retrying
        // This scope runs a coroutine at once, up to its next wait: a new one when started, a cancelled one when
        // cancelled. So [retrying] holds the new attempt before either happens. Otherwise an attempt that fails
        // before waiting would take itself for a replaced one, and a cancelled one for the one still running.
        val attempting = scope.launch(start = CoroutineStart.LAZY) {
            val thisAttempt = coroutineContext[Job]
            try {
                attempt(why, pushed = pushed, target = target, called = called, cantRing = cantRing)
            } finally {
                // A newer attempt replaced this one: it answers the same calls, so their ask isn't over.
                val replaced = retrying !== thisAttempt
                if (!replaced) endCallAsks()
            }
            if (needed()) {
                retrying = null
                retry(attemptsMade = 1)
            }
        }
        retrying = attempting
        previous?.cancel()
        attempting.start()
    }

    /** The calls' ask for fresh data is over: a provider the data still doesn't list won't come up. */
    private fun endCallAsks() {
        if (askedForCall.isEmpty()) return
        askedForCall.clear()
        changed()
    }

    fun start() {
        scope.launch {
            combine(connections, sources) { _, _ -> needed() }.collect { if (it) retry() }
        }
    }

    /** Whether a provider the latest connect data lists is down for good, and the app can still give data for it. */
    private fun needed(): Boolean {
        val source = sources.value.provider
        if (stopped || source == null || source === gaveNoData) return false
        // Only providers the latest connect data in this process lists: from the app's connect, or the SDK's own.
        return wanted.any { it !in leftAlone && connections.value[it].lostForGood() }
    }

    /** Connecting, connected or reconnecting: nothing to do for it. */
    private fun ProviderConnection?.onItsWay() =
        this != null && (state == ConnectionState.CONNECTING || state == ConnectionState.CONNECTED || state == ConnectionState.RECONNECTING)

    /** Disconnected, and not for a reason that trying again can't fix. */
    private fun ProviderConnection?.lostForGood() =
        this != null && state == ConnectionState.DISCONNECTED && error?.code !in LEFT_ALONE

    /** Attempts until nothing is [needed], waiting longer before each one. */
    private fun retry(attemptsMade: Int = 0) {
        if (retrying?.isActive == true) return
        retrying = scope.launch {
            var made = attemptsMade
            while (needed()) {
                if (made > 0) {
                    val wait = retryDelays[min(made - 1, retryDelays.lastIndex)]
                    Log.i { "Connecting again in ${wait}ms" }
                    delay(wait)
                    if (!needed()) break
                }
                made++
                attempt("the connection dropped for good")
            }
        }
    }

    /**
     * Asks the app for data and applies it. [target] is the provider this attempt is for; null for every provider
     * the latest data lists. [pushed] or [called] is set when a call push or a call out asked for it.
     */
    private suspend fun attempt(
        why: String,
        pushed: CallingProvider? = null,
        target: CallingProvider? = pushed,
        called: CallingProvider? = null,
        cantRing: (String) -> Unit = {},
    ) {
        if (appConnects.value > 0 && appsConnectDidIt(why, target, pushed, cantRing)) return

        val snapshot = sources.value
        val provider = snapshot.provider
        if (provider == null) {
            Log.unexpected("no_connect_request_provider", mapOf("why" to why)) {
                "Can't connect by itself ($why): the app set no connect request provider"
            }
            return cantRing("the app set no connect request provider")
        }

        Log.i { "Connecting by itself: $why" }
        val asked = epoch
        val answer = ask(provider) ?: return
        val superseded = asked != epoch || sources.value !== snapshot
        if (superseded) {
            Log.i { "Dropped connect data from a superseded request" }
            return
        }

        val request = answer.request
        if (request == null) {
            // Nobody to connect, for example after a logout: asking again won't change that.
            gaveNoData = provider
            changed()
            if (pushed != null) cantRing("the app gave no connect data")
            Log.w { "The app gave no connect data; not trying again until the app connects" }
            return
        }
        if (gaveNoData != null) {
            gaveNoData = null
            changed()
        }

        Log.d { "The app gave connect data: $request" }
        reportUnknownProviders(request)
        reportIfNotListed(request, pushed, called, cantRing)
        // Never one the app disconnected, even if the app's data lists it.
        apply(request.copy(providers = request.providers.filter { it.provider !in leftAlone }))
    }

    /**
     * The app's own connect is under way: waits for it, as the backend would only be asked the same thing twice.
     * Returns true when there's nothing left to do: it brought [target] up (or, with no target, everything needed),
     * or it left [target] with a failure that trying again can't fix. A call push still tries once after
     * INVALID_CONFIGURATION, as [wake] lets it, and is told when it can't ring.
     */
    private suspend fun appsConnectDidIt(why: String, target: CallingProvider?, pushed: CallingProvider?, cantRing: (String) -> Unit): Boolean {
        Log.i { "Waiting for the app's connect before connecting by itself: $why" }
        appConnects.first { it == 0 }
        val connection = target?.let { connections.value[it] }
        val up = if (target == null) !needed() else connection.onItsWay()
        if (up) {
            Log.i { "Not connecting by itself ($why): the app's connect did it" }
            return true
        }
        val failure = connection?.error?.code
        val pushTriesOnce = pushed != null && failure == CallingErrorCode.INVALID_CONFIGURATION
        if (target != null && failure in LEFT_ALONE && !pushTriesOnce) {
            Log.i { "Not connecting by itself ($why): the app's connect left ${target.code} with $failure, which trying again can't fix" }
            if (pushed != null) cantRing("${pushed.code} is signed in on another device")
            return true
        }
        return false
    }

    /** The app's answer: its data, or none. Null when it couldn't be had now, which may pass: it's tried again later. */
    private suspend fun ask(provider: ConnectRequestProvider): ConnectAnswer? =
        try {
            ConnectAnswer(provider.connectRequestInTime(configurable()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ConnectDataTimeout) {
            Log.e(throwable = e) { "Connect request provider didn't answer in time; trying again later" }
            null
        } catch (e: InvalidBackendDataException) {
            // The backend sent data the SDK can't read, which may be fixed.
            Log.unexpected("unreadable_connect_data", throwable = e) { "The connect data can't be read (${e.message}); trying again later" }
            null
        } catch (e: Exception) {
            // The backend failed.
            Log.e(throwable = e) { "Connect request provider threw; trying again later" }
            null
        }

    /** The data doesn't list the provider a call push or a call out is for: that call can't go on. */
    private fun reportIfNotListed(request: ConnectRequest, pushed: CallingProvider?, called: CallingProvider?, cantRing: (String) -> Unit) {
        val listed = request.providers.map { it.provider }
        if (pushed != null && pushed !in listed) {
            Log.unexpected("push_provider_not_in_connect_data", mapOf("provider" to pushed.code)) {
                "The connect data doesn't list ${pushed.code}, so its call push can't ring"
            }
            cantRing("the connect data doesn't list ${pushed.code}")
        }
        if (called != null && called !in listed) {
            Log.unexpected("call_provider_not_in_connect_data", mapOf("provider" to called.code)) {
                "The connect data doesn't list ${called.code}, so the call that names it can't start"
            }
        }
    }

    companion object {
        val RETRY_DELAYS = listOf(5_000L, 15_000L, 60_000L, 300_000L)
        /** Failures that trying again by itself can't fix, or would make worse. */
        private val LEFT_ALONE = setOf(CallingErrorCode.SIGNED_IN_ELSEWHERE, CallingErrorCode.INVALID_CONFIGURATION)
    }
}

/** How long the SDK waits for the app's connect data, so a backend that never answers can't hold up connecting for good. */
internal const val CONNECT_DATA_WAIT_MILLIS = 30_000L

/** The app's connect data didn't come within [CONNECT_DATA_WAIT_MILLIS]. */
internal class ConnectDataTimeout : Exception("The connect request provider didn't answer within ${CONNECT_DATA_WAIT_MILLIS / 1000} s.")

/** The app's answer to a connect request: its data, or null for none. */
private class ConnectAnswer(val request: ConnectRequest?)

/** Asks for connect data, waiting up to [CONNECT_DATA_WAIT_MILLIS]; a later answer is dropped. Throws [ConnectDataTimeout]. */
internal suspend fun ConnectRequestProvider.connectRequestInTime(providers: ConfigurableProviders): ConnectRequest? {
    // Wrapped, so "no data" (null) can be told from "no answer in time".
    val answer = withTimeoutOrNull(CONNECT_DATA_WAIT_MILLIS) { ConnectAnswer(connectRequest(providers)) }
    return (answer ?: throw ConnectDataTimeout()).request
}

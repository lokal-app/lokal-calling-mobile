package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.*
import com.lokalapps.sdk.calling.internal.runtime.*
import com.lokalapps.sdk.calling.internal.summaries.CoreSummaryFiles
import com.lokalapps.sdk.core.settings.SdkSettings
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.permissions.microphone.MicrophonePermission

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Backend-driven entry point. The SDK owns execution; providers own native sessions.
 *
 * Going to the background changes nothing: the user stays connected for as long as the OS lets the app
 * run, and providers reconnect by themselves when it comes back. A call in progress keeps going, also when the
 * user closes the app, unless [CallingOptions.endCallWhenAppClosed] is on.
 */
public object LokalCallingSdk {
    // Gives Core iOS's microphone as soon as anything touches the SDK. Apps on Core's host plugin also install it at
    // launch (LokalCoreModules); this covers apps that add the SDK to Gradle by hand. Does nothing on Android.
    init { MicrophonePermission.install() }

    private val runtime by lazy {
        CallingRuntime(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), CoreSummaryFiles()).also {
            it.startOnSpeaker = options.startOnSpeaker
            it.keepCallSummaries(SdkSettings.string(KEEP_CALL_SUMMARIES_KEY)?.toBooleanStrictOrNull() ?: false)
        }
    }
    /** Latest call handle, retained after completion. An active call is not replaced by a rejected attempt. */
    public val currentCall: StateFlow<CallHandle?> get() = runtime.currentCall
    /** Lifecycle events, delivered in order to every active subscriber. Events are not replayed, so
     * subscribe before calling; use [currentCall] and [CallHandle.state] to recover the latest state. */
    public val events: SharedFlow<CallingEvent> get() = runtime.events
    /**
     * One [CallSummary] per finished call, for your own analytics: its provider, how long it took to ring and to
     * connect, its reconnects, and how it ended. Each comes after the call's last event and isn't replayed, so
     * collect at app level, from start-up.
     */
    public val callSummaries: SharedFlow<CallSummary> get() = runtime.callSummaries
    /**
     * Sends each finished call's summary to your backend through [uploader], and keeps a summary until it is sent. Set
     * it at startup, for example in your Application class. Stored summaries are handed over when it is set, after
     * each call and after [connect], oldest first.
     *
     * A summary is dropped, and reported as a non-fatal, when it has waited seven days or been tried fifteen times,
     * and the oldest go when more than fifty wait. From the first time an uploader is set, summaries are kept in
     * later runs too, before your code sets it again, as for a call that wakes a closed app. Null stops that and
     * removes the stored ones.
     *
     * At a logout, which is [disconnect] of the only provider the user is on, or [shutdown], the SDK makes one last
     * upload run, of five seconds at most, and then removes what waits, tried or not: with many waiting, the run can
     * end before some are handed over. [disconnect] returns when that is over, so sign your own session out after it
     * returns. With no user connected, as right after the app starts, neither is a logout:
     * what waits stays for the next connect.
     */
    public fun setCallSummaryUploader(uploader: CallSummaryUploader?) {
        SdkSettings.setString(KEEP_CALL_SUMMARIES_KEY, (uploader != null).toString())
        runtime.setCallSummaryUploader(uploader)
    }
    /**
     * The call in progress, measured so far: the numbers its [CallSummary.quality] will end with, for showing during
     * the call. Null with no call, and until the provider measured something. It changes about every two seconds
     * at best, and how often depends on the provider: see its guide.
     */
    public val liveCallQuality: StateFlow<CallQuality?> get() = runtime.liveCallQuality
    /**
     * The call in progress, in its provider's own numbers so far: what its [CallSummary.providerStats] will end
     * with, such as jitter on Stream or the quality score on Agora. The provider owns the keys and its guide lists
     * them. Null with no call, until the provider measured something, and for a provider that has none. It
     * changes with [liveCallQuality].
     */
    public val liveProviderStats: StateFlow<JsonObject?> get() = runtime.liveProviderStats
    /**
     * [liveProviderStats] as JSON text, for code that can't read a `JsonObject`. Swift is one: it sees a `JsonObject`
     * as a dictionary it can't fill when a value is a list, and the dictionary's own text isn't JSON.
     */
    public val liveProviderStatsJson: StateFlow<String?> get() = runtime.liveProviderStatsJson
    /**
     * Messages your backend sends the app over a provider's connection, such as "game switched" or "balance
     * recharged": see [BackendMessage]. They come only while the provider is connected. Each goes to whoever
     * listens when it comes. Those that come before anyone listens, as when a push started the app, are kept for
     * the first listener, the newest 20, and are gone once it has them: so collect at app level, from start-up.
     * A provider's kept messages are dropped when it's disconnected.
     */
    public val backendMessages: SharedFlow<BackendMessage> get() = runtime.backendMessages
    /** Provider startup hook: register one retained instance per provider; repeat registration uses that same instance. */
    @CallingProviderApi
    public fun register(handler: CallingProviderHandler): Unit = runtime.register(handler)
    /** Modules call this when included but unsupported on this platform. */
    @CallingProviderApi
    public fun registerUnavailable(provider: CallingProvider, reasonCode: String, reasonMessage: String, metadata: ProviderMetadata): Unit =
        runtime.registerUnavailable(provider, reasonCode, reasonMessage, metadata)
    /**
     * Which providers can take a call right now: `available` are connected; `unavailable` aren't, with the reason,
     * such as `not_connected`. Send it to your backend when starting a call, so it picks a provider this phone can use.
     */
    public fun providerStatus(): ProviderStatusReport = runtime.providerStatus()
    /**
     * Which providers this app includes that the backend's connect data can set up, connected or not. It changes
     * only with an app update. The connect request provider gets it too; also send it with the push token.
     */
    public fun configurableProviders(): ConfigurableProviders = runtime.configurableProviders()

    /** Login status of every registered provider. */
    public val connections: StateFlow<Map<CallingProvider, ProviderConnection>> get() = runtime.connections
    /**
     * Brings the user online with your backend's latest connect data, which the SDK asks [setConnectRequestProvider] for.
     * The data is the full set of providers the user should be on: each listed provider connects or takes its new
     * data (a new login token alone keeps it online), and a connected provider it no longer lists is disconnected.
     * A provider with a call in progress gets its change when the call ends. Returns once every change is done.
     *
     * When every provider the latest connect data listed is already connected, it returns at once, each one
     * `Online`, without asking your backend. Call it like that before each call. Pass [forceFetchConfig] to ask
     * the backend anyway, for example when you know its settings or providers changed.
     */
    public suspend fun connect(forceFetchConfig: Boolean = false): ConnectResult = runtime.connect(forceFetchConfig)
    /** Called whenever a provider needs fresh credentials. Pass null to remove it. */
    public fun setCredentialProvider(provider: CallingCredentialProvider?): Unit = runtime.setCredentialProvider(provider)
    /**
     * The app's check of a call's steps with its backend, such as the accept: see [CallStepHandler]. Set it with the
     * credential provider, in your `Application` class on Android: a call can be accepted from its notification with
     * no screen open. Null, the default: no check, and an accept goes on as usual. Pass null to remove it.
     */
    public fun setCallStepHandler(handler: CallStepHandler?): Unit = runtime.setCallStepHandler(handler)
    /**
     * Whether a call can ring while none of the app's screens is visible, without asking. On Android it needs
     * notifications allowed for the app (`POST_NOTIFICATIONS` on Android 13 and newer) and the SDK's "Incoming calls"
     * channel left on; when false, calls are missed unless the app is open. The SDK doesn't ask: your app does, with
     * Lokal Core's `Permissions.request(Permission.Notifications)`. Always true on iOS, where CallKit rings.
     */
    public val canRingInBackground: Boolean get() = runtime.canRingInBackground
    /** The app's options now: the saved ones, else [CallingOptions]' defaults. */
    public val options: CallingOptions
        get() = CallingOptions(
            startOnSpeaker = SdkSettings.string(START_ON_SPEAKER_KEY)?.toBooleanStrictOrNull() ?: DEFAULT_OPTIONS.startOnSpeaker,
            foregroundRingingEnabled = SdkSettings.string(FOREGROUND_RINGING_KEY)?.toBooleanStrictOrNull() ?: DEFAULT_OPTIONS.foregroundRingingEnabled,
            ringtone = SdkSettings.string(RINGTONE_KEY),
            endCallWhenAppClosed = SdkSettings.string(END_CALL_WHEN_APP_CLOSED_KEY)?.toBooleanStrictOrNull() ?: DEFAULT_OPTIONS.endCallWhenAppClosed,
            showHangUpInNotification = SdkSettings.string(HANG_UP_IN_NOTIFICATION_KEY)?.toBooleanStrictOrNull() ?: DEFAULT_OPTIONS.showHangUpInNotification,
            callKitIconName = SdkSettings.string(CALLKIT_ICON_KEY),
            showCallsInRecents = SdkSettings.string(CALLS_IN_RECENTS_KEY)?.toBooleanStrictOrNull() ?: DEFAULT_OPTIONS.showCallsInRecents,
        )

    /**
     * Changes the app's options and saves them; see [CallingOptions] for each. [change] starts from the current
     * options, so what it doesn't set keeps its value: `configure { ringtone = picked }` changes only the ringtone, and
     * `configure { ringtone = null }` goes back to the phone's. Set them at startup, for example in your Application
     * class, and again when the user changes one. From Swift: `configure { $0.ringtone = "ring.caf" }`.
     */
    public fun configure(change: CallingOptionsBuilder.() -> Unit) {
        val next = CallingOptionsBuilder(options).apply(change).build()
        SdkSettings.setString(START_ON_SPEAKER_KEY, next.startOnSpeaker.toString())
        SdkSettings.setString(FOREGROUND_RINGING_KEY, next.foregroundRingingEnabled.toString())
        SdkSettings.setString(RINGTONE_KEY, next.ringtone)
        SdkSettings.setString(END_CALL_WHEN_APP_CLOSED_KEY, next.endCallWhenAppClosed.toString())
        SdkSettings.setString(HANG_UP_IN_NOTIFICATION_KEY, next.showHangUpInNotification.toString())
        SdkSettings.setString(CALLKIT_ICON_KEY, next.callKitIconName)
        SdkSettings.setString(CALLS_IN_RECENTS_KEY, next.showCallsInRecents.toString())
        runtime.startOnSpeaker = next.startOnSpeaker
        Log.i { "Options set: $next" }
    }

    /** The user closed the app. Called by the platform, on the main thread. */
    internal fun appClosed(): Unit = runtime.appClosed(options.endCallWhenAppClosed)

    /**
     * Where the SDK gets your backend's latest connect data: for [connect], when a call push arrives, and when a
     * connection drops for good (the SDK then connects by itself, until the app disconnects it). Each time, the
     * SDK asks [provider] for fresh data; while your own [connect] is asking, it waits for that instead. Set it in your Application class, with [setCredentialProvider], so both
     * exist with no screen open. Pass null to remove it. Replacing or removing it discards connect data
     * still coming from the previous registration, including an in-flight app [connect].
     */
    public fun setConnectRequestProvider(provider: ConnectRequestProvider?): Unit = runtime.setConnectRequestProvider(provider)

    /**
     * Hands a push to the SDK: pass the data of every push your app receives, such as each FCM data
     * message, from your own push service. Returns true when it's a [CallPush], which the SDK then handles;
     * false for your app's own pushes. Any thread.
     */
    public fun handlePush(data: Map<String, String>): Boolean = runtime.handlePush(data)

    /**
     * How the SDK names the caller when a call rings with no app screen in front: Android's incoming-call
     * notification and iOS's CallKit screen. By default it reads the string `caller_name` from the call's metadata,
     * which the caller sent and nobody verified. Your function replaces that: return a name, or null for a plain
     * "Incoming call" (the metadata isn't used). If it throws, the call shows "Incoming call". Pass null to go back
     * to the default.
     */
    public fun setCallerName(name: ((CallContext) -> String?)?) { CallerName.custom = name }

    /**
     * Starts a call with your backend's call data:
     *
     * ```json
     * { "call_id": "c-789", "provider": "agora", "call_type": "audio", "push_wakes_callee": true,
     *   "title": "Asha", "image_url": "https://…", "provider_data": { … }, "metadata": { "caller_name": "Asha" } }
     * ```
     *
     * - `call_id`: your backend's ID for this call, fresh for every attempt, including retries.
     * - `provider` and `provider_data`: the provider your backend picked, and that provider's own call data (see its guide).
     * - `call_type`: optional, `audio` by default, the only type this SDK makes.
     * - `title` and `image_url` (https): optional. How the other phone shows you while it rings, sent with the
     *   invitation. The ring push's own, when your backend sends them, come first. One that can't be used is left
     *   out and reported, and the call goes on.
     * - `metadata`: optional, free-form data sent with the invitation, so the other phone sees it too. It isn't
     *   verified, so never put secrets in it and never let it grant trust. Keep it small.
     * - `push_wakes_callee`: optional, true by default. Whether your backend wakes the callee's app with a push for
     *   this call. Then, if the callee can't be reached at first, the call keeps ringing while the push wakes their
     *   app. False, for example when the callee has no push token: the call ends UNREACHABLE at once.
     *
     * Returns the call's handle at once; observe its state and [events] for the outcome.
     * @throws InvalidBackendDataException when the data can't be read; the message names the key. No call starts and
     * no event follows. See [ThrowsInvalidBackendData].
     */
    @ThrowsInvalidBackendData
    @Throws(InvalidBackendDataException::class)
    public fun call(callData: JsonElement): CallHandle = runtime.call(CallRequest.fromJson(callData))

    /** [call] for call data as JSON text. Swift apps use this one, as `call(callDataJson:)`: they can't build a JsonElement. */
    @ThrowsInvalidBackendData
    @Throws(InvalidBackendDataException::class)
    public fun call(callDataJson: String): CallHandle = runtime.call(CallRequest.fromJson(callDataJson))

    /**
     * Signs out of [provider] on purpose, ending its calls. The SDK won't connect it again by itself, also not for a
     * ring push, until your app calls [connect].
     */
    public suspend fun disconnect(provider: CallingProvider): CommandResult = runtime.disconnect(provider)
    /**
     * Closes every provider and releases their native SDKs, in the background; returns at once. Calls end DISPOSED,
     * and the other phone sees a hang-up. The SDK stops connecting by itself, also for ring pushes, and connect data
     * still coming for [connect] is dropped. Registration and your connect request and credential providers stay:
     * a later [connect] works, once the release is done. Not for a closing screen: it would end calls and the
     * connection while the app still runs.
     */
    public fun shutdown(): Unit = runtime.shutdown()
}

/** The saved options' keys ([LokalCallingSdk.options]). */
internal const val RINGTONE_KEY = "ringtone"

internal const val START_ON_SPEAKER_KEY = "start_on_speaker"

internal const val FOREGROUND_RINGING_KEY = "foreground_ringing_enabled"

internal const val END_CALL_WHEN_APP_CLOSED_KEY = "end_call_when_app_closed"

internal const val HANG_UP_IN_NOTIFICATION_KEY = "show_hang_up_in_notification"

internal const val CALLKIT_ICON_KEY = "callkit_icon_name"

internal const val CALLS_IN_RECENTS_KEY = "show_calls_in_recents"

/** Whether the app has set a call summary uploader, so summaries are kept in a run before it sets one again. */
internal const val KEEP_CALL_SUMMARIES_KEY = "keep_call_summaries"

private val DEFAULT_OPTIONS = CallingOptions()

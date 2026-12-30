package com.lokalapps.sdk.calling.demo.timeline

import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.push.BackendPush
import com.lokalapps.sdk.calling.demo.providers.DemoProviders

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.logging.LokalLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** What a timeline entry records. */
internal enum class EntryKind(val label: String) {
    EVENT("event"), COMMAND("cmd"), LOG("log"), TOKEN("token"), STATE("state"),
    /** A job of the provider's backend, which the demo plays (backend/DemoBackend.kt). */
    BACKEND("backend")
}

/**
 * One line in the timeline. [title] and [summary] are for reading at a glance;
 * [raw] holds the exact data (JSON or a stack trace) behind "Show raw".
 */
internal data class TimelineEntry(
    val id: Long,
    /** Time of day in UTC, so two phones' timelines line up. */
    val time: String,
    val kind: EntryKind,
    val title: String,
    val summary: String,
    val tone: Tone,
    /** The call this belongs to, for grouping. Null for connection-level entries. */
    val callId: String? = null,
    val raw: String? = null,
    /** A line of the provider's own library, such as Stream's, not of the SDK. */
    val vendor: Boolean = false,
) {
    /** Something the SDK asks the app to report to its error service. The Inspector makes these stand out. */
    val nonFatal: Boolean get() = kind == EntryKind.LOG && title.startsWith(NON_FATAL_TITLE)
}

/** A non-fatal's title starts with this. Its event's name follows. */
internal const val NON_FATAL_TITLE = "non_fatal"

/**
 * Everything the demo sees, in order: SDK logs, events, commands and their results, token requests,
 * and connection and call state changes. One list for the whole app, so it survives screen changes.
 * Each entry is also printed, so Logcat and Xcode get the same timeline.
 */
internal object DemoTimeline {
    const val LIMIT = 1000
    /** How many of the provider's own lines are kept. One connected Stream call logs about a thousand. */
    const val VENDOR_LIMIT = 3000
    private val list = MutableStateFlow<List<TimelineEntry>>(emptyList())
    val entries: StateFlow<List<TimelineEntry>> = list.asStateFlow()
    /** The provider's own lines, kept apart so they don't push the SDK's out. The Inspector shows them on request. */
    private val vendorList = MutableStateFlow<List<TimelineEntry>>(emptyList())
    val vendorEntries: StateFlow<List<TimelineEntry>> = vendorList.asStateFlow()
    /** One count for both lists, so their entries sort into one order. */
    private val ids = MutableStateFlow(0L)
    private var installed = false

    /** Starts recording. Safe to call more than once; only the first call does anything. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun install() {
        if (installed) return
        installed = true
        Log.setLogger(TimelineLogger)
        val scope = MainScope()
        scope.launch { LokalCallingSdk.events.collect(::event) }
        scope.launch {
            combine(LokalCallingSdk.connections, DemoProviders.selection) { all, selected -> all[selected.provider] ?: ProviderConnection() }.distinctUntilChanged().collect {
                add(EntryKind.STATE, "connection", it.state.name + (it.error?.let { e -> " · ${e.code}" } ?: ""),
                    toneOf(it), raw = it.toJson().pretty())
            }
        }
        scope.launch {
            LokalCallingSdk.currentCall.flatMapLatest { call -> call?.state?.map { call.callId to it } ?: emptyFlow() }
                .distinctUntilChanged().collect { (callId, state) ->
                    add(EntryKind.STATE, "call", state.describe(), toneOf(state), callId, state.toJson().pretty())
                }
        }
        val status = LokalCallingSdk.providerStatus()
        // Both lists: until it connects, a provider may report itself unavailable, as Agora does with not_connected.
        val summary = (status.available.map { "${it.provider.code} available" } +
            status.unavailable.map { "${it.provider.code} unavailable (${it.reasonCode})" }).joinToString().ifEmpty { "no provider registered" }
        add(EntryKind.STATE, "providerStatus()", summary, Tone.NEUTRAL, raw = Json.parseToJsonElement(status.toJson()).pretty())
    }

    fun clear() { list.value = emptyList(); vendorList.value = emptyList() }

    /** Records an SDK call: what went in and exactly what came out. */
    fun command(name: String, input: JsonElement?, output: JsonElement, error: CallingError? = null, callId: String? = null) {
        add(EntryKind.COMMAND, name, error?.let { "Rejected · ${it.code}" } ?: "Accepted", if (error == null) Tone.GOOD else Tone.BAD,
            callId, buildJsonObject { put("input", input ?: JsonNull); put("output", output) }.pretty())
    }

    fun command(name: String, input: JsonElement?, result: CommandResult, callId: String? = null) =
        command(name, input, result.toJson(), (result as? CommandResult.Rejected)?.error, callId)

    /** Records an SDK call that returns a plain answer, not a command result: the answer is the summary. */
    fun answer(name: String, answer: JsonElement, good: Boolean, callId: String? = null) {
        add(EntryKind.COMMAND, name, answer.toString().trim('"'), if (good) Tone.GOOD else Tone.BAD, callId,
            buildJsonObject { put("output", answer) }.pretty())
    }

    /**
     * Records a call that threw instead of answering. An SDK call answers with a result, so its throw is
     * [unexpected] and is reported. The demo's own token answer may throw on purpose: the tester picks a refused
     * token, or edits a test document until it is invalid. The entry's raw text holds the stack trace, with the
     * error's class.
     */
    fun threw(name: String, input: JsonElement?, error: Throwable, callId: String? = null, unexpected: Boolean = true) {
        if (error is CancellationException) return
        // The entry's title is the name already.
        val summary = error.message?.takeIf { it.isNotBlank() }?.let { "Threw: $it" } ?: "Threw with no message"
        add(EntryKind.COMMAND, name, summary, Tone.BAD, callId, (input?.let { "input:\n${it.pretty()}\n\n" } ?: "") + error.stackTraceToString())
        if (unexpected) Log.unexpected("demo_sdk_call_threw", mapOf("call" to name) + (callId?.let { mapOf("call_id" to it) } ?: emptyMap()), error) { "The demo's SDK call threw: $name" }
    }

    /** Records an SDK call the demo didn't make, because its test document is invalid. */
    /** A push the backend would send. The line carries the push's JSON, so tools/simulate_push.py can relay it. */
    fun push(push: BackendPush) {
        add(EntryKind.COMMAND, PUSH_TITLE, push.toJson(), Tone.INFO, push.callId, push.toJson())
    }

    /** The timeline title of [push] lines. */
    const val PUSH_TITLE = "push for the backend"

    fun notSent(name: String, document: String, problem: String) {
        add(EntryKind.COMMAND, name, "Not sent: $document is invalid", Tone.BAD, raw = problem)
    }

    /** Records a backend job the demo played: what went in, and what came out or why it failed. */
    fun backend(name: String, input: JsonElement?, output: JsonElement?, error: String?) {
        add(EntryKind.BACKEND, name, error?.let { "Failed · $it" } ?: "Done", if (error == null) Tone.GOOD else Tone.BAD,
            raw = buildJsonObject { put("input", input ?: JsonNull); put("output", output ?: JsonNull); error?.let { put("error", it) } }.pretty())
    }

    /** Records the SDK asking the app for tokens, and the app's answer. */
    fun token(request: CredentialRequest, answer: JsonObject) {
        val items = (request.data["tokens"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val scopes = items.mapNotNull { (it["scope"] as? JsonPrimitive)?.contentOrNull }.ifEmpty { listOf("unknown") }
        val callId = items.firstNotNullOfOrNull { (it["call_id"] as? JsonPrimitive)?.contentOrNull }
        add(EntryKind.TOKEN, "${scopes.joinToString(" and ")} token${if (scopes.size > 1) "s" else ""}", "Answered with ${answer.keys.joinToString().ifEmpty { "nothing" }}", Tone.WARN, callId,
            buildJsonObject { put("request", request.toJsonObject()); put("answer", answer) }.pretty())
    }

    private fun event(event: CallingEvent) {
        val summary = when (event) {
            is CallingEvent.CallEnded -> "${event.reason} · ${event.durationSeconds}s"
            is CallingEvent.CallFailed -> "${event.error.code} · ${event.error.message}"
            else -> event.call.provider.code
        }
        val tone = when (event) {
            is CallingEvent.CallFailed -> Tone.BAD
            is CallingEvent.CallEnded -> Tone.NEUTRAL
            else -> Tone.INFO
        }
        add(EntryKind.EVENT, event.typeName, summary, tone, event.callId, event.toJson().pretty())
    }

    private fun add(kind: EntryKind, title: String, summary: String, tone: Tone, callId: String? = null, raw: String? = null,
        vendor: Boolean = false) {
        val time = timeOfDay()
        println("LokalCallingDemo $time ${kind.label} $title: $summary${callId?.let { " [$it]" } ?: ""}")
        val entry = TimelineEntry(ids.updateAndGet { it + 1 }, time, kind, title, summary, tone, callId, raw, vendor)
        if (vendor) vendorList.update { (it + entry).takeLast(VENDOR_LIMIT) } else list.update { (it + entry).takeLast(LIMIT) }
    }

    /** The SDK's logs. Every level is kept; nothing is filtered or hidden. A line's tag comes first, as `<tag>`. */
    private object TimelineLogger : LokalLogger {
        override fun d(tag: String?, forceLog: Boolean, message: () -> String) = log("debug", Tone.NEUTRAL, tagged(tag, message()), vendor = vendor(tag))
        override fun i(tag: String?, forceLog: Boolean, message: () -> String) = log("info", Tone.NEUTRAL, tagged(tag, message()), vendor = vendor(tag))
        override fun w(tag: String?, forceLog: Boolean, message: () -> String) = log("warning", Tone.WARN, tagged(tag, message()), vendor = vendor(tag))
        override fun e(throwable: Throwable?, tag: String?, forceLog: Boolean, message: () -> String) =
            log("error", Tone.BAD, tagged(tag, message()), throwable?.stackTraceToString(), vendor(tag))

        /** The Stream provider tags every line of Stream's own log "Stream" or "Stream/...". */
        private fun vendor(tag: String?) = tag == VENDOR_TAG || tag?.startsWith("$VENDOR_TAG/") == true
        private const val VENDOR_TAG = "Stream"

        /** Stream's own lines carry a tag that starts with "Stream", which tells them from the SDK's. */
        private fun tagged(tag: String?, message: String) = if (tag == null) message else "<$tag> $message"
        override fun nonFatal(throwable: Throwable, extras: Map<String, String>, message: () -> String) =
            log(listOfNotNull(NON_FATAL_TITLE, extras["event"]).joinToString(" · "), Tone.BAD, message(), "$extras\n\n${throwable.stackTraceToString()}")

        private fun log(level: String, tone: Tone, message: String, raw: String? = null, vendor: Boolean = false) =
            add(EntryKind.LOG, level, message, tone, CALL_ID.find(message)?.groupValues?.get(1), raw, vendor)

        private val CALL_ID = Regex("callId=([^,\\s]+)")
    }
}

private fun toneOf(connection: ProviderConnection) = when (connection.state) {
    ConnectionState.CONNECTED -> Tone.GOOD
    ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> Tone.WARN
    else -> if (connection.error != null) Tone.BAD else Tone.NEUTRAL
}

private fun toneOf(state: CallState) = when (val status = state.status) {
    is CallStatus.Failed -> Tone.BAD
    is CallStatus.Ended, CallStatus.Idle -> Tone.NEUTRAL
    is CallStatus.Ongoing -> if (status.phase == CallPhase.RECONNECTING) Tone.WARN else Tone.INFO
}

private fun CallState.describe(): String {
    val base = when (val status = status) {
        CallStatus.Idle -> "Idle"
        is CallStatus.Ongoing -> status.phase.name + when (peer) {
            PeerStatus.NONE -> ""
            PeerStatus.RINGING -> " · ringing there"
            PeerStatus.RECONNECTING -> " · waiting for them"
            PeerStatus.ON_HOLD -> " · they're on hold"
        }
        is CallStatus.Ended -> "Ended · ${status.reason}"
        is CallStatus.Failed -> "Failed · ${status.error.code}"
    }
    return "$base · mic ${if (microphoneMuted) "muted" else "on"} · sound ${audioRoute.name.lowercase().replace('_', ' ')}${if (onHold) " · on hold" else ""}"
}

/** The whole timeline as plain text, oldest first, raw data included: for pasting into a bug report. */
internal fun List<TimelineEntry>.asText(): String = joinToString("\n\n") { entry ->
    buildString {
        append("${entry.time} UTC ${entry.kind.label} ${entry.title}: ${entry.summary}")
        entry.callId?.let { append(" [call $it]") }
        entry.raw?.let { append("\n").append(it) }
    }
}

/** One SDK call, exactly: what went in, what came out, and when. */
internal data class SdkExchange(val input: JsonElement?, val output: JsonElement, val time: String = timeOfDay())

/** HH:mm:ss.SSS in UTC. */
@OptIn(ExperimentalTime::class)
internal fun timeOfDay(): String {
    val ms = Clock.System.now().toEpochMilliseconds() % 86_400_000
    fun two(n: Long) = n.toString().padStart(2, '0')
    return "${two(ms / 3_600_000)}:${two(ms / 60_000 % 60)}:${two(ms / 1_000 % 60)}.${(ms % 1_000).toString().padStart(3, '0')}"
}

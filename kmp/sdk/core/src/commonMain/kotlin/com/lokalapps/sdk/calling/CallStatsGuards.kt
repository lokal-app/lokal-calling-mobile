package com.lokalapps.sdk.calling

import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * Keeps a fault in a call's numbers away from the call. The numbers are for reading later; the call must go on
 * without them. The first fault is reported once, as a non-fatal, and the numbers stop for that call: what was
 * added up may be wrong, so the summary then has none.
 *
 * A provider wraps the code that adds up a call's numbers in [run]. Not thread-safe: one owner uses it.
 */
@CallingProviderApi
public class CallStatsGuard(
    provider: String,
    private val report: (step: String, cause: Throwable) -> Unit = { step, cause ->
        Log.unexpected("call_stats_failed", mapOf("provider" to provider, "step" to step), cause) {
            "The call's numbers stopped; the call goes on: provider=$provider, step=$step, problem=$cause"
        }
    },
) {
    /** Whether a fault happened in this call. */
    public var broken: Boolean = false
        private set

    /** Runs [block], or nothing once a fault happened. Null after a fault. */
    public fun <T> run(step: String, block: () -> T): T? {
        if (broken) return null
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            broken = true
            report(step, e)
            null
        }
    }

    /** A new call starts clean. */
    public fun reset() { broken = false }
}

/**
 * Reads a call's numbers from the vendor's SDK, as in the vendor's own callbacks. Any fault gives null and is
 * reported once, as a non-fatal: the call goes on without that number. That includes an error such as a field
 * missing from another version of the vendor's SDK, which would otherwise stop the app.
 */
@CallingProviderApi
public class CallStatsReading(
    provider: String,
    private val report: (part: String, cause: Throwable) -> Unit = { part, cause -> reportNotRead(provider, part, null, cause) },
) {
    @Volatile private var reported = false

    /** What [block] read, or null after a fault in it. */
    public fun <T> read(part: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        if (!reported) { reported = true; report(part, e) }
        null
    }
}

/**
 * Runs one watcher of a call's numbers. Any fault ends that watcher alone, never the call or the app, and is
 * reported as a non-fatal. That includes an error such as a method missing from another version of the vendor's
 * SDK, which nothing else would catch.
 */
@CallingProviderApi
public fun CoroutineScope.watchingCallStats(
    provider: String,
    part: String,
    callId: String,
    report: (part: String, cause: Throwable) -> Unit = { name, cause -> reportNotRead(provider, name, callId, cause) },
    block: suspend () -> Unit,
): Job = launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        report(part, e)
    }
}

private fun reportNotRead(provider: String, part: String, callId: String?, cause: Throwable) =
    Log.unexpected("stats_not_read", listOfNotNull("provider" to provider, "part" to part, callId?.let { "call_id" to it }).toMap(), cause) {
        "A part of the call's numbers could not be read; the call goes on: provider=$provider, part=$part, callId=$callId, problem=$cause"
    }

package com.lokalapps.sdk.calling.stream.call

import com.lokalapps.sdk.core.logging.Log
import io.getstream.log.Priority
import io.getstream.log.StreamLog
import io.getstream.log.StreamLogger

/** Sends Stream's own log lines through Lokal's log, so they show where the SDK's lines do. */
internal object StreamLogs {
    /** The tag every one of Stream's lines carries, before Stream's own. */
    private const val TAG = "Stream"

    /**
     * Stream has one logger for the whole app. One that is already there stays: the app, or another of Stream's
     * libraries, chose it, and Stream's own client leaves it alone too.
     */
    fun install(detailed: Boolean) {
        if (StreamLog.isInstalled) return
        val least = level(detailed)
        StreamLog.install(object : StreamLogger {
            override fun log(priority: Priority, tag: String, message: String, throwable: Throwable?) {
                val from = "$TAG/$tag"
                when (priority) {
                    Priority.VERBOSE, Priority.DEBUG -> Log.d(tag = from) { line(message, throwable) }
                    Priority.INFO -> Log.i(tag = from) { message }
                    Priority.WARN -> Log.w(tag = from) { line(message, throwable) }
                    // A warning here: Stream calls routine things errors, such as a network path that didn't work.
                    // A real failure reaches the app from the SDK itself, with a code.
                    Priority.ERROR, Priority.ASSERT -> Log.w(tag = from) { line(message, throwable) }
                }
            }
        })
        StreamLog.setValidator { priority, _ -> priority.level >= least.level }
    }

    /**
     * The least of Stream's levels that is logged. In an app built for debugging, everything but Stream's most
     * detailed level, which is a line for almost every step it takes. In any other build, info and above: Stream
     * builds each line before it is handed over, so a line nobody reads still costs the call something.
     */
    fun level(detailed: Boolean): Priority = if (detailed) Priority.DEBUG else Priority.INFO

    private fun line(message: String, throwable: Throwable?) = if (throwable == null) message else "$message, problem=$throwable"
}

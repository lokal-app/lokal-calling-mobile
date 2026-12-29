package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The summaries of finished calls that wait to be uploaded. Each is two files: the summary's JSON, written once, and a
 * small header that counts the tries to upload it. The header is written last and deleted first, so a header always
 * means a complete summary.
 *
 * One operation runs at a time. No function throws for a file problem: a file that can't be deleted stays for the next
 * sweep to meet again. [onDropped] hears of every summary the store gives up on. It runs inside the store's lock, so
 * it must not call the store.
 */
internal class CallSummaryStore(
    private val files: SummaryFiles,
    private val now: () -> Long,
    private val onDropped: (Dropped) -> Unit,
) {
    enum class DropReason { BROKEN, TOO_OLD, TOO_MANY_TRIES, OVER_CAP, NOT_SAVED }

    /** A summary the store gave up on. [name] is its base name, or the file's whole name when that can't be read. */
    data class Dropped(val reason: DropReason, val name: String, val tries: Int? = null, val ageMillis: Long? = null)

    /** A stored summary that waits to be uploaded. */
    data class Waiting(val base: String, val savedAt: Long, val tries: Int)

    private val lock = Mutex()

    /**
     * Stores [summaryJson] as the summary of [callId], in place of an older one of the same call. False when it wasn't
     * stored, also when the cap dropped it at once.
     */
    suspend fun save(callId: String, summaryJson: String): Boolean = lock.withLock {
        val key = callKey(callId)
        // One call has one stored summary.
        listing().stored.filter { it.callKey == key }.forEach { deletePair(it.base) }
        val base = summaryBaseName(now().coerceAtLeast(0), key)
        if (!files.write(base + SUMMARY_SUFFIX, summaryJson)) {
            files.delete(base + SUMMARY_SUFFIX)
            onDropped(Dropped(DropReason.NOT_SAVED, base))
            return@withLock false
        }
        if (!files.write(base + HEADER_SUFFIX, headerText(0))) {
            deletePair(base)
            onDropped(Dropped(DropReason.NOT_SAVED, base))
            return@withLock false
        }
        val complete = listing().stored.filter { it.complete }.sortedWith(oldestFirst)
        val overCap = complete.take((complete.size - MAX_STORED).coerceAtLeast(0))
        overCap.forEach { drop(DropReason.OVER_CAP, it.base, it.savedAt) }
        overCap.none { it.base == base }
    }

    /**
     * The sweep: deletes what is broken, too old, tried too often or over the cap, in that order, and returns the rest,
     * oldest first. A summary's age comes from its name, so only the headers are read.
     */
    suspend fun waiting(): List<Waiting> = lock.withLock {
        try { sweep() } catch (_: SummaryFilesUnavailable) {
            // Nothing is dropped for a file that can't be read now, and nothing is uploaded: the next run tries again.
            Log.w { "Stored call summaries can't be read right now; leaving them for later" }
            emptyList()
        }
    }

    private suspend fun sweep(): List<Waiting> {
        val listing = listing()
        listing.broken.forEach { name ->
            files.delete(name)
            onDropped(Dropped(DropReason.BROKEN, name))
        }
        val time = now()
        val kept = mutableListOf<Waiting>()
        for (stored in listing.stored.sortedWith(oldestFirst)) {
            val tries = if (stored.complete) readTries(stored.base) else null
            when {
                tries == null -> drop(DropReason.BROKEN, stored.base, stored.savedAt)
                // A time in the future gives a negative age, which isn't old.
                time - stored.savedAt > MAX_AGE_MILLIS -> drop(DropReason.TOO_OLD, stored.base, stored.savedAt, tries)
                tries >= MAX_TRIES -> drop(DropReason.TOO_MANY_TRIES, stored.base, stored.savedAt, tries)
                else -> kept += Waiting(stored.base, stored.savedAt, tries)
            }
        }
        val overCap = (kept.size - MAX_STORED).coerceAtLeast(0)
        kept.take(overCap).forEach { drop(DropReason.OVER_CAP, it.base, it.savedAt, it.tries) }
        return kept.drop(overCap)
    }

    /**
     * Counts a try to upload [waiting], then returns its summary's JSON text. The try is counted first, so a summary
     * that stops the app each time still runs out of tries. A try that can't be counted is still made. Null when the
     * summary is gone or can't be read, which also deletes it.
     */
    suspend fun startTry(waiting: Waiting): String? = lock.withLock {
        try { countedTry(waiting) } catch (_: SummaryFilesUnavailable) { null }
    }

    private suspend fun countedTry(waiting: Waiting): String? {
        val summaryName = waiting.base + SUMMARY_SUFFIX
        val tries = readTries(waiting.base)
        if (tries == null) {
            // Removed since the sweep, by a newer save or a clear: nothing is left to drop.
            if (files.read(summaryName) == null && files.read(waiting.base + HEADER_SUFFIX) == null) return null
            drop(DropReason.BROKEN, waiting.base, waiting.savedAt)
            return null
        }
        // Read before the try is counted: storage that can't be read now mustn't cost a try nobody made.
        val text = files.read(summaryName)
        if (text == null) {
            drop(DropReason.BROKEN, waiting.base, waiting.savedAt, tries)
            return null
        }
        files.write(waiting.base + HEADER_SUFFIX, headerText(tries + 1))
        return text
    }

    /** Takes back the try [startTry] counted for [waiting], when no upload was made after all. */
    suspend fun undoTry(waiting: Waiting) {
        lock.withLock {
            try {
                // Only when the count is the one that try wrote. If its write failed, there is nothing to take back.
                if (readTries(waiting.base) == waiting.tries + 1) files.write(waiting.base + HEADER_SUFFIX, headerText(waiting.tries))
            } catch (_: SummaryFilesUnavailable) {
                // The try stays counted: storage can't be written now.
            }
        }
    }

    /** Removes [waiting], after it was sent or refused. True when both of its files are gone. */
    suspend fun remove(waiting: Waiting): Boolean = lock.withLock { deletePair(waiting.base) }

    /** Removes every summary, as at logout. True when none is left. */
    suspend fun clear(): Boolean = lock.withLock { files.clear() }

    /** How many complete summaries are stored. */
    suspend fun count(): Int = lock.withLock { listing().stored.count { it.complete } }

    /** One call's files, as the folder lists them. */
    private class Stored(val base: String, val savedAt: Long, val callKey: String) {
        var hasSummary = false
        var hasHeader = false
        val complete get() = hasSummary && hasHeader
    }

    private class Listing(val stored: List<Stored>, val broken: List<String>)

    private suspend fun listing(): Listing {
        val stored = mutableMapOf<String, Stored>()
        val broken = mutableListOf<String>()
        for (name in files.names()) {
            val parsed = parseSummaryFileName(name)
            if (parsed == null) {
                broken += name
                continue
            }
            val entry = stored.getOrPut(parsed.base) { Stored(parsed.base, parsed.savedAt, parsed.callKey) }
            if (parsed.isHeader) entry.hasHeader = true else entry.hasSummary = true
        }
        return Listing(stored.values.toList(), broken.sorted())
    }

    /** Deletes both files of [base], and tells [onDropped] why. */
    private suspend fun drop(reason: DropReason, base: String, savedAt: Long, tries: Int? = null) {
        deletePair(base)
        onDropped(Dropped(reason, base, tries, now() - savedAt))
    }

    /** The header first, then the summary. Both are tried, so a file that stays is met again as a broken one. */
    private suspend fun deletePair(base: String): Boolean {
        val headerGone = files.delete(base + HEADER_SUFFIX)
        val summaryGone = files.delete(base + SUMMARY_SUFFIX)
        return headerGone && summaryGone
    }

    /** The tries in [base]'s header, or null when the header can't be read or isn't of this format. */
    private suspend fun readTries(base: String): Int? {
        val text = files.read(base + HEADER_SUFFIX) ?: return null
        val header = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        if ((header["format"] as? JsonPrimitive)?.intOrNull != FORMAT) return null
        return (header["tries"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
    }

    private fun headerText(tries: Int) = buildJsonObject { put("format", FORMAT); put("tries", tries) }.toString()

    companion object {
        /** A summary older than this is dropped. */
        const val MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000

        /** A summary tried this many times is dropped. Uploads go several at once, so a dead network costs each of them a try. */
        const val MAX_TRIES = 15

        /** The most summaries kept. The oldest go first. */
        const val MAX_STORED = 50

        /** The header's format. A header of another format is broken. */
        const val FORMAT = 1

        private val oldestFirst = compareBy<Stored>({ it.savedAt }, { it.base })
    }
}

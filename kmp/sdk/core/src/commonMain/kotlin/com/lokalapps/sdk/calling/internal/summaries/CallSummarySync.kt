package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.calling.CallSummaryUpload
import com.lokalapps.sdk.calling.CallSummaryUploader
import com.lokalapps.sdk.calling.internal.summaries.CallSummaryStore.Waiting
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hands the stored summaries to the app's uploader, oldest first and up to [MAX_AT_ONCE] at a time. One run goes at a
 * time. A run stops starting uploads at the first [CallSummaryUpload.TRY_LATER]: the network is likely down, and
 * each further try would use one of a summary's tries for nothing.
 *
 * Everything here runs on [scope]'s dispatcher, which runs one thing at a time.
 */
internal class CallSummarySync(
    private val store: CallSummaryStore,
    private val scope: CoroutineScope,
    /** Whether a call is in progress. No run starts then: the uploads would share its network. */
    private val callInProgress: () -> Boolean = { false },
    /** Where lost summaries are noted. The store's own drops must be noted there too. */
    private val losses: SummaryLosses = SummaryLosses(),
) {
    /** Whether finished calls' summaries are kept. Off, nothing is stored: an app with no uploader has no use for them. */
    var keeping = false
    private var uploader: CallSummaryUploader? = null
    private var run: Job? = null
    private var askedMeanwhile = false
    private var loggingOut = false
    private val logoutLock = Mutex()

    /** Sets the app's uploader and starts a run, or with null stops keeping summaries and removes the stored ones. */
    fun setUploader(uploader: CallSummaryUploader?) {
        this.uploader = uploader
        keeping = uploader != null
        if (uploader == null) scope.launch { store.clear() } else start()
    }

    /** Stores a finished call's summary, then starts a run. */
    fun add(callId: String, summaryJson: String) {
        if (!keeping) return
        scope.launch {
            store.save(callId, summaryJson)
            losses.report()
            start()
        }
    }

    /**
     * Starts a run, unless there is no uploader, a call is in progress or a logout is being handled. Asked during a
     * run, another follows it.
     */
    fun start() {
        if (uploader == null || callInProgress() || loggingOut) return
        if (run?.isActive == true) {
            askedMeanwhile = true
            return
        }
        run = scope.launch {
            do {
                askedMeanwhile = false
                val uploader = uploader ?: break
                val stoppedEarly = try { uploadAll(uploader, store.waiting(), stopAtTryLater = true) } finally { losses.report() }
                // After a "try later", what was added meanwhile waits for the next run too. A new uploader doesn't:
                // the answer was the old one's.
            } while (askedMeanwhile && (!stoppedEarly || this@CallSummarySync.uploader !== uploader))
        }
    }

    /**
     * The user logged out. What waits gets one last try, for up to [LOGOUT_MILLIS], and is then removed whether it was
     * sent or not: the next user's session shouldn't be left to send it. A summary stored after this began stays,
     * as for a call the logout itself ended. So does one saved after [savedBy], which a session that signed in
     * during the disconnect made.
     */
    suspend fun logout(savedBy: Long = Long.MAX_VALUE) = logoutLock.withLock {
        loggingOut = true
        var waiting = emptyList<Waiting>()
        val handled = mutableSetOf<String>()
        try {
            // Its uploads are tried again below. The backend keeps one summary per call and user.
            run?.cancel()
            run = null
            askedMeanwhile = false
            // Read even when the caller was cancelled, so the removal below has its list.
            waiting = withContext(NonCancellable) { store.waiting() }.filter { it.savedAt <= savedBy }
            val uploader = uploader
            if (uploader != null && waiting.isNotEmpty()) {
                Log.i { "Logout: one last try to upload ${waiting.size} stored call summaries" }
                withTimeoutOrNull(LOGOUT_MILLIS) { uploadAll(uploader, waiting, stopAtTryLater = false, handled) }
            }
        } finally {
            // Also when the app's code that waited for the disconnect was cancelled: the user is gone either way.
            withContext(NonCancellable) {
                for (left in waiting) {
                    if (left.base in handled) continue
                    losses.note(SummaryLosses.LOGOUT, left.base, left.tries)
                    // One that can't be deleted stays, and a later run sends it. It still names its own user.
                    if (!store.remove(left)) Log.w { "A call summary couldn't be removed at logout; a later run will send it: name=${left.base}" }
                }
            }
            loggingOut = false
            losses.report()
        }
    }

    /**
     * Uploads [waiting], up to [MAX_AT_ONCE] at once, and adds to [handled] each one that was sent or refused for good.
     * True when an upload said to try later. With [stopAtTryLater], no upload starts after that.
     */
    private suspend fun uploadAll(uploader: CallSummaryUploader, waiting: List<Waiting>, stopAtTryLater: Boolean, handled: MutableSet<String> = mutableSetOf()): Boolean {
        var tryLater = false
        val slots = Semaphore(MAX_AT_ONCE)
        coroutineScope {
            for (next in waiting) launch {
                // The semaphore hands out its slots in the order they were asked for, so the oldest go first.
                slots.withPermit {
                    if (tryLater && stopAtTryLater || this@CallSummarySync.uploader !== uploader) return@withPermit
                    val text = store.startTry(next) ?: return@withPermit
                    // The app may have set another uploader while storage was read. The summary waits for that one's run.
                    if (this@CallSummarySync.uploader !== uploader) {
                        // No upload was made, so the try isn't used up.
                        store.undoTry(next)
                        return@withPermit
                    }
                    when (upload(uploader, text)) {
                        CallSummaryUpload.SENT -> { handled += next.base; store.remove(next) }
                        CallSummaryUpload.GIVE_UP -> {
                            Log.w { "The app's uploader gave up on a call summary; removing it: name=${next.base}, tries=${next.tries + 1}" }
                            losses.note(SummaryLosses.GAVE_UP, next.base, next.tries + 1)
                            handled += next.base
                            store.remove(next)
                        }
                        CallSummaryUpload.TRY_LATER -> tryLater = true
                    }
                }
            }
        }
        return tryLater
    }

    private suspend fun upload(uploader: CallSummaryUploader, text: String): CallSummaryUpload = try {
        uploader.upload(text)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(throwable = e) { "The app's call summary uploader threw; trying again later" }
        CallSummaryUpload.TRY_LATER
    }

    companion object {
        /** The most uploads at once. */
        const val MAX_AT_ONCE = 10
        /** How long a logout waits for the last try. */
        const val LOGOUT_MILLIS = 5_000L
    }
}

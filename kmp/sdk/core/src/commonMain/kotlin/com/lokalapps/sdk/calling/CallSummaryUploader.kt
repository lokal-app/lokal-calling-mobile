package com.lokalapps.sdk.calling

/**
 * Sends a finished call's summary to your backend: see [LokalCallingSdk.setCallSummaryUploader]. The SDK keeps each
 * summary until this says what became of it, so one made with no network, or while your app's own code wasn't
 * running, is sent later.
 */
public fun interface CallSummaryUploader {
    /**
     * Sends [summaryJson], the text [CallSummary.toJson] gives, and says what happened. Called on the main thread, so
     * do the request on a thread of your own. Up to ten run at once. One that throws counts as [CallSummaryUpload.TRY_LATER].
     *
     * The same summary can come twice, as when the app stops right after sending it: your backend keeps one per call
     * and user. It takes the user from the summary's `user_id`, not from who is signed in now: a summary can wait
     * through a sign-out and be sent by the next user's session.
     */
    public suspend fun upload(summaryJson: String): CallSummaryUpload
}

/** What became of a summary given to a [CallSummaryUploader]. */
public enum class CallSummaryUpload {
    /** Your backend has it. The SDK forgets it. */
    SENT,
    /** It didn't get through this time, as with no network or a server error. The SDK keeps it and asks again later. */
    TRY_LATER,
    /** Your backend refused it for good, so no later try would work. The SDK forgets it. */
    GIVE_UP,
}

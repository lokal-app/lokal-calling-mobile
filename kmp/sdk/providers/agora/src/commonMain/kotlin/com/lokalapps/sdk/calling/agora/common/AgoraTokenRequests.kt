package com.lokalapps.sdk.calling.agora.common


import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException

/**
 * Asks the host for tokens, and owns the jobs that wait for its answers: one media request for the call
 * being joined, and at most one renewal per scope. Jobs run in the coordinator's [scope]. The coordinator
 * posts each result back to its queue and checks there that the session and call are still current.
 */
internal class AgoraTokenRequests(private val scope: CoroutineScope, private val credentials: CredentialSource) {
    private val renewals = mutableMapOf<AgoraCredentialScope, Job>()
    private var media: Job? = null

    /**
     * Asks the host for [requests] in one request. Returns each usable token by its request; one the answer lacks is
     * reported and left out, and the rest still count. Throws only on timeout.
     */
    suspend fun fetch(c: AgoraConnectionConfig, requests: List<AgoraTokenRequest>): Map<AgoraTokenRequest, String> {
        val data = AgoraPayloadReader.write(AgoraTokenAsk(c.uid.toLong(), requests))
        Log.d { "Asking the host for tokens: $data" }
        val answer = withTimeout(c.options.operationTimeoutMillis) { credentials.request(data) }
        Log.d { "The host answered: $answer" }
        if (answer == null) return emptyMap()
        val scopes = requests.joinToString(",") { it.credentialScope.name.lowercase() }
        val read = try { AgoraPayloadReader.read(AgoraTokenAnswer.serializer(), answer) }
        catch (e: SerializationException) {
            reportUnexpected("unreadable_token_answer", mapOf("scope" to scopes, "request" to data.toString(), "answer" to answer.toString()), e) {
                "The host's answer couldn't be read: ${AgoraPayloadReader.problem(e)}, request=$data, answer=$answer, error=$e"
            }
            return emptyMap()
        }
        val tokens = requests.mapNotNull { request -> read.tokenFor(request)?.let { request to it } }.toMap()
        val missing = requests.filter { it !in tokens }
        if (missing.isNotEmpty()) {
            val names = missing.joinToString(",") { it.credentialScope.name.lowercase() }
            reportUnexpected("token_answer_without_token", mapOf("scope" to names, "request" to data.toString(), "answer" to answer.toString())) {
                "The host's answer has no usable token: missing=$names, request=$data, answer=$answer"
            }
        }
        return tokens
    }

    /** Asks the host for one token. Returns null when it has none; throws only on timeout. */
    suspend fun fetch(c: AgoraConnectionConfig, request: AgoraTokenRequest): String? = fetch(c, listOf(request))[request]

    /** Runs the media-token request for the call being joined. */
    fun startMedia(work: suspend CoroutineScope.() -> Unit) { media = scope.launch(block = work) }

    /** Runs a renewal for [targets], unless one for any of them is still running. */
    fun startRenewal(targets: Set<AgoraCredentialScope>, work: suspend CoroutineScope.() -> Unit) {
        if (targets.any { renewals[it]?.isActive == true }) return
        val job = scope.launch(block = work)
        targets.forEach { renewals[it] = job }
    }

    /** The call finished: its media request is no longer needed. */
    fun cancelMedia() { media?.cancel(); media = null }

    /** The connection closed: stop every request. */
    fun cancelAll() { renewals.values.forEach { it.cancel() }; renewals.clear(); media?.cancel() }
}

/** Which of Agora's credentials [this] token renews. */
internal val AgoraTokenRequest.credentialScope: AgoraCredentialScope get() = when (this) {
    AgoraTokenRequest.Signaling -> AgoraCredentialScope.SIGNALING
    is AgoraTokenRequest.Media -> AgoraCredentialScope.MEDIA
}

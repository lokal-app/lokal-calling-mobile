package com.lokalapps.sdk.calling.agora.signaling

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.core.logging.Log

import com.lokalapps.sdk.calling.*
import android.os.Handler
import android.os.Looper
import io.agora.rtm.*
import java.util.concurrent.Executors
import kotlin.time.TimeSource

/**
 * Shared by every signaling client in the process, so a new one, also one made after shutdown and reuse,
 * waits until the old one is released.
 */
private val releases = EngineRelease(what = "signaling client") { millis, block -> Handler(Looper.getMainLooper()).postDelayed(block, millis) }

/** Logs out and releases old clients off the main thread: both calls are synchronous and took 150–220 ms there. */
private val releaser = Executors.newSingleThreadExecutor { Thread(it, "LokalSignalingRelease").apply { isDaemon = true } }

/** Owns Signaling client lifetime, login, publication and renewal. */
internal class AndroidAgoraSignalingClient {
    private val main = Handler(Looper.getMainLooper())
    private var events: AgoraTransportEvents? = null
    private var rtm: RtmClient? = null
    private var session = 0
    @Volatile private var loggedIn = false
    private var appId = ""
    private fun dispatch(epoch: Int, block: (AgoraTransportEvents) -> Unit) { main.post { if (epoch == session) events?.let(block) } }
    fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
        disconnect(); this.events = events
        appId = config.credentials.appId
        val epoch = session
        // The previous client may still be releasing, this one's or one from before a shutdown.
        releases.whenReleased(this) { if (epoch == session) start(config, events, epoch) }
    }
    private fun start(config: AgoraConnectionConfig, events: AgoraTransportEvents, epoch: Int) {
        try {
            val builder = RtmConfig.Builder(appId, config.userId).useStringUserId(true)
            rtm = RtmClient.create(builder.eventListener(object : RtmEventListener {
                override fun onMessageEvent(event: MessageEvent) {
                    val data = event.message.data
                    val body = when (data) { is String -> data; is ByteArray -> data.toString(Charsets.UTF_8); else -> return }
                    dispatch(epoch) { it.onMessage(event.publisherId, body) }
                }
                override fun onLinkStateEvent(event: LinkStateEvent) {
                    Log.i { "Signaling link: signedIn=$loggedIn, event=$event" }
                    // Checked on the main thread, after the sign-in result posted before it, so an event
                    // right after sign-in isn't lost. Events before sign-in are left to the login result.
                    dispatch(epoch) { events ->
                        if (!loggedIn) return@dispatch
                        // Agora keeps retrying by default (reconnectTimeout 0), so only FAILED or IDLE mean it stopped.
                        when (event.currentState) {
                            RtmConstants.RtmLinkState.CONNECTED -> events.onReady()
                            RtmConstants.RtmLinkState.CONNECTING, RtmConstants.RtmLinkState.DISCONNECTED,
                            RtmConstants.RtmLinkState.SUSPENDED -> events.onSignalingReconnecting()
                            // IDLE: logged out. Only Agora can do that here; our own logout comes after the session changed.
                            RtmConstants.RtmLinkState.FAILED, RtmConstants.RtmLinkState.IDLE ->
                                events.onFailure(AgoraErrors.signalingLinkFailed(RtmConstants.RtmLinkStateChangeReason.getValue(event.reasonCode)))
                        }
                    }
                }
                override fun onTokenPrivilegeWillExpire(channelName: String?) { dispatch(epoch) { it.onCredentialsExpiring(AgoraCredentialScope.SIGNALING) } }
            }).build())
            rtm?.login(config.credentials.rtmToken, object : ResultCallback<Void> {
                override fun onSuccess(responseInfo: Void?) { main.post { if (epoch == session) { loggedIn = true; this@AndroidAgoraSignalingClient.events?.onReady() } } }
                override fun onFailure(errorInfo: ErrorInfo) { dispatch(epoch) { it.onFailure(AgoraErrors.signalingLoginFailed(RtmConstants.RtmErrorCode.getValue(errorInfo.errorCode))) } }
            })
        } catch (e: Exception) {
            reportUnexpected("signaling_start_failed", cause = e) { "Could not start Signaling: $e" }
            // Agora refuses a bad setup, such as a user ID over 64 characters, by throwing with its error code's name.
            val code = (e as? IllegalArgumentException)?.message
                ?.let { name -> runCatching { RtmConstants.RtmErrorCode.getValue(RtmConstants.RtmErrorCode.valueOf(name)) }.getOrNull() }
            events.onFailure(code?.let(AgoraErrors::signalingLoginFailed) ?: AgoraErrors.signalingFailed("Could not start Signaling: ${e.javaClass.simpleName}"))
        }
    }
    fun publish(recipient: String, body: String, messageId: String) {
        val epoch = session
        val client = rtm
        if (client == null || !loggedIn) { events?.onPublished(messageId, CallingError(CallingErrorCode.INVALID_STATE, "Not signed in.")); return }
        val options = PublishOptions().apply { setChannelType(RtmConstants.RtmChannelType.USER); storeInHistory = false }
        client.publish(recipient, body, options, object : ResultCallback<Void> {
            override fun onSuccess(responseInfo: Void?) { dispatch(epoch) { it.onPublished(messageId, null) } }
            override fun onFailure(errorInfo: ErrorInfo) { dispatch(epoch) { it.onPublished(messageId, AgoraErrors.signalingFailed("Signaling publication failed.", RtmConstants.RtmErrorCode.getValue(errorInfo.errorCode).toString())) } }
        })
    }
    suspend fun renew(value: AgoraCredentials): CallingError? = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val client = rtm
        if (client == null || !loggedIn) { continuation.resume(CallingError(CallingErrorCode.INVALID_STATE, "Not signed in.")) { _, _, _ -> }; return@suspendCancellableCoroutine }
        client.renewToken(value.rtmToken, object : ResultCallback<Void> {
            override fun onSuccess(responseInfo: Void?) { continuation.resume(null) { _, _, _ -> } }
            override fun onFailure(errorInfo: ErrorInfo) { continuation.resume(CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Signaling credential renewal failed.", RtmConstants.RtmErrorCode.getValue(errorInfo.errorCode).toString())) { _, _, _ -> } }
        })
    }
    fun disconnect() {
        session++; loggedIn = false
        releases.cancelWaiting(this)
        val client = rtm; rtm = null; events = null; appId = ""
        if (client == null) return
        // Callbacks from it are already ignored: they carry an older session.
        releases.release { done ->
            releaser.execute {
                val started = TimeSource.Monotonic.markNow()
                var loggedOut = started
                try {
                    try { client.logout(null); loggedOut = TimeSource.Monotonic.markNow() } finally { client.release() }
                } catch (e: Exception) {
                    // Still counts as released: there's nothing more to do with it.
                    reportUnexpected("signaling_release_failed", cause = e) { "Could not release the old signaling client" }
                } finally {
                    Log.i { "Signaling released in the background: logout ${(loggedOut - started).inWholeMilliseconds} ms, release ${loggedOut.elapsedNow().inWholeMilliseconds} ms" }
                    main.post(done)
                }
            }
        }
    }
}


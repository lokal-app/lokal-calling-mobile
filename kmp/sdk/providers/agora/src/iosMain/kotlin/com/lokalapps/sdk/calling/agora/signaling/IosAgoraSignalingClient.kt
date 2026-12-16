@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.lokalapps.sdk.calling.agora.signaling

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.nativertm.*
import com.lokalapps.sdk.core.logging.Log
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import platform.Foundation.NSError
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_time

/**
 * Shared by every signaling client in the process, so a new one, also one made after shutdown and reuse,
 * waits until the old one is released.
 */
private val releases = EngineRelease(what = "signaling client") { millis, block ->
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, millis * 1_000_000), dispatch_get_main_queue(), block)
}

/** Logs out and destroys old clients off the main thread: both calls are synchronous and took about 330 ms there. */
private val releaser = dispatch_queue_create("com.lokalapps.sdk.calling.signaling-release", null)

/** Signaling lifecycle is independent of each audio call. */
internal class IosAgoraSignalingClient {
    internal var events: AgoraTransportEvents? = null
    internal var rtm: AgoraRtmClientKit? = null
    internal var generation = 0
    internal var loggedIn = false
    private var delegate: IosAgoraSignalingDelegate? = null
    internal fun dispatch(epoch: Int, block: (AgoraTransportEvents) -> Unit) {
        dispatch_async(dispatch_get_main_queue()) { if (epoch == generation) events?.let(block) }
    }
    fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
        disconnect(); this.events = events
        delegate = IosAgoraSignalingDelegate(this, generation)
        val epoch = generation
        // The previous client may still be releasing, this one's or one from before a shutdown.
        releases.whenReleased(this) { if (epoch == generation) start(config, events, epoch) }
    }
    private fun start(config: AgoraConnectionConfig, events: AgoraTransportEvents, epoch: Int) {
        val native = AgoraRtmClientConfig(config.credentials.appId, config.userId).apply {
            useStringUserId = true
            callbackQueue = dispatch_get_main_queue()
        }
        val (created, error) = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            AgoraRtmClientKit(native, delegate, error.ptr) to error.value
        }
        rtm = created
        val client = rtm
        if (client == null) {
            // Agora refuses a bad setup, such as a user ID over 64 characters, with its error code.
            reportUnexpected("signaling_start_failed", mapOf("error" to error.toString())) { "Could not initialize Signaling: error=$error" }
            val code = (error as? AgoraRtmErrorInfo)?.errorCode?.toInt() ?: error?.code?.toInt()
            events.onFailure(code?.let(AgoraErrors::signalingLoginFailed) ?: AgoraErrors.signalingFailed("Could not initialize Signaling."))
            return
        }
        client.loginByToken(config.credentials.rtmToken) { _, error ->
            dispatch(epoch) {
                if (error != null) it.onFailure(AgoraErrors.signalingLoginFailed(error.errorCode.toInt()))
                else { loggedIn = true; it.onReady() }
            }
        }
    }
    fun publish(recipient: String, body: String, messageId: String) {
        val client = rtm
        if (client == null || !loggedIn) { events?.onPublished(messageId, CallingError(CallingErrorCode.INVALID_STATE, "Not signed in.")); return }
        val epoch = generation
        val options = AgoraRtmPublishOptions().apply { channelType = AgoraRtmChannelTypeUser; storeInHistory = false }
        client.publish(recipient, message = body, option = options) { _, error ->
            dispatch(epoch) { it.onPublished(messageId, error?.let { AgoraErrors.signalingFailed("Signaling publication failed.", it.errorCode.toString()) }) }
        }
    }
    suspend fun renew(value: AgoraCredentials): CallingError? = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val client = rtm
        if (client == null || !loggedIn) { continuation.resume(CallingError(CallingErrorCode.INVALID_STATE, "Not signed in.")) { _, _, _ -> }; return@suspendCancellableCoroutine }
        client.renewToken(value.rtmToken) { _, error -> continuation.resume(error?.let { CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Signaling credential renewal failed.", it.errorCode.toString()) }) { _, _, _ -> } }
    }
    fun disconnect() {
        generation++; loggedIn = false
        releases.cancelWaiting(this)
        val client = rtm; rtm = null
        val listener = delegate; delegate = null
        events = null
        if (client == null) return
        // On the main thread, so no callback from the old client arrives once this returns.
        if (listener != null) client.removeDelegate(listener)
        releases.release { done ->
            dispatch_async(releaser) {
                val started = TimeSource.Monotonic.markNow()
                client.logout(null)
                val loggedOut = TimeSource.Monotonic.markNow()
                client.destroy()
                Log.i { "Signaling released in the background: logout ${(loggedOut - started).inWholeMilliseconds} ms, destroy ${loggedOut.elapsedNow().inWholeMilliseconds} ms" }
                dispatch_async(dispatch_get_main_queue(), done)
            }
        }
    }
}

internal class IosAgoraSignalingDelegate(private val owner: IosAgoraSignalingClient, private val generation: Int) : NSObject(), AgoraRtmClientDelegateProtocol {
    private val rtm get() = owner.rtm
    private val loggedIn get() = owner.loggedIn
    private fun dispatch(epoch: Int, block: (AgoraTransportEvents) -> Unit) = owner.dispatch(epoch, block)
    @ObjCSignatureOverride
    override fun rtmKit(rtmKit: AgoraRtmClientKit, didReceiveMessageEvent: AgoraRtmMessageEvent) {
        if (rtmKit != rtm) return
        val message = didReceiveMessageEvent.message
        // Text or UTF-8 bytes, of any size Agora delivers (it caps messages at 32 KB), as on Android.
        val body = message.stringData ?: message.rawData?.let { data ->
            runCatching { data.bytes?.reinterpret<ByteVar>()?.readBytes(data.length.toInt())?.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        } ?: return
        dispatch(generation) { it.onMessage(didReceiveMessageEvent.publisher, body) }
    }
    @ObjCSignatureOverride
    override fun rtmKit(rtmKit: AgoraRtmClientKit, didReceiveLinkStateEvent: AgoraRtmLinkStateEvent) {
        if (rtmKit != rtm) return
        val event = didReceiveLinkStateEvent
        // Agora's event has no description of its own, so the fields are listed. States and reasons are Agora's numbers.
        Log.i {
            "Signaling link: signedIn=$loggedIn, state=${event.previousState} -> ${event.currentState}, operation=${event.operation}, " +
                "reasonCode=${event.reasonCode}, reason=${event.reason}, resumed=${event.isResumed}"
        }
        val state = event.currentState
        val reason = event.reasonCode.toInt()
        // Checked in the main queue, after the sign-in result queued before it, so an event right after
        // sign-in isn't lost. Events before sign-in are left to the login result.
        dispatch(generation) { events ->
            if (!loggedIn) return@dispatch
            // Agora keeps retrying by default (reconnectTimeout 0), so only FAILED or IDLE mean it stopped.
            when (state) {
                AgoraRtmLinkStateConnected -> events.onReady()
                AgoraRtmLinkStateConnecting, AgoraRtmLinkStateDisconnected,
                AgoraRtmLinkStateSuspended -> events.onSignalingReconnecting()
                // IDLE: logged out. Only Agora can do that here; our own logout comes after the generation changed.
                AgoraRtmLinkStateFailed, AgoraRtmLinkStateIdle -> events.onFailure(AgoraErrors.signalingLinkFailed(reason))
                else -> reportUnexpected("unknown_signaling_state", mapOf("state" to state.toString())) { "Unknown Signaling link state, ignored: $state" }
            }
        }
    }
    @ObjCSignatureOverride
    override fun rtmKit(rtmKit: AgoraRtmClientKit, tokenPrivilegeWillExpire: String?) {
        if (rtmKit == rtm) dispatch(generation) { it.onCredentialsExpiring(AgoraCredentialScope.SIGNALING) }
    }
}

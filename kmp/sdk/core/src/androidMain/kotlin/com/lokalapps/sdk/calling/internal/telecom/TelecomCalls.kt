package com.lokalapps.sdk.calling.internal.telecom

import android.app.Application
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.telecom.DisconnectCause
import androidx.annotation.RequiresApi
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallsManager
import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.internal.runtime.RuntimeCall
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Registers each call with Android's Telecom, on Android 8 and newer, so the phone knows of it: a headset, a watch
 * or a car can answer and end it, and Android holds it for a mobile call. Telecom then owns the call's audio route.
 * The rest of the call is unchanged: its notification, ringtone and service stay as they are. A call Telecom doesn't take goes on without it. Main thread only.
 */
internal class TelecomCalls(private val app: Application, private val scope: CoroutineScope) {
    private var registered = false
    private val tracked = mutableSetOf<String>()

    /** [call] rings here, or was just placed. Telecom has it until it ends. */
    fun track(call: CallHandle) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return Log.d { "Telecom skipped: Android ${Build.VERSION.SDK_INT} is older than 8, callId=${call.callId}" }
        if ((call as? RuntimeCall)?.androidTelecom?.invoke() == false) return Log.i { "Telecom skipped: the backend turned it off, callId=${call.callId}" }
        if (!tracked.add(call.callId)) return
        scope.launch {
            try {
                add(call)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val keys = mapOf("call_id" to call.callId, "provider" to call.context.call.provider.code, "android_version" to "${Build.VERSION.SDK_INT}")
                Log.unexpected("telecom_add_failed", keys, e) { "Telecom didn't take the call; it goes on without Telecom: callId=${call.callId}" }
            } finally {
                tracked -= call.callId
                // After a refusal in the middle of a call, the provider's routes show again.
                (call as? RuntimeCall)?.systemAudioGone()
            }
        }
    }

    /** Returns once the call has ended. */
    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun add(call: CallHandle) {
        val id = call.callId
        val incoming = call.context.direction == CallDirection.INCOMING
        val manager = CallsManager(app)
        if (!registered) {
            manager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
            registered = true
            Log.i { "Registered with Telecom" }
        }
        val attributes = CallAttributesCompat(
            // The call data doesn't name the other person of an outgoing call.
            displayName = call.caller.value.name?.takeIf { incoming } ?: app.applicationInfo.loadLabel(app.packageManager),
            address = Uri.fromParts("lokal", id, null),
            direction = if (incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
            callType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
            // Without it, Android ends the call when a mobile call is answered.
            callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE,
        )
        var follower: TelecomFollower? = null
        Log.i { "Adding the call to Telecom: callId=$id, incoming=$incoming" }
        manager.addCall(
            attributes,
            onAnswer = {
                val result = call.accept()
                Log.i { "Telecom answered the call: callId=$id, result=$result" }
                done("answer", call, result) { !ringing(call) }
            },
            onDisconnect = { cause ->
                val ringing = ringing(call)
                val result = if (ringing) call.reject() else call.hangup()
                Log.i { "Telecom ended the call: callId=$id, cause=$cause, ringing=$ringing, result=$result" }
                done("end", call, result) { false }
            },
            onSetActive = { hold(call, follower, onHold = false) },
            onSetInactive = { hold(call, follower, onHold = true) },
        ) {
            Log.i { "Telecom has the call: callId=$id" }
            val control = this
            val following = TelecomFollower(call, Control(control)).also { follower = it }
            // Telecom gives each value to one collector.
            launch { routes(call, control) }
            launch { mute(call, control) }
            launch {
                following.run()
                // The collectors above never end by themselves, and addCall waits for them.
                control.coroutineContext[Job]?.cancelChildren()
            }
        }
        Log.i { "Telecom let the call go: callId=$id" }
    }

    /**
     * Telecom owns the audio route of a call it has: a route the provider sets doesn't last. So the call shows
     * Telecom's route and devices, and a route the app picks is asked of Telecom.
     */
    private suspend fun routes(call: CallHandle, control: CallControlScope) {
        val runtime = call as? RuntimeCall ?: return
        var first = true
        combine(control.currentCallEndpoint, control.availableEndpoints) { current, all -> current to all }.collect { (current, all) ->
            val now = TelecomEndpoint(current.type, current.name.toString())
            val select: suspend (AudioRoute) -> Boolean = { route ->
                val endpoint = all.firstOrNull { TelecomEndpoint(it.type, it.name.toString()).route == route }
                val result = endpoint?.let { control.requestEndpointChange(it) }
                Log.i { "Asked Telecom for the route: callId=${call.callId}, route=$route, endpoint=${endpoint?.name}, result=$result" }
                result is CallControlResult.Success
            }
            if (first) {
                first = false
                // Telecom's own report follows once it agrees.
                val wanted = routeToAskAtStart(call.state.value.audioRoute, now.route)
                if (wanted != null && select(wanted)) return@collect
            }
            withContext(Dispatchers.Main.immediate) {
                runtime.systemAudioChanged(now.route, telecomDevices(all.map { TelecomEndpoint(it.type, it.name.toString()) }), select)
            }
        }
    }

    /**
     * A mute from a headset, a watch or a car comes through Telecom, which silences the phone's microphone. The call
     * is muted with it, so the app shows it. Telecom can't be told of a mute made in the app. But when the app
     * unmutes a call Telecom muted, the phone's microphone is opened again, or the call would stay silent.
     */
    private suspend fun mute(call: CallHandle, control: CallControlScope) = coroutineScope {
        val mute = TelecomMute()
        launch {
            control.isMuted.collect { muted ->
                if (!mute.system(muted)) return@collect
                val result = call.microphone.setMuted(muted)
                Log.i { "Telecom ${if (muted) "muted" else "unmuted"} the call: callId=${call.callId}, result=$result" }
            }
        }
        launch {
            call.state.map { it.microphoneMuted }.distinctUntilChanged().collect { muted ->
                if (!mute.app(muted)) return@collect
                try {
                    app.getSystemService(AudioManager::class.java)?.isMicrophoneMute = false
                    mute.opened()
                    Log.i { "The app unmuted a call Telecom muted; the phone's microphone is open again: callId=${call.callId}" }
                } catch (e: Exception) {
                    Log.unexpected("telecom_unmute_failed", mapOf("call_id" to call.callId), e) { "Could not open the phone's microphone after Telecom's mute: callId=${call.callId}" }
                }
            }
        }
    }

    /** Telecom holds or resumes the call, for another call it knows of. */
    private suspend fun hold(call: CallHandle, follower: TelecomFollower?, onHold: Boolean) {
        // Set first, so the follower doesn't tell Telecom of its own change.
        follower?.heldBySystem(onHold)
        val result = (call as? RuntimeCall)?.hold(onHold)
        Log.i { "Telecom ${if (onHold) "held" else "resumed"} the call: callId=${call.callId}, result=$result" }
        if (result !is CommandResult.Accepted) follower?.heldBySystem(call.state.value.onHold)
        done(if (onHold) "hold" else "resume", call, result) { call.state.value.onHold == onHold }
    }

    private fun ringing(call: CallHandle) = (call.state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING

    /**
     * Ends one of Telecom's commands. Telecom takes a normal return as done, so a command the call refused throws:
     * Telecom then lets the call go, and it goes on without Telecom. A refusal doesn't count when the call has ended
     * or is already as Telecom asked ([reached]).
     */
    private fun done(command: String, call: CallHandle, result: CommandResult?, reached: () -> Boolean) {
        if (result is CommandResult.Accepted || call.state.value.status !is CallStatus.Ongoing || reached()) return
        throw IllegalStateException("The call refused Telecom's $command: callId=${call.callId}, result=$result")
    }

    private class Control(private val scope: CallControlScope) : TelecomControl {
        override suspend fun answer() = scope.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL).error()
        override suspend fun setActive() = scope.setActive().error()
        override suspend fun setInactive() = scope.setInactive().error()
        override suspend fun disconnect(cause: Int) = scope.disconnect(DisconnectCause(cause)).error()

        private fun CallControlResult.error(): String? = (this as? CallControlResult.Error)?.let { "error ${it.errorCode}" }
    }
}

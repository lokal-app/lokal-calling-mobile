package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.media.*
import com.lokalapps.sdk.core.logging.Log

/**
 * Where the current call's sound plays: the user's choice, and the moves that follow headsets as they come and go.
 * It keeps no call state. The coordinator owns that, and says whether this phone has joined the call's audio.
 */
internal class AudioRouting(private val transport: AgoraTransport) {
    /**
     * A headset left during the call. Agora may then move the sound by itself, ignoring the speaker setting, so
     * its next route is checked against that setting once.
     */
    private var headsetLeft = false
    /** The route the user picked before this call's audio joined, applied on joining. Null: none, or its device left. */
    private var chosenBeforeJoin: AudioRoute? = null
    /** The route the current engine started on. */
    var joinedOnSpeaker = true
        private set

    /** The engine is about to join the call's audio, on the speaker or not. */
    fun joiningOn(speaker: Boolean) { joinedOnSpeaker = speaker }

    /**
     * Plays the sound on [route], the user's choice. Before audio is joined only the choice is kept
     * ([chosenBeforeJoin]); it's applied on joining.
     */
    fun choose(route: AudioRoute, audioJoined: Boolean): CommandResult {
        headsetLeft = false
        if (audioJoined) {
            val result = transport.setAudioRoute(route)
            if (result is CommandResult.Rejected) return result
        } else {
            chosenBeforeJoin = route
        }
        return CommandResult.Accepted
    }

    /**
     * The devices changed before the audio joined. True when the route the user picked is no longer among
     * [selectable]: the choice is dropped, and the call goes back to where it would start.
     */
    fun chosenLeft(selectable: List<AudioRoute>, callId: String): Boolean {
        val chosen = chosenBeforeJoin
        if (chosen == null || chosen in selectable) return false
        Log.i { "The route chosen before the audio joined is gone: $chosen, callId=$callId" }
        chosenBeforeJoin = null
        return true
    }

    /**
     * The audio joined. Moves the sound to the user's choice when the engine didn't start there. False when the
     * engine refused, so the call stays where the engine started.
     */
    fun applyChoice(call: AgoraActiveCall): Boolean {
        // Where the engine starts by itself: the speaker if it joined on it, else a connected headset or the earpiece.
        val joinedOn = if (joinedOnSpeaker) AudioRoute.SPEAKER else call.headsetOrEarpiece
        val chosen = chosenBeforeJoin?.takeIf { it in call.selectable } ?: if (call.speakerphoneEnabled) AudioRoute.SPEAKER else call.headsetOrEarpiece
        chosenBeforeJoin = null
        return chosen == joinedOn || transport.setAudioRoute(chosen) !is CommandResult.Rejected
    }

    /**
     * Moves the sound when headsets come and go, like a phone call does. A headset that connects takes the sound.
     * When the one playing leaves, the sound goes back to the speaker setting: the speaker, or else another headset
     * or the earpiece. The speaker setting itself stays, so it's there to go back to.
     */
    fun followDevices(before: AgoraActiveCall, after: AgoraActiveCall) {
        val playing = after.audioRoute
        if ((before.headsets - after.headsets.toSet()).isNotEmpty()) headsetLeft = true
        val target = when {
            // The first list only says what was already there.
            before.audioDevices.isNotEmpty() && (after.headsets - before.headsets.toSet()).isNotEmpty() ->
                (after.headsets - before.headsets.toSet()).first()
            playing != null && playing !in BUILT_IN_ROUTES && playing !in after.headsets ->
                if (after.speakerphoneEnabled) AudioRoute.SPEAKER else after.headsetOrEarpiece
            else -> return
        }
        if (target !in BUILT_IN_ROUTES) headsetLeft = false
        move(after, target)
    }

    /**
     * After a headset left, Agora picks a route by itself: on Android, the earpiece even when the speaker was on.
     * With no headset left, the first route that disagrees with the speaker setting is put back.
     */
    fun keepSpeakerSetting(call: AgoraActiveCall, route: AudioRoute) {
        if (!headsetLeft || call.headsets.isNotEmpty() || route !in BUILT_IN_ROUTES) return
        val wanted = if (call.speakerphoneEnabled) AudioRoute.SPEAKER else AudioRoute.EARPIECE
        if (route == wanted) return
        headsetLeft = false
        Log.i { "Agora moved the sound to $route after a headset left; back to the speaker setting" }
        move(call, wanted)
    }

    /** The call is over. The route the engine started on stays until the next join sets it. */
    fun reset() { headsetLeft = false; chosenBeforeJoin = null }

    private fun move(call: AgoraActiveCall, target: AudioRoute) {
        Log.i { "Moving the sound to $target: callId=${call.callId}" }
        val result = transport.setAudioRoute(target)
        if (result is CommandResult.Rejected) reportUnexpected("audio_route_refused", mapOf("call_id" to call.callId, "route" to target.name,
            "error_code" to result.error.code.name, "provider_code" to result.error.providerCode.orEmpty())) { "Could not move the sound to $target: ${result.error}" }
    }
}

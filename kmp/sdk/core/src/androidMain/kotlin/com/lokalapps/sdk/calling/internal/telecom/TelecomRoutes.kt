package com.lokalapps.sdk.calling.internal.telecom

import androidx.core.telecom.CallEndpointCompat
import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.AudioRoute

/** One of Telecom's audio routes for a call: its type, one of `CallEndpointCompat`'s, and its name. */
internal data class TelecomEndpoint(val type: Int, val name: String)

internal val TelecomEndpoint.route: AudioRoute
    get() = when (type) {
        CallEndpointCompat.TYPE_EARPIECE -> AudioRoute.EARPIECE
        CallEndpointCompat.TYPE_SPEAKER -> AudioRoute.SPEAKER
        CallEndpointCompat.TYPE_BLUETOOTH -> AudioRoute.BLUETOOTH
        CallEndpointCompat.TYPE_WIRED_HEADSET -> AudioRoute.WIRED_HEADSET
        else -> AudioRoute.OTHER
    }

/** The devices the app lists, one per route, in Telecom's order. The earpiece and the speaker carry no name. */
internal fun telecomDevices(endpoints: List<TelecomEndpoint>): List<AudioDevice> = endpoints
    .map { endpoint ->
        val builtIn = endpoint.route == AudioRoute.EARPIECE || endpoint.route == AudioRoute.SPEAKER
        AudioDevice(endpoint.route, endpoint.name.takeIf { !builtIn && it.isNotBlank() })
    }
    .distinctBy { it.route }

/**
 * The route to ask of Telecom when it takes a call, or null to keep its own. Telecom starts a call on the earpiece,
 * or on a headset that is connected. The speaker is asked for when the call was to start on it, or the user picked
 * it while the call rang, and no headset has the sound.
 */
internal fun routeToAskAtStart(chosen: AudioRoute, telecom: AudioRoute): AudioRoute? =
    AudioRoute.SPEAKER.takeIf { chosen == AudioRoute.SPEAKER && telecom == AudioRoute.EARPIECE }

/** Keeps a call's mute and Telecom's in step. Telecom's mute silences the phone's microphone itself. */
internal class TelecomMute {
    private var systemMuted: Boolean? = null

    /** Telecom reports its mute. Returns whether the call takes it: each change, and a first report that is muted. */
    fun system(muted: Boolean): Boolean {
        val before = systemMuted
        systemMuted = muted
        return if (before == null) muted else before != muted
    }

    /**
     * The call's own mute is [muted]. Returns whether the phone's microphone must be opened: the call is unmuted
     * while Telecom's mute is on. It stays so until [opened], so a failed try is made again at the next unmute.
     */
    fun app(muted: Boolean): Boolean = !muted && systemMuted == true

    /** The phone's microphone was opened. */
    fun opened() { systemMuted = false }
}

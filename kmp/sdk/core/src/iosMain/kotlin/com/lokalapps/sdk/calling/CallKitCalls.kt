@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.IosIncomingCallAlerts
import com.lokalapps.sdk.core.logging.Log
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetoothA2DP
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortOverrideNone
import platform.AVFAudio.AVAudioSessionPortOverrideSpeaker

/**
 * Whether CallKit shows the call with [callId] now. CallKit then owns the audio session, and the provider leaves
 * the session to it. A mobile call, or another app's call, doesn't count. Call it on the main thread.
 */
@CallingProviderApi
public fun callKitShowsCall(callId: String): Boolean = IosIncomingCallAlerts.shows(callId)

/**
 * The audio session of a call CallKit shows, for a provider whose engine is kept from the session meanwhile. A
 * provider whose library manages the session itself, as Stream's does, doesn't use it. Call it on the main thread.
 */
@CallingProviderApi
public object CallKitAudioSession {
    /**
     * Sets the session up for a voice call: play and record, voice chat, both kinds of Bluetooth. CallKit switches
     * it on. With one kind of Bluetooth, CallKit's Speaker button was a tap behind the sound.
     */
    public fun prepare(): Boolean = AVAudioSession.sharedInstance().setCategory(
        AVAudioSessionCategoryPlayAndRecord, mode = AVAudioSessionModeVoiceChat,
        options = AVAudioSessionCategoryOptionAllowBluetooth or AVAudioSessionCategoryOptionAllowBluetoothA2DP, error = null,
    )

    /** Sends the sound to the speaker, or back to where iOS plays it: a connected headset, else the earpiece. */
    public fun setSpeaker(on: Boolean): Boolean {
        val set = AVAudioSession.sharedInstance().overrideOutputAudioPort(
            if (on) AVAudioSessionPortOverrideSpeaker else AVAudioSessionPortOverrideNone, error = null,
        )
        Log.d { "Speaker set on the audio session: on=$on, set=$set" }
        return set
    }
}

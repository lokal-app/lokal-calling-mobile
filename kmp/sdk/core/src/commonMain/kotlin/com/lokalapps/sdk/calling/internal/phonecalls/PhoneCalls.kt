package com.lokalapps.sdk.calling.internal.phonecalls

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** Whether the phone is busy with a call outside this SDK: a phone call, or another app's. Tests replace it with a fake. */
internal fun interface PhoneCalls {
    /**
     * True while a call outside this SDK is ringing or in progress. Asked only when the SDK has no call. Never asks
     * for a permission. [ownAudioEnding] says the SDK's own call just ended: its audio may still be recording for a
     * moment, so a recording doesn't count then.
     */
    fun active(ownAudioEnding: Boolean): Boolean

    /**
     * Whether the user is on a call outside this SDK that was answered; ringing doesn't count. Emits now, then on
     * each change, while collected, during the SDK's call. Puts the SDK's call on hold. [held] says whether the
     * SDK's call is held for it with its microphone off. It stays false for a provider that records while held.
     */
    fun answered(held: StateFlow<Boolean>): Flow<Boolean> = flowOf(false)
}

/**
 * Android: a mobile call, read from the audio mode, or another app's call, read from the microphone. iOS: any call
 * the system knows about, from CallKit.
 */
internal expect val platformPhoneCalls: PhoneCalls

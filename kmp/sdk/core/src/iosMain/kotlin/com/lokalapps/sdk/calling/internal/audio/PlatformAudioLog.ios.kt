package com.lokalapps.sdk.calling.internal.audio

import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.awaitCancellation
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionReasonKey
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionSilenceSecondaryAudioHintNotification
import platform.AVFAudio.AVAudioSessionSilenceSecondaryAudioHintTypeKey
import platform.AVFAudio.currentRoute
import platform.AVFAudio.otherAudioPlaying
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue

internal actual val platformAudioLog: AudioLog get() = IosAudioLog

/**
 * Logs the app's audio session, which the app's own sound (such as a game's) shares with the call: its category,
 * mode and options at the start and with each route change (a category change is one), its interruptions, whether
 * another app's audio plays, and a reset of the phone's audio services.
 */
private object IosAudioLog : AudioLog {
    override suspend fun follow(callId: String) {
        val session = AVAudioSession.sharedInstance()
        val center = NSNotificationCenter.defaultCenter
        // From any sender: an app has one audio session.
        fun observe(name: String?, describe: (NSNotification) -> String) =
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { note ->
                if (note != null) Log.i { "Audio ${describe(note)}: ${state(session)}, callId=$callId" }
            }
        Log.i { "Audio at the call's start: ${state(session)}, callId=$callId" }
        val observers = listOf(
            observe(AVAudioSessionInterruptionNotification) { note ->
                val began = note.number(AVAudioSessionInterruptionTypeKey) == 1uL
                if (began) "interrupted (reason ${note.number(AVAudioSessionInterruptionReasonKey) ?: "none"})"
                else "interruption ended (should resume: ${note.number(AVAudioSessionInterruptionOptionKey) == 1uL})"
            },
            observe(AVAudioSessionRouteChangeNotification) { note -> "route changed (${routeReason(note.number(AVAudioSessionRouteChangeReasonKey))})" },
            observe(AVAudioSessionSilenceSecondaryAudioHintNotification) { note ->
                if (note.number(AVAudioSessionSilenceSecondaryAudioHintTypeKey) == 1uL) "of another app began" else "of another app ended"
            },
            observe(AVAudioSessionMediaServicesWereResetNotification) { "services were reset" },
        )
        try {
            awaitCancellation()
        } finally {
            observers.forEach(center::removeObserver)
        }
    }

    private fun state(session: AVAudioSession): String {
        fun ports(ports: List<*>?) = ports.orEmpty().filterIsInstance<AVAudioSessionPortDescription>().joinToString { it.portType.toString() }
        return "category=${session.category}, mode=${session.mode}, options=${session.categoryOptions}, " +
            "otherAudioPlaying=${session.otherAudioPlaying}, inputs=[${ports(session.currentRoute.inputs)}], outputs=[${ports(session.currentRoute.outputs)}]"
    }

    private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedLongValue

    private fun routeReason(reason: ULong?) = when (reason) {
        1uL -> "new device"
        2uL -> "device gone"
        3uL -> "category change"
        4uL -> "override"
        6uL -> "wake from sleep"
        7uL -> "no route for the category"
        8uL -> "configuration change"
        else -> "reason ${reason ?: "none"}"
    }
}

package com.lokalapps.sdk.calling

/**
 * The app's own choices for calls, app-wide. Read them from [LokalCallingSdk.options] and change them with
 * [LokalCallingSdk.configure]. The SDK saves them, so a call that wakes a closed app uses them too. The values here
 * are the defaults, in effect until the app changes them. A snapshot: it doesn't change.
 */
public data class CallingOptions(
    /**
     * Whether calls start on the speaker. False: calls start on the earpiece, like a phone call. A change applies to
     * calls that start after it. The user can still switch during a call with [CallHandle.audio].
     */
    val startOnSpeaker: Boolean = false,
    /**
     * Whether incoming calls ring while the app is in front. True by default. A change applies to subsequent incoming
     * calls. Background ringing is unchanged. iOS uses CallKit, including its system incoming-call UI. Required
     * VoIP-push reports still go to CallKit.
     */
    val foregroundRingingEnabled: Boolean = true,
    /**
     * The sound a ringing call plays. Null, the default, is the phone's own ringtone; blank counts as null. Set it when
     * the user picks one, for example in your settings screen.
     *
     * Android: a sound URI, such as one from the system's ringtone picker (`RingtoneManager.ACTION_RINGTONE_PICKER`) or
     * your app's own file (`android.resource://<package>/raw/ring`). The SDK plays it, looping, with vibration, and
     * follows the phone's ring mode: vibration only in vibrate mode, nothing when silent or in Do Not Disturb. If it
     * can't play, the call rings with the phone's ringtone, and the SDK reports a non-fatal (`ringtone_failed`). If the
     * phone's ringtone can't play either, it rings with Android's fallback ring or a stock ringtone.
     * iOS: the name of a sound file in your app's bundle, such as `ring.caf` (`.caf`, `.aiff` or `.wav`, under 30 s).
     * CallKit plays it and follows the phone's silent switch and Focus. A name that isn't in the bundle rings with the
     * phone's ringtone, with a non-fatal (`ringtone_failed`); a file CallKit can't play gets CallKit's default sound.
     * So an app on both platforms sets a different value on each.
     */
    val ringtone: String? = null,
    /**
     * Whether closing the app ends the call the user placed or answered. False by default.
     *
     * Android: removing the app from Recents leaves the call's foreground service running, so the call goes on and
     * reopening the app shows it. When this is on, the SDK hangs up instead, and the other phone sees a hang-up.
     * iOS: swiping the app away ends it, and its call with it. When this is on, the SDK first starts a hang-up, so the
     * other phone may hear at once instead of noticing the lost connection.
     *
     * A force stop runs no code, on either platform: the other phone notices the lost connection and ends the call.
     */
    val endCallWhenAppClosed: Boolean = false,
    /**
     * Android: whether the call in progress notification has a Hang up button. True by default: Android's call style,
     * with the caller, the time since the call connected, and Hang up. False: a plain notification with the caller and
     * the time, and no buttons; tapping it still opens the call. Applies from the next call. iOS: no effect, as
     * CallKit's own screen always lets the user hang up.
     */
    val showHangUpInNotification: Boolean = true,
    /**
     * iOS: the name of an image in your app's bundle or asset catalog that CallKit's call screen shows, as the button
     * that opens your app. A template: CallKit draws its shape, so use a single-color icon on a transparent
     * background, 40 by 40 points. Null, the default: CallKit shows no icon. A name that isn't in the bundle is
     * reported (`callkit_icon_failed`) and shows none. Applies from the next call. Android: no effect.
     */
    val callKitIconName: String? = null,
    /**
     * iOS: whether calls appear in the Phone app's Recents. False by default. Tapping one there opens your app with a
     * start-call user activity, which the SDK doesn't handle: handle it yourself, for example by calling back.
     * Applies from the next call. Android: no effect.
     */
    val showCallsInRecents: Boolean = false,
)

/**
 * The options [LokalCallingSdk.configure] gives the app to change, starting from the current ones: what the app
 * doesn't set keeps its value. See [CallingOptions] for each.
 */
public class CallingOptionsBuilder internal constructor(current: CallingOptions) {
    public var startOnSpeaker: Boolean = current.startOnSpeaker
    public var foregroundRingingEnabled: Boolean = current.foregroundRingingEnabled
    /** Null is the phone's own ringtone; blank counts as null. */
    public var ringtone: String? = current.ringtone
    public var endCallWhenAppClosed: Boolean = current.endCallWhenAppClosed
    public var showHangUpInNotification: Boolean = current.showHangUpInNotification
    /** Null shows no icon; blank counts as null. */
    public var callKitIconName: String? = current.callKitIconName
    public var showCallsInRecents: Boolean = current.showCallsInRecents

    internal fun build() = CallingOptions(
        startOnSpeaker, foregroundRingingEnabled, ringtone?.trim()?.takeIf { it.isNotEmpty() }, endCallWhenAppClosed,
        showHangUpInNotification, callKitIconName?.trim()?.takeIf { it.isNotEmpty() }, showCallsInRecents,
    )
}

package com.lokalapps.sdk.calling.internal.ringing

/** Where a sound a ring tries comes from. A ring tries the app's, then the phone's, then the phone's stock sounds. */
internal enum class RingSoundKind { APP, PHONE, FALLBACK }

/** What a ring does when one of its sounds can't play. */
internal enum class AfterSoundFailure {
    /** The app's own ringtone is broken: report it, then try the next sound. */
    REPORT_AND_TRY_NEXT,

    /** Try the next sound, with a warning in the log. */
    TRY_NEXT,

    /** The phone's ringtone is None: vibration only, as the phone's own calls ring. Not a failure. */
    SILENT_BY_CHOICE,

    /** No sound could play: vibration only, reported. */
    REPORT_VIBRATION_ONLY,
}

/**
 * What to do after a sound of [kind] fails. [phoneRingtoneIsNone]: the user set the phone's ringtone to None.
 * [appChoseRingtone]: the app set its own ringtone, which then wins over the phone's None.
 */
internal fun afterSoundFailure(kind: RingSoundKind, phoneRingtoneIsNone: Boolean, appChoseRingtone: Boolean, moreLeft: Boolean): AfterSoundFailure = when {
    kind == RingSoundKind.PHONE && phoneRingtoneIsNone && !appChoseRingtone -> AfterSoundFailure.SILENT_BY_CHOICE
    !moreLeft -> AfterSoundFailure.REPORT_VIBRATION_ONLY
    kind == RingSoundKind.APP -> AfterSoundFailure.REPORT_AND_TRY_NEXT
    else -> AfterSoundFailure.TRY_NEXT
}

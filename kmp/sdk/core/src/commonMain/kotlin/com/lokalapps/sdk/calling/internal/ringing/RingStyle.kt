package com.lokalapps.sdk.calling.internal.ringing

/** The phone's ring mode, as its volume settings say. */
internal enum class RingerMode { NORMAL, VIBRATE, SILENT }

/** What a ringing call plays. */
internal enum class RingStyle(val text: String) {
    SOUND_AND_VIBRATION("with sound and vibration"),
    VIBRATION("with vibration only"),
    SILENT("silently"),
}

/** Follows the phone, as its own calls do: the ring mode, and silence while Do Not Disturb is on. */
internal fun ringStyle(ringer: RingerMode, doNotDisturb: Boolean): RingStyle = when {
    doNotDisturb -> RingStyle.SILENT
    ringer == RingerMode.NORMAL -> RingStyle.SOUND_AND_VIBRATION
    ringer == RingerMode.VIBRATE -> RingStyle.VIBRATION
    else -> RingStyle.SILENT
}

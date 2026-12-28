package com.lokalapps.sdk.calling.agora.media

/** Agora's numbers for the kinds of mobile network. */
internal const val AGORA_2G = 3
internal const val AGORA_3G = 4
internal const val AGORA_4G = 5
internal const val AGORA_5G = 6

/**
 * Agora's number for the mobile network that iOS names [radio], or null when the name is unknown. Agora's own
 * reading on iOS calls a 5G network 3G, so there the phone's answer replaces it.
 */
internal fun cellularKind(radio: String?): Int? = when (radio?.removePrefix("CTRadioAccessTechnology")) {
    "NR", "NRNSA" -> AGORA_5G
    "LTE" -> AGORA_4G
    "WCDMA", "HSDPA", "HSUPA", "CDMAEVDORev0", "CDMAEVDORevA", "CDMAEVDORevB", "eHRPD" -> AGORA_3G
    "GPRS", "Edge", "CDMA1x" -> AGORA_2G
    else -> null
}

/** [agora]'s reading, with the phone's own [radio] in its place when Agora says mobile and the phone's name is known. */
internal fun networkKind(agora: Int, radio: () -> String?): Int =
    if (agora in AGORA_2G..AGORA_5G) cellularKind(radio()) ?: agora else agora

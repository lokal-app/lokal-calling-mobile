package com.lokalapps.sdk.calling.internal.summaries

// A stored call is two files that share a base name, "<savedAt>-<callKey>": the summary (".json") and its header (".head").

internal const val SUMMARY_SUFFIX = ".json"
internal const val HEADER_SUFFIX = ".head"

private const val MAX_KEY_LENGTH = 64
private const val MAX_NAME_LENGTH = 100
private const val HASH_PREFIX = "h-"

/** A stored file's name, taken apart. */
internal class SummaryFileName(val base: String, val savedAt: Long, val callKey: String, val isHeader: Boolean)

/** The base name of the call with [callKey] saved at [savedAt], in epoch milliseconds. */
internal fun summaryBaseName(savedAt: Long, callKey: String) = "$savedAt-$callKey"

/**
 * The part of a file name that stands for [callId]: the ID itself when it is safe in a file name, else a hash of it.
 * Call IDs come from a backend and aren't checked, so one may hold a slash or be long. An ID that looks like a hash is
 * hashed too, so it can't share a key with another ID.
 */
internal fun callKey(callId: String): String =
    if (callId.length in 1..MAX_KEY_LENGTH && callId.all(::isNameChar) && !callId.startsWith(HASH_PREFIX)) callId else HASH_PREFIX + fnv1a64Hex(callId)

/** Whether [name] is one a file may have: 1 to 100 letters, digits, dots, underscores and hyphens. */
internal fun isSafeFileName(name: String) = name.length in 1..MAX_NAME_LENGTH && name.all(::isNameChar)

/** Takes [name] apart at its first hyphen, or null when it isn't the name of a summary or a header. */
internal fun parseSummaryFileName(name: String): SummaryFileName? {
    if (!isSafeFileName(name)) return null
    val isHeader = name.endsWith(HEADER_SUFFIX)
    if (!isHeader && !name.endsWith(SUMMARY_SUFFIX)) return null
    val base = name.dropLast(SUMMARY_SUFFIX.length)
    val dash = base.indexOf('-')
    if (dash <= 0 || dash == base.lastIndex) return null
    val digits = base.substring(0, dash)
    if (!digits.all { it in '0'..'9' }) return null
    val savedAt = digits.toLongOrNull() ?: return null
    return SummaryFileName(base, savedAt, base.substring(dash + 1), isHeader)
}

private fun isNameChar(char: Char) = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '.' || char == '_' || char == '-'

/** The FNV-1a 64-bit hash of [text]'s UTF-8 bytes, as 16 hex digits. */
private fun fnv1a64Hex(text: String): String {
    var hash = 0xcbf29ce484222325uL
    for (byte in text.encodeToByteArray()) {
        hash = hash xor (byte.toULong() and 0xffuL)
        hash *= 0x100000001b3uL
    }
    return hash.toString(16).padStart(16, '0')
}

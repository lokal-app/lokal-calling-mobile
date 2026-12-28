package com.lokalapps.sdk.calling.demo.presentation

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * One line of the summary's "From the SDK" card. A group opens on a tap to show the lines under it. [path] names
 * the line among all of them, for remembering which groups are open.
 */
internal data class TreeLine(
    val path: String, val depth: Int, val key: String, val value: String? = null,
    val group: Boolean = false, val open: Boolean = false,
    /** What a group holds, in a few words: "15 fields", "8 events · 2 unusual". */
    val hint: String? = null,
    val tone: ValueTone = ValueTone.PLAIN,
    /** The value is null: nothing was measured, or there is none. */
    val absent: Boolean = false,
    /** A line that only closes a JSON group, or says how many lines were left out. It can't be tapped. */
    val plain: Boolean = false,
    /** A group that is a list, which the JSON view opens with a square bracket. */
    val array: Boolean = false,
)

/** The fields shown first in the Fields view. The rest wait behind one "more fields" line. */
private val firstFields = listOf("call_id", "provider", "direction", "duration_seconds", "time_to_connect_millis", "reconnect_count", "error")
private val unusualTypes = setOf("HIGH_LOSS", "HIGH_DELAY", "POOR_NETWORK", "NO_AUDIO_ARRIVING", "SLOW_CONNECT")
private const val MORE = "more"
/** A long call has hundreds of samples. The card shows the first of them, and Copy gives all. */
private const val MAX_CHILDREN = 60
internal val openAtFirst = setOf("quality")

/**
 * The summary, as `CallSummary.toJson()` wrote it, in lines for the card. [fields] is the Fields view: the Kotlin
 * names, the main fields first, a measure on one line and a null in words. Otherwise it is the JSON view: the
 * keys and values as an app would send them. [open] holds the paths of the open groups.
 */
internal fun summaryLines(json: JsonObject, fields: Boolean, open: Set<String>): List<TreeLine> {
    val lines = mutableListOf<TreeLine>()
    fun name(key: String, path: String) = when {
        !fields -> "\"$key\""
        // The provider owns its keys, so they stay as they are.
        path.startsWith("provider_stats/") || key.startsWith("[") -> key
        else -> key.camel()
    }
    fun add(key: String, element: JsonElement, path: String, depth: Int) {
        val shown = name(key, path)
        val tone = tone(path, element)
        when {
            element is JsonNull -> lines += TreeLine(path, depth, shown, if (fields) absentText(path) else "null", absent = true)
            element is JsonPrimitive -> lines += TreeLine(path, depth, shown, if (fields) element.short() else element.toString(), tone = tone)
            fields && element is JsonObject && element.isMeasure() -> lines += TreeLine(path, depth, shown, element.measureText(), tone = tone)
            else -> {
                val children: List<Pair<String, JsonElement>> = when (element) {
                    is JsonObject -> element.entries.map { it.key to it.value }
                    is JsonArray -> element.mapIndexed { index, child -> "[$index]" to child }
                    else -> emptyList()
                }
                val isOpen = path in open
                lines += TreeLine(path, depth, shown, group = true, open = isOpen, hint = hint(path, element), tone = tone, array = element is JsonArray,
                    value = if (fields || isOpen) null else if (element is JsonArray) "[ … ]" else "{ … }")
                if (!isOpen) return
                children.take(MAX_CHILDREN).forEach { (childKey, child) -> add(childKey, child, "$path/$childKey", depth + 1) }
                if (children.size > MAX_CHILDREN) lines += TreeLine("$path/…", depth + 1, "${children.size - MAX_CHILDREN} more. Copy gives all.", plain = true)
                if (!fields) lines += TreeLine("$path/end", depth, if (element is JsonArray) "]" else "}", plain = true)
            }
        }
    }
    if (!fields) { json.forEach { (key, element) -> add(key, element, key, 0) }; return lines }
    val groups = json.filter { (key, element) -> key !in firstFields && element !is JsonPrimitive }
    val rest = json.filter { (key, element) -> key !in firstFields && element is JsonPrimitive }
    firstFields.forEach { key -> json[key]?.let { add(key, it, key, 0) } }
    if (rest.isNotEmpty()) {
        val isOpen = MORE in open
        lines += TreeLine(MORE, 0, "${rest.size} more fields", group = true, open = isOpen)
        if (isOpen) rest.forEach { (key, element) -> add(key, element, key, 1) }
    }
    groups.forEach { (key, element) -> add(key, element, key, 0) }
    return lines
}

private fun counted(count: Int, what: String) = if (count == 1) "1 $what" else "$count ${what}s"

/** A fraction cut to two places, to fit the card. Copy and the JSON view keep every digit. */
private fun JsonPrimitive.short(): String = doubleOrNull?.takeIf { !isString && longOrNull == null }?.let { (kotlin.math.round(it * 100) / 100).toString() } ?: content

private fun String.camel(): String = split('_').mapIndexed { index, part -> if (index == 0) part else part.replaceFirstChar { it.uppercase() } }.joinToString("")

private fun absentText(path: String) = if (path.startsWith("quality/") || path.contains("/samples/")) "not measured" else "none"

private fun JsonObject.isMeasure() = keys == setOf("average", "worst", "latest")

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.measureText() = listOfNotNull(
    number("average")?.let { "avg ${it.rounded()}" }, number("worst")?.let { "worst ${it.rounded()}" }, number("latest")?.let { "latest ${it.rounded()}" },
).joinToString(" · ")

private fun JsonElement.text(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull

private fun JsonElement.isUnusual() = text("type") in unusualTypes

/** What a group holds, so it says something while closed. */
private fun hint(path: String, element: JsonElement): String? = when {
    path == "timeline" && element is JsonObject -> {
        val events = element["events"] as? JsonArray
        val unusual = events?.count { it.isUnusual() } ?: 0
        listOfNotNull(
            events?.let { counted(it.size, "event") }, "$unusual unusual".takeIf { unusual > 0 },
            (element["samples"] as? JsonArray)?.let { counted(it.size, "sample") },
        ).joinToString(" · ")
    }
    path == "provider_stats" && element is JsonObject -> counted(element.size, "key")
    // One event: what and when. One sample: when.
    path.startsWith("timeline/events/") -> listOfNotNull(element.text("type"), element.text("at_millis")?.toLongOrNull()?.let(::millisText)).joinToString(" · ")
    path.startsWith("timeline/samples/") -> element.text("at_millis")?.toLongOrNull()?.let(::millisText)
    element is JsonArray -> counted(element.size, "item")
    element is JsonObject -> counted(element.size, "field")
    else -> null
}

/** The same tones as the cards above: a reconnect is worth a look, an error or a bad loss is trouble. */
private fun tone(path: String, element: JsonElement): ValueTone {
    val key = path.substringAfterLast('/')
    val number = (element as? JsonPrimitive)?.doubleOrNull
    return when {
        path == "error" && element !is JsonNull -> ValueTone.BAD
        path == "reconnect_count" && ((element as? JsonPrimitive)?.intOrNull ?: 0) > 0 -> ValueTone.FAIR
        key == "worst_network_quality" && (element as? JsonPrimitive)?.contentOrNull == "POOR" -> ValueTone.BAD
        key.endsWith("_loss_percent") && element is JsonObject && (element.number("worst") ?: 0.0) >= BAD_LOSS -> ValueTone.BAD
        key == "worst" && path.contains("_loss_percent/") && number != null && number >= BAD_LOSS -> ValueTone.BAD
        path.startsWith("timeline/events/") && element.isUnusual() -> ValueTone.BAD
        path == "timeline" && ((element as? JsonObject)?.get("events") as? JsonArray)?.any { it.isUnusual() } == true -> ValueTone.FAIR
        else -> ValueTone.PLAIN
    }
}

private const val BAD_LOSS = 10.0

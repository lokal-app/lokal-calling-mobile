package com.lokalapps.sdk.calling.demo.providers

/**
 * The providers this phone signs in to are kept as their demo IDs, in the order they were picked. The first is the
 * one on screen: its form, its test data and the header's connection. These work that list out and save it.
 */

/** [picked] with [id] taken out, or put last if it wasn't there. */
internal fun toggledPick(picked: List<String>, id: String): List<String> = if (id in picked) picked - id else picked + id

/** [picked] as the platform saves it between launches. */
internal fun savedPick(picked: List<String>): String = PICKED + picked.joinToString(",")

/**
 * The picked providers read from what [savedPick] wrote, keeping only those in [all]. Nothing saved picks them all.
 * An older build saved one ID, the provider on screen, and signed in to every one: that reads as it first, then the rest.
 */
internal fun readPick(saved: String?, all: List<String>): List<String> = when {
    saved == null -> all
    saved.startsWith(PICKED) -> saved.removePrefix(PICKED).split(",").filter { it in all }.distinct()
    saved in all -> listOf(saved) + (all - saved)
    else -> all
}

private const val PICKED = "picked="

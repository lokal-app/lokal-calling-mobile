package com.lokalapps.sdk.calling.demo.controller

import kotlin.math.abs
import kotlin.test.*

/** The test game sound: four notes and a pause, quiet enough not to clip, and silent where the loop joins. */
class GameMelodyTest {
    @Test fun theMelodyIsFourNotesAndAPauseWithinRange() {
        val samples = gameMelody(44_100)
        assertEquals(4 * 6_615 + 26_460, samples.size)
        assertTrue(samples.all { abs(it) <= 0.3f })
        assertTrue(samples.any { abs(it) > 0.25f })
        // The loop joins in silence, so it doesn't click.
        assertEquals(0f, samples.first())
        assertEquals(0f, samples.last())
    }
}

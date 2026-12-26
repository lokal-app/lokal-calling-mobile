package com.lokalapps.sdk.calling.demo.providers

import kotlin.test.Test
import kotlin.test.assertEquals

class PickedProvidersTest {
    private val all = listOf("agora", "stream")

    @Test fun aTapPicksAProviderLastOrDropsIt() {
        assertEquals(listOf("agora", "stream"), toggledPick(listOf("agora"), "stream"))
        assertEquals(listOf("stream"), toggledPick(listOf("agora", "stream"), "agora"))
        assertEquals(emptyList(), toggledPick(listOf("stream"), "stream"))
        // Dropped and picked again, a provider goes last, so the other is the one on screen.
        assertEquals(listOf("stream", "agora"), toggledPick(toggledPick(all, "agora"), "agora"))
    }

    @Test fun thePickedProvidersComeBackAsSavedInTheirOrder() {
        assertEquals(listOf("stream", "agora"), readPick(savedPick(listOf("stream", "agora")), all))
        assertEquals(listOf("stream"), readPick(savedPick(listOf("stream")), all))
        assertEquals(emptyList(), readPick(savedPick(emptyList()), all))
    }

    @Test fun nothingSavedPicksEveryProvider() {
        assertEquals(all, readPick(null, all))
    }

    @Test fun anOlderBuildsSavedProviderIsFirstWithTheRestPicked() {
        assertEquals(listOf("stream", "agora"), readPick("stream", all))
        assertEquals(all, readPick("agora", all))
    }

    @Test fun aSavedProviderTheDemoNoLongerHasIsLeftOut() {
        assertEquals(listOf("agora"), readPick("picked=gone,agora,agora", all))
        assertEquals(all, readPick("gone", all))
    }
}

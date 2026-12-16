package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.agora.*
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.APP_ID
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.CHANNEL
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.DEFAULT_CHANNEL
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTC_TOKEN
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTM_TOKEN
import kotlin.test.*

/**
 * The credentials form, with Agora's fields: a channel setting, and an App ID and two tokens as credentials. It holds
 * state only; the backend's credentials are filled in by the controller.
 */
class SetupFormTest {
    private val agora = AgoraDemoProvider(LocalTokenSource("a".repeat(32), "b".repeat(32)))
    private val form = SetupForm { agora }
    private val made = mapOf(APP_ID to "a".repeat(32), RTM_TOKEN to "made", RTC_TOKEN to "made")

    /** [userId]'s setup as the backend returns it: the form's values plus made credentials. */
    private fun backendFills() {
        val setup = requireNotNull(form.state.value.setup())
        form.fill(setup.copy(values = setup.values + made))
    }

    @Test fun configurationDoesNotSelectAUser() {
        assertEquals(SetupInput(), form.state.value)
    }

    @Test fun selectingAUserStartsFromTheProvidersDefaultsWithNoCredentials() {
        assertTrue(form.select("1001"))
        assertEquals("1001", form.state.value.userId)
        assertEquals(mapOf(CHANNEL to DEFAULT_CHANNEL), form.state.value.values)
        assertEquals("1002", form.state.value.peerId)
        assertFalse(form.select("1001"))
        assertTrue(form.select("1002"))
    }

    @Test fun aBlankUserChangesNothing() {
        form.select("1001")
        val before = form.state.value
        assertFalse(form.select(" "))
        assertEquals(before, form.state.value)
    }

    @Test fun editingASettingDropsTheMadeCredentialsAndAsksForNewOnes() {
        form.select("1001")
        backendFills()
        assertTrue(form.edit(CHANNEL, "other"))
        assertEquals(mapOf(CHANNEL to "other"), form.state.value.values)
    }

    @Test fun credentialsChangeOnlyWhenTypedByHand() {
        form.select("1001")
        backendFills()
        assertFalse(form.edit(RTM_TOKEN, "typed"))
        assertEquals("made", form.state.value[RTM_TOKEN])
        form.setManualCredentials(true)
        assertEquals("made", form.state.value[RTM_TOKEN], "manual mode starts from the made credentials")
        assertFalse(form.edit(RTM_TOKEN, "manual-rtm"))
        assertFalse(form.edit(CHANNEL, "manual-channel"), "a typed setting keeps typed credentials")
        val setup = requireNotNull(form.state.value.setup())
        assertTrue(setup.manualCredentials)
        assertEquals("manual-rtm", setup[RTM_TOKEN])
        assertEquals("manual-channel", setup[CHANNEL])
        form.fill(setup)
        assertEquals(setup, form.state.value.setup())
    }

    @Test fun leavingManualModeDropsTheTypedCredentials() {
        form.select("1001")
        form.setManualCredentials(true)
        form.edit(APP_ID, "b".repeat(32))
        form.setManualCredentials(false)
        assertFalse(form.state.value.manualCredentials)
        assertEquals(mapOf(CHANNEL to DEFAULT_CHANNEL), form.state.value.values)
    }

    @Test fun anUnknownFieldOrNoUserChangesNoCredentials() {
        assertFalse(form.edit("unknown", "x"))
        assertFalse(form.edit(CHANNEL, "before-a-user"), "no user: nothing to make credentials for")
        assertEquals("before-a-user", form.state.value[CHANNEL])
    }

    @Test fun deselectingKeepsTheSettingsButNotTheCredentials() {
        form.select("1001")
        backendFills()
        form.edit(CHANNEL, "other")
        form.deselect()
        assertEquals(SetupInput(values = mapOf(CHANNEL to "other")), form.state.value)
    }

    @Test fun fillingShowsTheConnectingUserAndClearingStopsIt() {
        val setup = DemoSetup("1002", values = mapOf(APP_ID to "b".repeat(32), RTM_TOKEN to "rtm", RTC_TOKEN to "rtc", CHANNEL to "other"))
        form.fill(setup)
        assertEquals(SetupInput("1002", setup.values, peerId = "1001"), form.state.value)
        form.clear()
        assertEquals(SetupInput(), form.state.value)
        assertFalse(form.select("1001"))
        form.fill(setup)
        assertEquals(SetupInput(), form.state.value)
    }

    @Test fun thePartnerIsKeptThroughEdits() {
        form.select("1001")
        form.choosePartner("1004")
        form.edit(CHANNEL, "other")
        backendFills()
        assertEquals("1004", form.state.value.peerId)
    }

    @Test fun typedCredentialsPassAgorasChecksWithoutABuildTimeCertificate() {
        val provider = AgoraDemoProvider(LocalTokenSource("", ""))
        val missing = SetupForm { provider }
        missing.select("1001")
        missing.setManualCredentials(true)
        missing.edit(APP_ID, "a".repeat(32))
        missing.edit(RTM_TOKEN, "rtm")
        missing.edit(RTC_TOKEN, "rtc")
        val setup = requireNotNull(missing.state.value.setup())
        assertNull(setup.problem() ?: provider.problem(setup))
    }
}

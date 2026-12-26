package com.lokalapps.sdk.calling.demo.backend

import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.ConnectRequest
import com.lokalapps.sdk.calling.ConnectionState
import com.lokalapps.sdk.calling.InvalidBackendDataException
import com.lokalapps.sdk.calling.ProviderConnection
import com.lokalapps.sdk.calling.demo.providers.ProviderStatus
import com.lokalapps.sdk.calling.demo.ui.screens.providerStatusText
import kotlinx.serialization.json.*
import kotlin.test.*

class ConnectDocumentsTest {
    private fun entry(provider: String, user: String = "1001") = buildJsonObject {
        put("provider", provider); putJsonObject("provider_data") { put("user_id", user) }
    }
    private fun document(vararg entries: JsonObject) = buildJsonObject {
        putJsonObject("settings") { put("incoming_call_ring_timeout_millis", 30_000) }
        putJsonArray("providers") { entries.forEach { add(it) } }
    }

    @Test fun theOtherProviderIsAddedAfterTheDocumentsOwn() {
        val both = withProviders(document(entry("agora")), listOf(entry("stream")))
        assertEquals(listOf("agora", "stream"), listedProviders(both))
        // The settings stay, and the SDK reads the result as connect data for both.
        assertEquals(document(entry("agora"))["settings"], both["settings"])
        assertEquals(listOf(CallingProvider.AGORA, CallingProvider.STREAM), ConnectRequest.fromJson(both).providers.map { it.provider })
    }

    @Test fun aProviderTheDocumentAlreadyListsIsLeftAsWritten() {
        val edited = document(entry("agora"), entry("stream", user = "edited"))
        assertSame(edited, withProviders(edited, listOf(entry("stream"))))
    }

    @Test fun nothingToAddLeavesTheDocumentAlone() {
        val one = document(entry("agora"))
        assertSame(one, withProviders(one, emptyList()))
    }

    @Test fun aDocumentWithNoProvidersListGetsOne() {
        val bare = buildJsonObject { putJsonObject("settings") {} }
        assertEquals(listOf("stream"), listedProviders(withProviders(bare, listOf(entry("stream")))))
    }

    @Test fun aRefusedTokenGoesOnlyToItsProvider() {
        val agora = buildJsonObject { put("provider", "agora"); putJsonObject("provider_data") { put("app_id", "a"); put("user_id", "1001"); put("rtm_token", "good") } }
        val stream = buildJsonObject { put("provider", "stream"); putJsonObject("provider_data") { put("user_id", "1001"); put("user_token", "good") } }
        val invalid = buildJsonObject { put("rtm_token", "invalid"); put("rtc_token", "invalid") }
        val spoiled = withBadTokensFor(document(agora, stream), "agora", invalid)
        val entries = spoiled.getValue("providers").jsonArray
        // The token it carries is replaced; the audio token it doesn't carry isn't added; the rest stays.
        assertEquals(buildJsonObject { put("app_id", "a"); put("user_id", "1001"); put("rtm_token", "invalid") }, entries[0].jsonObject["provider_data"])
        assertEquals(stream, entries[1])
        assertEquals(document(agora, stream)["settings"], spoiled["settings"])
    }

    @Test fun aRefusedTokenForAProviderTheDocumentDoesNotListChangesNothing() {
        val one = document(entry("agora"))
        assertEquals(one, withBadTokensFor(one, "stream", buildJsonObject { put("user_token", "invalid") }))
    }

    @Test fun aCallsDataGetsARefusedTokenToo() {
        val callData = buildJsonObject { put("peer_id", "1002"); put("channel_name", "room"); put("rtc_token", "good") }
        val invalid = buildJsonObject { put("rtm_token", "invalid"); put("rtc_token", "invalid") }
        assertEquals(buildJsonObject { put("peer_id", "1002"); put("channel_name", "room"); put("rtc_token", "invalid") }, withBadTokens(callData, invalid))
    }

    @Test fun aNamedStepModeIsChangedAndTheRestStays() {
        val named = buildJsonObject {
            putJsonObject("settings") { put("incoming_call_ring_timeout_millis", 30_000); put("call_step_mode", "parallel") }
            putJsonArray("providers") { add(entry("agora")) }
        }
        val changed = withStepModeChanged(named, "sequential")
        assertEquals(buildJsonObject { put("incoming_call_ring_timeout_millis", 30_000); put("call_step_mode", "sequential") }, changed["settings"])
        assertEquals(named["providers"], changed["providers"])
        // The same mode, no mode and no settings all leave the document alone.
        assertSame(named, withStepModeChanged(named, "parallel"))
        val unnamed = document(entry("agora"))
        assertSame(unnamed, withStepModeChanged(unnamed, "sequential"))
        val bare = buildJsonObject { putJsonArray("providers") {} }
        assertSame(bare, withStepModeChanged(bare, "sequential"))
    }

    @Test fun theStepModeIsAddedOnlyWhereTheDocumentLeavesRoom() {
        val unnamed = document(entry("agora"))
        assertEquals(buildJsonObject { put("incoming_call_ring_timeout_millis", 30_000); put("call_step_mode", "sequential") }, withStepMode(unnamed, "sequential")["settings"])
        // No settings, or null ones, get the mode alone.
        val onlyMode = buildJsonObject { put("call_step_mode", "sequential") }
        assertEquals(onlyMode, withStepMode(buildJsonObject { putJsonArray("providers") {} }, "sequential")["settings"])
        assertEquals(onlyMode, withStepMode(buildJsonObject { put("settings", JsonNull) }, "sequential")["settings"])
        // A mode the document names stays.
        val named = buildJsonObject { putJsonObject("settings") { put("call_step_mode", "parallel") } }
        assertSame(named, withStepMode(named, "sequential"))
    }

    @Test fun settingsThatAreNotAnObjectReachTheSdkAsWritten() {
        listOf(JsonPrimitive(false), JsonPrimitive("on"), buildJsonArray { }).forEach { settings ->
            val edited = buildJsonObject { put("settings", settings); putJsonArray("providers") { add(entry("agora")) } }
            assertSame(edited, withStepMode(edited, "sequential"))
            assertFailsWith<InvalidBackendDataException> { ConnectRequest.fromJson(withStepMode(edited, "sequential")) }
        }
    }

    @Test fun aProvidersRowSaysWhereItsLoginStands() {
        fun text(connection: ProviderConnection, problem: String? = null) = providerStatusText(ProviderStatus("Stream", connection, selected = false, problem, CallingProvider.STREAM))
        assertEquals("connected", text(ProviderConnection(ConnectionState.CONNECTED)))
        assertEquals("reconnecting", text(ProviderConnection(ConnectionState.RECONNECTING)))
        assertEquals("offline · CREDENTIAL_FAILURE", text(ProviderConnection(error = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Refused."))))
        assertEquals("not set up in this build", text(ProviderConnection(), problem = "No keys."))
        assertEquals("offline", text(ProviderConnection()))
    }
}

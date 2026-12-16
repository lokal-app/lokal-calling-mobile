package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.APP_ID
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.CHANNEL
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTC_TOKEN
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTM_TOKEN

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CredentialRequest

/**
 * Agora's backend, played by the demo: users need no setup, tokens are signed here with the App ID and certificate,
 * and a call needs only a channel name. All three jobs are instant and local.
 */
internal class AgoraBackend(private val source: TokenSource) : DemoBackend {
    override val capabilities = BackendCapabilities()
    override val configurationError: String? get() = source.configurationError
    override val setupGuide = SetupGuide(
        steps = listOf(
            "In the Agora Console, open your project (RTC and Signaling enabled) and copy its App ID and primary certificate.",
            "Add them to local.properties at the workspace root, next to kmp and react-native.",
            "Rebuild and reinstall the demo on both phones: the keys are read at build time.",
        ),
        file = "local.properties (workspace root)",
        snippet = "AGORA_APP_ID=<32-character App ID>\nAGORA_APP_CERTIFICATE=<32-character primary certificate>",
    )
    override var lifetimeSeconds: Int
        get() = source.lifetimeSeconds
        set(value) { source.lifetimeSeconds = value }

    /** One combined token serves both Signaling (RTM) and audio (RTC). */
    override suspend fun issueCredentials(setup: DemoSetup, lifetimeSeconds: Int): DemoSetup {
        if (setup.manualCredentials) return setup
        val token = source.issue(setup.userId, setup[CHANNEL], lifetimeSeconds).token
        return setup.copy(values = setup.values + mapOf(APP_ID to source.appId, RTM_TOKEN to token, RTC_TOKEN to token))
    }

    /**
     * One combined token answers every item: it's for the call's own channel when a media token is asked for, else
     * for the connected user's channel. Signaling accepts it either way.
     */
    override suspend fun answer(request: CredentialRequest, current: DemoSetup, lifetimeSeconds: Int): DemoSetup {
        require(request.provider == CallingProvider.AGORA) { "This token request is for ${request.provider.code}, not Agora." }
        val ask = DemoTokenRequest(request.data)
        require(ask.userId == current.userId) { "The token request must belong to the connected user." }
        return issueCredentials(current.with(CHANNEL, ask.mediaChannel ?: current[CHANNEL]), lifetimeSeconds)
    }
}

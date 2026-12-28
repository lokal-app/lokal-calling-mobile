package com.lokalapps.sdk.calling.demo.ui.inspector

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.ConnectionState
import com.lokalapps.sdk.calling.ProviderConnection
import com.lokalapps.sdk.calling.demo.providers.ProviderStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionCardsTest {
    private val online = ProviderConnection(ConnectionState.CONNECTED)
    private val offline = ProviderConnection()
    private fun row(provider: CallingProvider, connection: ProviderConnection) = ProviderStatus(provider.code, connection, selected = false, problem = null, provider)

    @Test fun eachPickedProviderGetsACardInTheOrderPicked() {
        val cards = connectionCards(listOf(row(CallingProvider.STREAM, offline), row(CallingProvider.AGORA, online)), CallingProvider.AGORA, online)
        assertEquals(listOf("stream" to offline, "agora" to online), cards)
    }

    @Test fun aProviderPickedTwiceGetsOneCard() {
        val cards = connectionCards(listOf(row(CallingProvider.AGORA, online), row(CallingProvider.AGORA, online)), CallingProvider.AGORA, online)
        assertEquals(listOf("agora" to online), cards)
    }

    @Test fun withNonePickedTheProviderOnScreenIsShown() {
        assertEquals(listOf("stream" to offline), connectionCards(emptyList(), CallingProvider.STREAM, offline))
    }
}

package com.lokalapps.sdk.calling.agora.media

import kotlin.test.*

class PeerOfflineTest {
    @Test fun agoraGetsTheSamePeriodTheReconnectWindowSubtracts() {
        assertEquals("""{"rtc.peer.offline_period":5000}""", peerOfflineParameters(5_000))
        assertEquals("""{"rtc.peer.offline_period":10000}""", peerOfflineParameters(10_000))
    }
}

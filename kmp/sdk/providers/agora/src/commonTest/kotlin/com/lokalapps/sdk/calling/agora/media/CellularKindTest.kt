package com.lokalapps.sdk.calling.agora.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CellularKindTest {
    @Test fun thePhonesRadioNameGivesTheKindOfMobileNetwork() {
        assertEquals(AGORA_5G, cellularKind("CTRadioAccessTechnologyNR"))
        assertEquals(AGORA_5G, cellularKind("CTRadioAccessTechnologyNRNSA"))
        assertEquals(AGORA_4G, cellularKind("CTRadioAccessTechnologyLTE"))
        assertEquals(AGORA_3G, cellularKind("CTRadioAccessTechnologyHSDPA"))
        assertEquals(AGORA_2G, cellularKind("CTRadioAccessTechnologyEdge"))
        assertNull(cellularKind("CTRadioAccessTechnologyNewer")); assertNull(cellularKind(null))
    }

    @Test fun thePhonesAnswerReplacesAgorasOnlyOnAMobileNetwork() {
        // Agora said 3G on a 5G network.
        assertEquals(AGORA_5G, networkKind(AGORA_3G) { "CTRadioAccessTechnologyNR" })
        // The phone gave no name, or one this code doesn't know: Agora's reading stays.
        assertEquals(AGORA_3G, networkKind(AGORA_3G) { null })
        assertEquals(AGORA_4G, networkKind(AGORA_4G) { "CTRadioAccessTechnologyNewer" })
        // Wi-Fi and "disconnected" are Agora's to say, and the phone isn't asked.
        assertEquals(2, networkKind(2) { error("not asked") })
        assertEquals(0, networkKind(0) { error("not asked") })
    }
}

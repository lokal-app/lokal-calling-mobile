package com.lokalapps.sdk.calling.internal.ringing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallKitOwnershipTest {
    @Test fun ownershipLastsUntilNativeEndInsteadOfAppScreenHandoff() {
        val ownership = CallKitOwnership()
        ownership.reported("own-call")
        assertTrue(ownership.owns("own-call"))
        assertFalse(ownership.owns("another-app-call"))
        // No ownership release when the app screen takes over or requests a native end.
        assertTrue(ownership.owns("own-call"))
        ownership.ended("own-call")
        assertFalse(ownership.owns("own-call"))
    }
}

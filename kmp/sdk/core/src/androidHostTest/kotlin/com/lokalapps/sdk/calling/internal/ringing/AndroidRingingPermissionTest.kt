package com.lokalapps.sdk.calling.internal.ringing

import com.lokalapps.sdk.core.app.HostApp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull

internal class AndroidRingingPermissionTest {
    @Test
    fun missingHostApplicationDoesNotClaimBackgroundRingingIsAllowed() {
        assertNull(HostApp.application)
        assertFalse(platformCanRingInBackground())
    }
}

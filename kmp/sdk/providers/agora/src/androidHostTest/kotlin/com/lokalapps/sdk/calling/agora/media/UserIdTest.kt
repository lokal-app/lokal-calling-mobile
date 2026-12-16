package com.lokalapps.sdk.calling.agora.media

import kotlin.test.*

class UserIdTest {
    @Test fun agorasJavaNumbersPastIntMaxReadAsTheUnsignedUserId() {
        assertEquals("1001", userIdOf(1001))
        assertEquals("4294967295", userIdOf(-1))
        assertEquals("2147483648", userIdOf(Int.MIN_VALUE))
    }
}

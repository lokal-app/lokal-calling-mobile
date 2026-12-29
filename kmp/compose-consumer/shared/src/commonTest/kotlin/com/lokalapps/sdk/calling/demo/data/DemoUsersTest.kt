package com.lokalapps.sdk.calling.demo.data

import kotlin.test.*

class DemoUsersTest {
    @BeforeTest fun clean() = DemoUsers.reset()
    @AfterTest fun restore() = DemoUsers.reset()

    @Test fun fourUsersAreBuiltInAsTwoPairs() {
        assertEquals(listOf("1001", "1002", "1003", "1004"), DemoUsers.users.value.map { it.id })
        assertEquals("1002", DemoUsers.partnerOf("1001"))
        assertEquals("1003", DemoUsers.partnerOf("1004"))
        assertEquals("User C", userName("1003"))
        assertEquals("C", letterOf("1003"))
    }

    @Test fun anAddedUserGetsANameAndAPartner() {
        assertNull(DemoUsers.add(" 2001 ", ""))
        assertNull(DemoUsers.add("2002", "Asha"))
        assertEquals("User 2001", userName("2001"))
        assertEquals("A", letterOf("2002"))
        assertEquals("1001", DemoUsers.partnerOf("2001"))
        assertEquals("User 2001 already exists.", DemoUsers.add("2001", "Again"))
        assertEquals("Enter a user ID.", DemoUsers.add("  ", "Nobody"))
    }

    @Test fun anIdTheCallerRefusesIsNotAdded() {
        assertEquals("No 2001.", DemoUsers.add(" 2001 ", "") { id -> "No $id." })
        assertEquals(4, DemoUsers.users.value.size)
        // The built-in checks come first.
        assertEquals("User 1001 already exists.", DemoUsers.add("1001", "") { "Refused." })
    }

    @Test fun aChosenPartnerIsKeptUntilRemoved() {
        DemoUsers.add("2001", "")
        DemoUsers.choosePartner("1001", "2001")
        assertEquals("2001", DemoUsers.partnerOf("1001"))
        DemoUsers.choosePartner("1001", "1001")
        assertEquals("2001", DemoUsers.partnerOf("1001"))
        DemoUsers.remove("2001")
        assertEquals("1002", DemoUsers.partnerOf("1001"))
        DemoUsers.remove("1002")
        assertTrue(DemoUsers.users.value.any { it.id == "1002" }, "built-in users stay")
    }

    @Test fun usersAndPartnersSurviveARestart() {
        var saved: String? = null
        DemoUsers.onChange = { saved = it }
        DemoUsers.add("2001", "Asha")
        DemoUsers.choosePartner("1003", "2001")
        DemoUsers.onChange = null
        DemoUsers.reset()
        assertEquals("1004", DemoUsers.partnerOf("1003"))
        DemoUsers.restore(saved)
        assertEquals("Asha", userName("2001"))
        assertEquals("2001", DemoUsers.partnerOf("1003"))
    }

    @Test fun theConfigCarriesThePartnerAndRefusesCallingYourself() {
        DemoUsers.choosePartner("1001", "1004")
        val setup = DemoSetup("1001")
        assertEquals("1004", setup.peerId)
        assertNull(setup.problem())
        assertEquals("Choose a partner other than yourself.", setup.copy(peerId = "1001").problem())
    }
}

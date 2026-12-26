package com.lokalapps.sdk.calling.demo.backend

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*

class BackendStepsTest {
    private val steps = BackendSteps()

    @Test fun aJobsResultComesBackAndAFailureSaysWhy() = runTest {
        assertEquals(2, steps.run("double", JsonPrimitive(1), job = { 2 }, output = { JsonPrimitive(it) }))
        var why: String? = null
        val failed = steps.run<Int>("refuse", null, onFailure = { why = it }, job = { throw BackendException("User 9 doesn't exist.") },
            output = { JsonPrimitive(it) })
        assertNull(failed)
        assertEquals("User 9 doesn't exist.", why)
        assertNull(steps.run<Int>("crash", null, onFailure = { why = it }, job = { error("boom") }, output = { JsonPrimitive(it) }))
        // Not the error's class name: a release build renames it.
        assertEquals("Unexpected error: boom", why)
        assertNull(steps.run<Int>("crash", null, onFailure = { why = it }, job = { throw IllegalStateException() }, output = { JsonPrimitive(it) }))
        assertEquals("Unexpected error with no message. The log has the details.", why)
        assertNull(steps.run<Int>("refuse", null, onFailure = { why = it }, job = { throw BackendException("") }, output = { JsonPrimitive(it) }))
        assertEquals("The backend step failed with no message.", why)
    }

    @Test fun stepsChangeByKindAndAProviderChangeClearsEverything() {
        steps.show(listOf(BackendStep(BackendStep.Kind.USER, "User", BackendStep.State.RUNNING),
            BackendStep(BackendStep.Kind.CREDENTIALS, "Token", BackendStep.State.WAITING)))
        steps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.DONE, "Issued")
        assertEquals(BackendStep.State.RUNNING, steps.steps.value[0].state)
        assertEquals(BackendStep(BackendStep.Kind.CREDENTIALS, "Token", BackendStep.State.DONE, "Issued"), steps.steps.value[1])
        steps.userStatus("1001", UserStatus(UserStatus.State.READY))
        steps.clear()
        assertTrue(steps.steps.value.isEmpty())
        assertTrue(steps.userStatuses.value.isEmpty())
    }

    @Test fun lifetimesReadAsHoursOrMinutes() {
        assertEquals("1 hour", lifetimeText(3600))
        assertEquals("2 hours", lifetimeText(7200))
        assertEquals("5 min", lifetimeText(300))
    }
}

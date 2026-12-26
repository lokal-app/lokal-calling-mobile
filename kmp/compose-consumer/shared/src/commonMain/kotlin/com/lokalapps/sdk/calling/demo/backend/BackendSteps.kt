package com.lokalapps.sdk.calling.demo.backend

import com.lokalapps.sdk.calling.demo.timeline.DemoTimeline
import com.lokalapps.sdk.core.logging.Log

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonElement

/** One backend job, as the credentials screen lists it. */
data class BackendStep(val kind: Kind, val title: String, val state: State, val detail: String = "") {
    enum class Kind { USER, CREDENTIALS, CALL }
    enum class State {
        /** Not started, or waiting for another step. */
        WAITING,
        RUNNING,
        DONE,
        /** The tester has to act, for example create the user. */
        ACTION_NEEDED,
        FAILED,
    }
}

/** Whether a user can use the provider, as far as this phone knows. */
data class UserStatus(val state: State, val detail: String = "") {
    enum class State { CHECKING, READY, MISSING, CREATING, FAILED }
}

/**
 * The backend jobs for the user on the credentials screen, and each user's status with the provider. Runs each job
 * and records it in the timeline. Main thread only.
 */
internal class BackendSteps {
    private val list = MutableStateFlow<List<BackendStep>>(emptyList())
    /** The current user's jobs, in order. */
    val steps: StateFlow<List<BackendStep>> = list.asStateFlow()

    private val users = MutableStateFlow<Map<String, UserStatus>>(emptyMap())
    /** Each user's status with the selected provider, for providers that create users. */
    val userStatuses: StateFlow<Map<String, UserStatus>> = users.asStateFlow()

    fun show(steps: List<BackendStep>) { list.value = steps }

    fun set(kind: BackendStep.Kind, state: BackendStep.State, detail: String) =
        list.update { steps -> steps.map { if (it.kind == kind) it.copy(state = state, detail = detail) else it } }

    fun userStatus(userId: String, status: UserStatus) = users.update { it + (userId to status) }

    /** The provider changed: no step and no user status carries over. */
    fun clear() { list.value = emptyList(); users.value = emptyMap() }

    /**
     * Runs one backend job and records it in the timeline. Returns its result, or null after recording why it failed:
     * the message of a [BackendException] or [IllegalArgumentException]. Anything else is not expected: it is reported,
     * and shown by its message. An error's class name is never shown, since a release build renames it.
     */
    suspend fun <T> run(name: String, input: JsonElement?, onFailure: (String) -> Unit = {}, job: suspend () -> T, output: (T) -> JsonElement): T? =
        try {
            job().also { DemoTimeline.backend(name, input, output(it), null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = when (e) {
                is BackendException, is IllegalArgumentException -> e.message?.takeIf { it.isNotBlank() } ?: "The backend step failed with no message."
                else -> {
                    Log.unexpected("demo_backend_step_failed", mapOf("step" to name), e) { "The demo's backend step failed unexpectedly: $name" }
                    e.message?.takeIf { it.isNotBlank() }?.let { "Unexpected error: $it" } ?: "Unexpected error with no message. The log has the details."
                }
            }
            DemoTimeline.backend(name, input, null, message)
            onFailure(message)
            null
        }
}

/** "1 hour", "5 min": a token lifetime for the screens. */
internal fun lifetimeText(seconds: Int): String = when {
    seconds % 3600 == 0 -> "${seconds / 3600} hour" + if (seconds == 3600) "" else "s"
    else -> "${seconds / 60} min"
}

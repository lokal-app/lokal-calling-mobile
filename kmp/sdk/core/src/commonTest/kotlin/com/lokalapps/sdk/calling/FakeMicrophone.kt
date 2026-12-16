package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.microphone.*

import com.lokalapps.sdk.core.permissions.PermissionState
import kotlinx.coroutines.CompletableDeferred

/**
 * Stands in for the OS microphone permission, through Core. Each prompt waits until the test answers it. [blocked]:
 * the OS won't show its prompt, so asking answers at once.
 */
internal class FakeMicrophone(var granted: Boolean = true, var blocked: Boolean = false) : SystemMicrophone {
    /** The app isn't set up for the microphone: nothing can grant it. */
    var unavailable = false
    var prompts = 0
    private var open: CompletableDeferred<Boolean>? = null
    val promptShowing get() = open != null

    private val now get() = when {
        unavailable -> PermissionState.UNAVAILABLE
        granted -> PermissionState.GRANTED
        else -> PermissionState.DENIED
    }

    override suspend fun state() = now

    override suspend fun request(): PermissionState {
        // Like the OS: once blocked, it answers at once, with no prompt.
        if (now != PermissionState.DENIED || blocked) return now
        // Like Core: asking while a prompt shows gets that prompt's answer.
        val prompt = open ?: CompletableDeferred<Boolean>().also { open = it; prompts++ }
        prompt.await()
        return now
    }

    /** Answers the prompt. [forGood]: a refusal that blocks the prompt from now on. */
    fun answer(allow: Boolean, forGood: Boolean = false) {
        val prompt = checkNotNull(open) { "No prompt is showing." }
        granted = allow
        blocked = !allow && forGood
        open = null
        prompt.complete(allow)
    }
}

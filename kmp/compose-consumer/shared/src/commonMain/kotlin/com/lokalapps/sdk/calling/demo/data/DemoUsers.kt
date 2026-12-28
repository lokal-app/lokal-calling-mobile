package com.lokalapps.sdk.calling.demo.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A test user: an ID and a name. What a provider needs for one is its own (DemoProvider.newUserNote). */
@Serializable
data class DemoUser(val id: String, val name: String)

/**
 * The demo's test users: four built in, two pairs, plus any added in the app. Each user calls their partner,
 * chosen in the lobby. Demo data, not an SDK rule: the SDK takes any user ID. The platform saves [saved] and
 * hands it back to [restore] after a restart.
 */
internal object DemoUsers {
    val builtIn = listOf(DemoUser("1001", "User A"), DemoUser("1002", "User B"), DemoUser("1003", "User C"), DemoUser("1004", "User D"))

    @Serializable
    private data class Saved(val added: List<DemoUser> = emptyList(), val partners: Map<String, String> = emptyMap())

    private val state = MutableStateFlow(Saved())
    private val list = MutableStateFlow(builtIn)
    val users: StateFlow<List<DemoUser>> = list.asStateFlow()

    /** Told after each change, with the text to save. */
    var onChange: ((String) -> Unit)? = null

    val saved: String get() = json.encodeToString(Saved.serializer(), state.value)

    fun restore(saved: String?) {
        if (saved == null) return
        update(runCatching { json.decodeFromString(Saved.serializer(), saved) }.getOrDefault(Saved()), notify = false)
    }

    /** Adds a user, or returns why it can't. A blank name becomes "User <id>". [problem] is the caller's own check of the ID. */
    fun add(id: String, name: String, problem: (id: String) -> String? = { null }): String? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return "Enter a user ID."
        if (list.value.any { it.id == trimmed }) return "User $trimmed already exists."
        problem(trimmed)?.let { return it }
        update(state.value.let { it.copy(added = it.added + DemoUser(trimmed, name.trim().ifEmpty { "User $trimmed" })) })
        return null
    }

    /** Removes a user added in the app; built-in users stay. */
    fun remove(id: String) = update(state.value.let { saved ->
        saved.copy(added = saved.added.filterNot { it.id == id }, partners = saved.partners.filter { (user, partner) -> user != id && partner != id })
    })

    fun isAdded(id: String) = state.value.added.any { it.id == id }

    /** Who [userId] calls: their chosen partner, else the other one of a built-in pair, else the first other user. */
    fun partnerOf(userId: String): String {
        val others = list.value.map { it.id } - userId
        state.value.partners[userId]?.takeIf { it in others }?.let { return it }
        PAIRS[userId]?.let { return it }
        return others.firstOrNull().orEmpty()
    }

    fun choosePartner(userId: String, partnerId: String) {
        if (partnerId != userId) update(state.value.let { it.copy(partners = it.partners + (userId to partnerId)) })
    }

    fun nameOf(id: String): String = list.value.firstOrNull { it.id == id }?.name ?: "User $id"

    /** The avatar letter: "User A" gives A, "Asha" gives A. */
    fun letterOf(id: String): String =
        nameOf(id).removePrefix("User ").firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"

    /** Back to the built-in users only, for tests. */
    fun reset() = update(Saved(), notify = false)

    private fun update(saved: Saved, notify: Boolean = true) {
        state.value = saved
        list.value = builtIn + saved.added.filterNot { added -> builtIn.any { it.id == added.id } }
        if (notify) onChange?.invoke(this.saved)
    }

    private val PAIRS = mapOf("1001" to "1002", "1002" to "1001", "1003" to "1004", "1004" to "1003")
    private val json = Json { ignoreUnknownKeys = true }
}

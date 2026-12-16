package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The credentials form for the provider's fields: settings always editable, credentials typed only by hand. It holds
 * state only; the controller asks the provider's backend for credentials and [fill]s them in.
 */
internal class SetupForm(private val currentProvider: () -> DemoProvider) {
    private val provider get() = currentProvider()
    private val input = MutableStateFlow(SetupInput())
    val state: StateFlow<SetupInput> = input.asStateFlow()
    private var cleared = false

    /** Starts [id]'s setup from the provider's defaults, with no credentials yet. Returns whether the user changed. */
    fun select(id: String): Boolean {
        if (cleared || id.isBlank()) return false
        val switched = id != input.value.userId
        input.value = SetupInput.of(provider.newSetup(id))
        return switched
    }

    /**
     * Changes one field. A credential changes only when typed by hand. A setting drops made credentials, which belong
     * to the old value. Returns whether the setup now needs new credentials.
     */
    fun edit(key: String, value: String): Boolean {
        if (cleared) return false
        val field = provider.fields.firstOrNull { it.key == key } ?: return false
        val current = input.value
        if (field.kind == SetupField.Kind.CREDENTIAL && !current.manualCredentials) return false
        val changed = current.copy(values = current.values + (key to value))
        val stale = field.kind == SetupField.Kind.SETTING && !current.manualCredentials && current.userId != null
        input.value = if (stale) changed.withoutCredentials() else changed
        return stale
    }

    /** Typing credentials by hand starts from the ones made so far. Turning it off drops them for new ones. */
    fun setManualCredentials(enabled: Boolean) {
        if (cleared) return
        val current = input.value
        input.value = if (enabled) current.copy(manualCredentials = true) else current.copy(manualCredentials = false).withoutCredentials()
    }

    private fun SetupInput.withoutCredentials() = copy(values = values.filterKeys { key ->
        provider.fields.none { it.key == key && it.kind == SetupField.Kind.CREDENTIAL } })

    fun choosePartner(id: String) { if (input.value.userId != null) input.value = input.value.copy(peerId = id) }

    /** Keeps the settings, so the next user starts from them; drops the user and their credentials. */
    fun deselect() {
        val settings = provider.fields.filter { it.kind == SetupField.Kind.SETTING }.map { it.key }.toSet()
        input.value = SetupInput(values = input.value.values.filterKeys { it in settings })
    }
    fun fill(setup: DemoSetup) { if (!cleared) input.value = SetupInput.of(setup) }
    fun clear() { cleared = true; input.value = SetupInput() }
}

/** What the credentials form holds before connecting: a [DemoSetup] whose user may not be chosen yet. */
data class SetupInput(val userId: String? = null, val values: Map<String, String> = emptyMap(), val manualCredentials: Boolean = false,
    val peerId: String? = null) {
    operator fun get(key: String): String = values[key].orEmpty()
    fun setup(): DemoSetup? = userId?.let { DemoSetup(it, peerId ?: DemoUsers.partnerOf(it), values, manualCredentials) }

    companion object {
        fun of(setup: DemoSetup) = SetupInput(setup.userId, setup.values, setup.manualCredentials, setup.peerId)
    }
}

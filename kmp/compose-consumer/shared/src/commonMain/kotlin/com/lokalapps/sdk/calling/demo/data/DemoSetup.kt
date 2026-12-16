package com.lokalapps.sdk.calling.demo.data

/**
 * One user's setup for the selected provider: who they are, who they call ([peerId], their chosen partner, kept
 * through token refreshes), and the provider's own [values] by field key (DemoProvider.fields lists them).
 */
data class DemoSetup(
    val userId: String,
    val peerId: String = DemoUsers.partnerOf(userId),
    val values: Map<String, String> = emptyMap(),
    /** Whether the credentials were entered by hand: they're used as typed, and the demo doesn't make new ones. */
    val manualCredentials: Boolean = false,
) {
    /** A field's value, or empty if it has none. */
    operator fun get(key: String): String = values[key].orEmpty()

    fun with(key: String, value: String) = copy(values = values + (key to value))

    /** What every provider needs: a user, and a partner other than them. The provider checks its own fields. */
    fun problem(): String? = when {
        userId.isBlank() -> "Choose a user."
        peerId.isBlank() || peerId == userId -> "Choose a partner other than yourself."
        else -> null
    }
}

/** One field of a provider's setup, as the credentials screen shows it. */
data class SetupField(
    val key: String,
    val label: String,
    val kind: Kind,
    /** Shown on several lines, for long values such as tokens. */
    val multiline: Boolean = false,
    /** For a credential: the read-only label it's shown with while the demo makes it, or null to hide it then. */
    val generatedLabel: String? = null,
) {
    enum class Kind {
        /** Chosen by the tester, such as Agora's channel. Always editable; changing it makes new credentials. */
        SETTING,
        /** A key or token. The demo makes it, and it's editable only when credentials are entered by hand. */
        CREDENTIAL,
    }
}

internal fun userName(id: String): String = DemoUsers.nameOf(id)

internal fun letterOf(id: String): String = DemoUsers.letterOf(id)

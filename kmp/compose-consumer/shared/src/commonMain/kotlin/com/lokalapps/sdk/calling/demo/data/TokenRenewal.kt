package com.lokalapps.sdk.calling.demo.data

/** How the demo answers when the SDK asks for tokens: to renew them, or for an answered call's audio. */
enum class TokenAnswer(val label: String) {
    /** New tokens, as a real app answers. */
    FRESH("Fresh tokens"),
    /** An empty answer: the app has none to give. */
    NOTHING("No tokens"),
    /** Tokens the provider refuses. */
    INVALID("Invalid token"),
    /** The callback throws. */
    ERROR("Error"),
}

/** The token answer to give, and how long fresh ones last: [lifetimeSeconds] null means as long as the first token. */
data class TokenRenewal(val answer: TokenAnswer = TokenAnswer.FRESH, val lifetimeSeconds: Int? = null)

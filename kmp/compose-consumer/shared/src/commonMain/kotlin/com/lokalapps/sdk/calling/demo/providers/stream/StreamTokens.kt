package com.lokalapps.sdk.calling.demo.providers.stream

import com.lokalapps.sdk.calling.demo.providers.agora.hmacSha256
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/**
 * Signs Stream user tokens with the app's API secret, as a backend does. A token is a JWT, signed with HMAC-SHA256,
 * that names the user and when it expires.
 */
internal class StreamTokens(
    val apiKey: String,
    private val secret: String,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
) {
    var lifetimeSeconds: Int = 3600
        set(value) { require(value in 60..86400); field = value }

    val configurationError: String?
        get() = if (apiKey.isNotBlank() && secret.isNotBlank()) null else "This build has no Stream API key and secret in local.properties."

    fun issue(userId: String, lifetimeSeconds: Int = this.lifetimeSeconds): String {
        require(lifetimeSeconds in 60..86400)
        require(configurationError == null) { requireNotNull(configurationError) }
        require(userId.isNotBlank()) { "Choose a user." }
        // No "issued at": Stream refuses a token issued in its future, and a test phone's clock may run ahead.
        val payload = """{"user_id":${quoted(userId)},"exp":${nowSeconds() + lifetimeSeconds}}"""
        val content = part(HEADER) + "." + part(payload)
        return content + "." + BASE64.encode(hmacSha256(secret.encodeToByteArray(), content.encodeToByteArray()))
    }

    /** The backend's own token, for Stream's server API. It names no user. */
    fun server(): String {
        require(configurationError == null) { requireNotNull(configurationError) }
        val content = part(HEADER) + "." + part("""{"server":true,"exp":${nowSeconds() + 60}}""")
        return content + "." + BASE64.encode(hmacSha256(secret.encodeToByteArray(), content.encodeToByteArray()))
    }

    private fun part(json: String) = BASE64.encode(json.encodeToByteArray())
    private fun quoted(text: String) = kotlinx.serialization.json.JsonPrimitive(text).toString()

    private companion object {
        const val HEADER = """{"alg":"HS256","typ":"JWT"}"""
        val BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    }
}

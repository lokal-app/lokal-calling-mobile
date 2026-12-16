/*
MIT License

Copyright (c) 2023 Agora Community

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/

package com.lokalapps.sdk.calling.demo.providers.agora

// AccessToken2 format adapted from AgoraIO/Tools.

import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.time.Clock

/** A combined RTC and RTM token, and when it expires, in epoch seconds. */
internal data class IssuedToken(val token: String, val expiresAt: Long)

internal interface TokenSource {
    val appId: String
    val configurationError: String? get() = null
    fun issue(userId: String, channel: String = AgoraDemoProvider.DEFAULT_CHANNEL, lifetimeSeconds: Int = this.lifetimeSeconds): IssuedToken
    /** How long new tokens last. Short ones test the SDK's renewal and expiry. */
    var lifetimeSeconds: Int
        get() = 3600
        set(_) {}
}

internal class LocalTokenSource(
    override val appId: String,
    private val certificate: String,
    ttlSeconds: Int = 3600,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val salt: () -> Int = { Random.nextInt(1, 100_000_000) },
) : TokenSource {
    private var ttlSeconds = ttlSeconds.also { require(it in 60..86400) }
    override var lifetimeSeconds: Int
        get() = ttlSeconds
        set(value) { require(value in 60..86400); ttlSeconds = value }

    override val configurationError: String?
        get() = if (appId.isAgoraKey() && certificate.isAgoraKey()) null
        else "This build has no valid Agora App ID and certificate in local.properties."

    override fun issue(userId: String, channel: String, lifetimeSeconds: Int): IssuedToken {
        require(lifetimeSeconds in 60..86400)
        val ttlSeconds = lifetimeSeconds
        require(configurationError == null) { requireNotNull(configurationError) }
        require(userId.isNotBlank()) { "Choose a user." }
        require(channel.isNotBlank() && channel.encodeToByteArray().size <= 64) { "Enter a channel of 1–64 UTF-8 bytes." }
        val issued = nowSeconds()
        require(issued in 1..UInt.MAX_VALUE.toLong())
        val tokenSalt = salt()
        val content = TokenBytes().apply {
            string(appId)
            uint32(issued)
            uint32(ttlSeconds.toLong())
            uint32(tokenSalt.toLong())
            uint16(2)
            uint16(1) // RTC service, with join and audio-publish privileges only.
            uint16(2)
            uint16(1); uint32(ttlSeconds.toLong())
            uint16(2); uint32(ttlSeconds.toLong())
            string(channel); string(userId)
            uint16(2) // RTM service, with login for the same string user ID.
            uint16(1)
            uint16(1); uint32(ttlSeconds.toLong())
            string(userId)
        }.toByteArray()
        // AccessToken2 derives the HMAC key using timestamp and salt as keys, in this order.
        val timestampKey = TokenBytes().apply { uint32(issued) }.toByteArray()
        val saltKey = TokenBytes().apply { uint32(tokenSalt.toLong()) }.toByteArray()
        val signingKey = hmacSha256(saltKey, hmacSha256(timestampKey, certificate.encodeToByteArray()))
        val signature = hmacSha256(signingKey, content)
        val payload = TokenBytes().apply { bytes(signature) }.toByteArray() + content
        val token = "007" + Base64.encode(compressToken(payload))
        return IssuedToken(token, issued + ttlSeconds)
    }
}

private fun String.isAgoraKey(): Boolean = length == 32 && all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }

private class TokenBytes {
    private val buffer = ArrayList<Byte>()
    fun uint16(value: Int) { repeat(2) { buffer.add((value ushr (it * 8)).toByte()) } }
    fun uint32(value: Long) { repeat(4) { buffer.add((value ushr (it * 8)).toByte()) } }
    fun string(value: String) = bytes(value.encodeToByteArray())
    fun bytes(value: ByteArray) { uint16(value.size); buffer.addAll(value.toList()) }
    fun toByteArray(): ByteArray = buffer.toByteArray()
}

internal expect fun hmacSha256(key: ByteArray, content: ByteArray): ByteArray
internal expect fun compressToken(content: ByteArray): ByteArray

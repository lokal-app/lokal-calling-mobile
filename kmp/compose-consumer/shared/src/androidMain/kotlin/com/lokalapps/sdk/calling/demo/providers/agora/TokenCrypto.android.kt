package com.lokalapps.sdk.calling.demo.providers.agora

import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal actual fun hmacSha256(key: ByteArray, content: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(content)

internal actual fun compressToken(content: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
    DeflaterOutputStream(output).use { it.write(content) }
    output.toByteArray()
}

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.lokalapps.sdk.calling.demo.providers.agora

import kotlinx.cinterop.*
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.zlib.*

internal actual fun hmacSha256(key: ByteArray, content: ByteArray): ByteArray {
    val result = ByteArray(32)
    key.usePinned { pinnedKey ->
        content.usePinned { pinnedContent ->
            result.usePinned { pinnedResult ->
                CCHmac(kCCHmacAlgSHA256, pinnedKey.addressOf(0), key.size.convert(),
                    pinnedContent.addressOf(0), content.size.convert(), pinnedResult.addressOf(0))
            }
        }
    }
    return result
}

internal actual fun compressToken(content: ByteArray): ByteArray = memScoped {
    val capacity = compressBound(content.size.convert())
    val size = alloc<uLongfVar>().apply { value = capacity }
    val result = ByteArray(capacity.toInt())
    content.usePinned { input ->
        result.usePinned { output ->
            check(compress2(output.addressOf(0).reinterpret(), size.ptr,
                input.addressOf(0).reinterpret(), content.size.convert(), Z_DEFAULT_COMPRESSION) == Z_OK)
        }
    }
    result.copyOf(size.value.toInt())
}

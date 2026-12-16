package com.lokalapps.sdk.calling.demo.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap

/** Downloads the image at [url], or null if it can't. Each platform's own HTTP and image decoder. */
internal expect suspend fun downloadImage(url: String): ImageBitmap?

/** The image at [url] once it's downloaded; null before, on failure, or with no URL. */
@Composable
internal fun rememberRemoteImage(url: String?): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, url) {
        // The state outlives a change of URL, so the last image is cleared before the next one downloads.
        value = null
        value = url?.let { downloadImage(it) }
    }
    return image
}

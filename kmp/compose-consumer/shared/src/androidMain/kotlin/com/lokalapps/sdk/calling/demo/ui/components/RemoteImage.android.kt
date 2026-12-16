package com.lokalapps.sdk.calling.demo.ui.components

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun downloadImage(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        // With no timeouts, a server that stops answering holds this forever.
        val connection = URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 10_000 }
        connection.getInputStream().use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
    }.getOrNull()
}

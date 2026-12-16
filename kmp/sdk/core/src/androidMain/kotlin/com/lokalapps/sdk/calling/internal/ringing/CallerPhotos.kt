package com.lokalapps.sdk.calling.internal.ringing

import android.graphics.Bitmap
import com.lokalapps.sdk.calling.Caller
import com.lokalapps.sdk.core.images.RemoteImages
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest

/**
 * Caller photos for the call notifications, from the caller's `image_url`, through Core's [RemoteImages]. A download
 * is short and small, so a slow or large photo never holds up the ring: the notification shows it once it's here.
 */
/** Each caller with their photo: at once, with a cached one or none, and again once a new one is loaded. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Caller>.withPhotos(): Flow<Pair<Caller, Bitmap?>> = transformLatest { caller ->
    val url = caller.imageUrl
    val photo = url?.let(CallerPhotos::cached)
    emit(caller to photo)
    if (url != null && photo == null) CallerPhotos.load(url)?.let { emit(caller to it) }
}

internal object CallerPhotos {
    fun cached(url: String): Bitmap? = RemoteImages.cached(url, SIZE)

    /** [url]'s photo, or null if Core refuses the link or the download fails. Core logs why. */
    suspend fun load(url: String): Bitmap? = RemoteImages.load(url, SIZE)

    /** A notification shows the photo small. */
    private const val SIZE = 256
}

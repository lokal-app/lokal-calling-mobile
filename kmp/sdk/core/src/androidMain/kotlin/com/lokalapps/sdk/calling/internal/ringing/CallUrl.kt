package com.lokalapps.sdk.calling.internal.ringing

import android.net.Uri
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.app.HostApp

/** The deep link that opens the app for a call, such as `myapp://call`, from the app's manifest meta-data. */
internal object CallUrl {
    private const val KEY = "com.lokalapps.sdk.calling.CALL_URL"

    /** Null if the app names none, or it isn't a URL like `myapp://call`. Read once: a manifest can't change while the app runs. */
    val value: Uri? by lazy { read(HostApp.manifestValue(KEY)) }

    private fun read(text: String?): Uri? {
        if (text.isNullOrBlank()) return null
        val url = Uri.parse(text)
        // A link without "//", like "myapp:call", can't take a query.
        if (!url.scheme.isNullOrEmpty() && url.isHierarchical) return url
        Log.unexpected("call_url_invalid", mapOf("url" to text)) {
            "The app's call deep link isn't a URL like myapp://call: $text. Opening its launch screen instead."
        }
        return null
    }
}

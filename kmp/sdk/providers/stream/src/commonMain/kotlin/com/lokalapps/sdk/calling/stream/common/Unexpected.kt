package com.lokalapps.sdk.calling.stream.common

import com.lokalapps.sdk.core.logging.Log

/** Core's [Log.unexpected] for Stream's provider: every report also carries `provider` = `stream`. */
internal fun reportUnexpected(event: String, keys: Map<String, String> = emptyMap(), cause: Throwable? = null, message: () -> String) =
    Log.unexpected(event, mapOf("provider" to "stream") + keys, cause, message)

package com.lokalapps.sdk.calling.agora.common

import com.lokalapps.sdk.core.logging.Log

/** Core's [Log.unexpected] for Agora's provider: every report also carries `provider` = `agora`. */
internal fun reportUnexpected(event: String, keys: Map<String, String> = emptyMap(), cause: Throwable? = null, message: () -> String) =
    Log.unexpected(event, mapOf("provider" to "agora") + keys, cause, message)

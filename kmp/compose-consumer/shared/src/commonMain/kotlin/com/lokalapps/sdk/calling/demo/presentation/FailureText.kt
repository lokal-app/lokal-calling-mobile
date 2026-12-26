package com.lokalapps.sdk.calling.demo.presentation

/**
 * What to show when [what] threw [error]: the error's own message. Never its class name: a release build renames
 * classes, so the name would read as letters. The name and the stack trace go to the log.
 */
internal fun failureText(what: String, error: Throwable): String =
    error.message?.takeIf { it.isNotBlank() }?.let { "$what failed: $it" } ?: "$what failed with no message. The log has the details."

package com.lokalapps.sdk.calling.demo.controller

/**
 * How often the SDK asked the app for data: [credential] counts its token requests, [connect] its requests for
 * connect data. [lastCredentialRequest] is the last token request, as indented JSON.
 */
internal data class RequestCounts(val credential: Int = 0, val connect: Int = 0, val lastCredentialRequest: String? = null) {
    /** The SDK asked for tokens with [request]. */
    fun credentialRequested(request: String) = copy(credential = credential + 1, lastCredentialRequest = request)

    /** The SDK asked for connect data. */
    fun connectRequested() = copy(connect = connect + 1)

    /** Both counts in one line, for the State tab's card. */
    val text: String get() = "$credential requests; $connect connect requests."
}

package com.lokalapps.sdk.calling.demo.backend

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataUsingEncoding
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue

@OptIn(kotlinx.cinterop.BetaInteropApi::class)
internal actual suspend fun postJson(url: String, headers: Map<String, String>, body: String): HttpAnswer = suspendCancellableCoroutine { continuation ->
    val address = NSURL.URLWithString(url)
    if (address == null) {
        continuation.resumeWithException(IllegalArgumentException("Not a URL: $url"))
        return@suspendCancellableCoroutine
    }
    val request = NSMutableURLRequest(address)
    request.setHTTPMethod("POST")
    request.setTimeoutInterval(10.0)
    request.setValue("application/json", forHTTPHeaderField = "Content-Type")
    headers.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
    @Suppress("CAST_NEVER_SUCCEEDS")
    request.setHTTPBody((body as NSString).dataUsingEncoding(NSUTF8StringEncoding))
    val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
        if (error != null) return@dataTaskWithRequest continuation.resumeWithException(IllegalStateException(error.localizedDescription))
        val text = data?.let { NSString.create(it, NSUTF8StringEncoding)?.toString() }.orEmpty()
        continuation.resume(HttpAnswer((response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0, text))
    }
    continuation.invokeOnCancellation { task.cancel() }
    task.resume()
}

package com.lokalapps.sdk.calling.demo.backend

/** An HTTP answer: its status and its text. */
internal class HttpAnswer(val status: Int, val body: String)

/** Posts [body] as JSON to [url]. Throws if the server can't be reached. For the jobs a real backend does over HTTP. */
internal expect suspend fun postJson(url: String, headers: Map<String, String>, body: String): HttpAnswer

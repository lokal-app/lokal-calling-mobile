@file:OptIn(ExperimentalStdlibApi::class)
package com.lokalapps.sdk.calling.stream

import com.lokalapps.sdk.calling.stream.call.IosStreamTransport
import com.lokalapps.sdk.calling.stream.call.StreamCallingHandler

import kotlin.native.EagerInitialization

/** References the provider handler only. Stream's client is created at login. */
@Suppress("DEPRECATION", "unused")
@EagerInitialization
private val registration = StreamCallingHandler.register { IosStreamTransport() }

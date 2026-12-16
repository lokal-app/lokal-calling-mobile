@file:OptIn(ExperimentalStdlibApi::class)
package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.agora.call.*

import kotlin.native.EagerInitialization

/** References the provider handler only; native initialization stays lazy. */
@Suppress("DEPRECATION", "unused")
@EagerInitialization
private val registration = AgoraCallingHandler.register { IosAgoraBridge() }

package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.IosIncomingCallAlerts

/**
 * Whether CallKit shows the call with [callId] now. CallKit then owns the audio session, and the provider leaves
 * the session to it. A mobile call, or another app's call, doesn't count. Call it on the main thread.
 */
@CallingProviderApi
public fun callKitShowsCall(callId: String): Boolean = IosIncomingCallAlerts.shows(callId)

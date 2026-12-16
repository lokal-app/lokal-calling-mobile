package com.lokalapps.sdk.calling.agora.call

// Agora registers itself at startup (AgoraEagerRegistration), which creates the public SDK on the real main queue.
internal actual val publicSdkRunsOnTheRealMainQueue = true

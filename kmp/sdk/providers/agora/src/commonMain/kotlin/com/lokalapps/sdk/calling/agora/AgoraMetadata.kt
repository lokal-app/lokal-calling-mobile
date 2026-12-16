package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.ProviderMetadata

/**
 * This module's version and the Agora SDK versions it ships with. The build generates the actual for each
 * platform, in this package (see `generateAgoraMetadata` in build.gradle.kts).
 */
internal expect val agoraMetadata: ProviderMetadata

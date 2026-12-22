package com.lokalapps.sdk.calling.stream

import com.lokalapps.sdk.calling.ProviderMetadata

/**
 * This module's version and the Stream SDK version it is built for. The build generates the actual for each
 * platform, in this package (see `generateStreamMetadata` in build.gradle.kts).
 */
internal expect val streamMetadata: ProviderMetadata

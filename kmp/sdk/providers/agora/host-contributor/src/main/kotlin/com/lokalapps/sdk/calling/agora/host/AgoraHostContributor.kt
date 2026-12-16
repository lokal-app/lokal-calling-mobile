package com.lokalapps.sdk.calling.agora.host

import com.lokalapps.sdk.calling.host.CallingHostContributor
import com.lokalapps.sdk.calling.host.LokalCallingProvider
import com.lokalapps.sdk.core.buildtools.HostContribution
import com.lokalapps.sdk.core.buildtools.CommonMainDependency
import com.lokalapps.sdk.core.buildtools.DependencyVisibility
import com.lokalapps.sdk.core.buildtools.VendorPackage
import java.util.Properties

/** Agora owns its dependency requirements; common build tools generate the umbrella. */
class AgoraHostContributor : CallingHostContributor {
    override val provider = LokalCallingProvider.AGORA
    private val versions = Properties().apply {
        checkNotNull(AgoraHostContributor::class.java.getResourceAsStream("/agora-versions.properties")).use { load(it) }
    }
    override fun contribute(sdkVersion: String): List<HostContribution> = listOf(
        CommonMainDependency("com.lokalapps.sdk.calling:agora:$sdkVersion", DependencyVisibility.API, exportToApple = true),
        // The voice-only build: audio calls need no video. Video would switch back to AgoraRtcEngine_iOS.
        VendorPackage("https://github.com/AgoraIO/AgoraAudio_iOS.git", versions.getProperty("rtc"), "agoraaudio_ios", "RtcBasic"),
        VendorPackage("https://github.com/AgoraIO/AgoraRtm_iOS.git", versions.getProperty("rtm"), "agorartm_ios", "AgoraRTM"),
    )
}

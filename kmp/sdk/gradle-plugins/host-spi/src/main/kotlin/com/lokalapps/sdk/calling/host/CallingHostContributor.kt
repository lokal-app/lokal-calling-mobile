package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.HostContribution
import org.gradle.api.Project

/** A selected calling provider contributes generic host requirements. */
interface CallingHostContributor {
    val provider: LokalCallingProvider
    fun contribute(sdkVersion: String): List<HostContribution>

    /**
     * The same, with the host's [project], for a provider that writes files for the app's build, such as its own
     * Swift source. The plugin calls this one.
     */
    fun contribute(sdkVersion: String, project: Project): List<HostContribution> = contribute(sdkVersion)
}

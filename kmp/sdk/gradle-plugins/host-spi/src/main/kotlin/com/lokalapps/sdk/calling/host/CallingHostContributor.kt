package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.HostContribution

/** A selected calling provider contributes generic host requirements. */
interface CallingHostContributor {
    val provider: LokalCallingProvider
    fun contribute(sdkVersion: String): List<HostContribution>
}

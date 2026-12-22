package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.LokalSdkHostAdapter
import com.lokalapps.sdk.core.buildtools.LokalSdkHostExtension
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import java.util.Properties

/**
 * Calling's hook into Core's host plugin (`com.lokalapps.sdk.core.host`), found by ServiceLoader
 * whenever a host applies that plugin to a module. It nests the `calling { }` block into Core's
 * `lokalSdkHost { }`, so the block exists only for a host that named Calling in its settings, and
 * registers Calling's contributions: `:core` and Core's runtime for every host, plus each selected
 * provider's artifact and iOS requirements, all at this plugin's own version.
 */
class CallingHostAdapter : LokalSdkHostAdapter {

    override fun attach(project: Project, host: LokalSdkHostExtension) {
        val selection = (host as ExtensionAware).extensions.create(CALLING_EXTENSION_NAME, LokalCallingSdkExtension::class.java)
        val versions = versions()
        val contributions = CallingHostContributions(selection, versions.getProperty("version"), versions.getProperty("coreVersion"), project)
        host.register(CONTRIBUTOR_ID) { contributions.contribute() }
    }

    private fun versions(): Properties = Properties().apply {
        checkNotNull(CallingHostAdapter::class.java.getResourceAsStream("/calling-sdk-version.properties")) {
            "calling-sdk-version.properties is missing from the Calling plugin jar"
        }.use { load(it) }
    }

    private companion object {
        /** Qualifies every Calling module in Core's requirement set: `calling/core`, `calling/agora`. */
        const val CONTRIBUTOR_ID = "calling"
    }
}

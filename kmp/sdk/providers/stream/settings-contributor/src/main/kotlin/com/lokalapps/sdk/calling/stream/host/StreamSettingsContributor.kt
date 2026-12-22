package com.lokalapps.sdk.calling.stream.host

import com.lokalapps.sdk.core.buildtools.SdkSettingsContributor
import org.gradle.api.initialization.Settings

/**
 * Adds Stream's Maven repository to the app's build, so the app doesn't name it. Stream publishes its Android SDK
 * there, not on Maven Central.
 *
 * Core's settings plugin finds this class on the settings classpath, where Calling's settings plugin puts it.
 * It runs for every app, because the settings phase can't see which providers the app chose. The repository is
 * limited to Stream's group, so an app without Stream never asks it for anything.
 */
class StreamSettingsContributor : SdkSettingsContributor {

    override fun contribute(settings: Settings) {
        settings.dependencyResolutionManagement.repositories.maven { repository ->
            repository.setUrl(STREAM_MAVEN_URL)
            repository.content { it.includeGroup(STREAM_GROUP) }
        }
    }

    private companion object {
        const val STREAM_MAVEN_URL = "https://stream-io-repo.com"
        const val STREAM_GROUP = "io.getstream"
    }
}

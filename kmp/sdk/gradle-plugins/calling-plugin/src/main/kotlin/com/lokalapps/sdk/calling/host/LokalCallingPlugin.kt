package com.lokalapps.sdk.calling.host

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.initialization.Settings

/**
 * The one plugin a host names for the Lokal Calling SDK, in `settings.gradle.kts`:
 *
 * ```
 * plugins {
 *     id("com.lokalapps.sdk.core.settings") version "<core>"
 *     id("com.lokalapps.sdk.calling.settings") version "<calling>"
 * }
 * ```
 *
 * Naming it there puts this jar on the settings classpath, the parent of every module's build-script
 * classpath, and that is its whole job: Core's host plugin, applied by the host on its shared KMP
 * module, finds [CallingHostAdapter] through [java.util.ServiceLoader], and the adapter nests
 * `lokalSdkHost { calling { providers = … } }` and contributes the selected providers' dependencies
 * and iOS requirements. Calling has nothing to contribute at settings time or to an Android
 * application module, so it ships no settings contributor and no Android adapter; either is one
 * class and one service file away, with no host change.
 *
 * The plugin itself only checks that Core's settings plugin is there too, so a host that forgot it
 * fails here with a readable message.
 */
class LokalCallingPlugin : Plugin<Settings> {

    override fun apply(settings: Settings) {
        settings.gradle.settingsEvaluated {
            if (!settings.pluginManager.hasPlugin(CORE_SETTINGS_PLUGIN)) {
                throw GradleException(
                    "Apply '$CORE_SETTINGS_PLUGIN' in settings.gradle.kts alongside '$PLUGIN_ID': " +
                        "it is what runs every Lokal SDK's settings-phase setup.",
                )
            }
        }
    }

    private companion object {
        const val PLUGIN_ID = "com.lokalapps.sdk.calling.settings"
        const val CORE_SETTINGS_PLUGIN = "com.lokalapps.sdk.core.settings"
    }
}

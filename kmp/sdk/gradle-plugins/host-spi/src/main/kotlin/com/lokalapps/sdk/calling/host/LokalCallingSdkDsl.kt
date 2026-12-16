package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.LokalSdkHostExtension
import org.gradle.api.Action
import org.gradle.api.plugins.ExtensionAware

/** The name of Calling's block inside Core's `lokalSdkHost { }`; `CallingHostAdapter` nests it under this name. */
const val CALLING_EXTENSION_NAME = "calling"

/**
 * Calling's block on Core's host extension, for build scripts that get no generated accessor: a host that applies
 * Core's host plugin by id from its buildscript classpath (the React Native KMP host) writes
 * `the<LokalSdkHostExtension>().calling { providers = … }`. A host that applies Core's plugin in a `plugins { }`
 * block has the generated `lokalSdkHost { calling { } }` accessor and needs neither this nor an import.
 */
fun LokalSdkHostExtension.calling(configure: Action<LokalCallingSdkExtension>) =
    (this as ExtensionAware).extensions.configure(CALLING_EXTENSION_NAME, configure)

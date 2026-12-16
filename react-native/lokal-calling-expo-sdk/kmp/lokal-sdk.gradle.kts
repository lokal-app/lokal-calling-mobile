// Calling's settings for the app's Kotlin project. @lokal-dev/react-native-core pastes this file into that project's
// build script, with the imports moved to the top. Core's host plugin has already found Calling's hook from the
// settings classpath and nested `calling { }` into `lokalSdkHost`; this file fills that block in. The host applies
// Core's plugin by ID, so there is no `lokalSdkHost { calling { } }` shortcut here; Calling's `calling` function does the same.
import com.lokalapps.sdk.calling.host.LokalCallingProvider
import com.lokalapps.sdk.calling.host.calling
import com.lokalapps.sdk.core.buildtools.LokalSdkHostExtension

// app.json's "providers", by code and separated by commas, as Calling's config plugin wrote them.
val providerCodes = providers.gradleProperty("lokalCallingProviders").orNull.orEmpty()
    .split(',').map(String::trim).filter(String::isNotEmpty)
// Gradle compiles build scripts as Kotlin 1.8, so values() rather than entries.
val knownProviders = LokalCallingProvider.values().toList()
val selectedProviders = providerCodes.map { code ->
    knownProviders.find { it.artifactId == code.lowercase() }
        ?: throw GradleException(
            "@lokal-dev/react-native-calling: app.json's providers has '$code'. " +
                "Known providers: ${knownProviders.joinToString { it.artifactId }}.",
        )
}.distinct()

the<LokalSdkHostExtension>().calling {
    providers = selectedProviders
}

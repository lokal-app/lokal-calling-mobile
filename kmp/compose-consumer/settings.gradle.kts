pluginManagement {
    repositories {
        // Calling built on this computer (publishToMavenLocal) comes from Maven Local, for Lokal's groups only.
        // Core and released versions come from Lokal's Maven repository.
        mavenLocal { content { includeGroupByRegex("com\\.lokalapps(\\..*)?") } }
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroupByRegex("com\\.lokalapps(\\..*)?") } }
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
    }
}
plugins {
    // Core's settings plugin runs every Lokal SDK's settings-phase setup; naming Calling here puts its jar
    // on the settings classpath, where Core's plugins find it from any module.
    id("com.lokalapps.sdk.core.settings") version "1.0.0-rc.6"
    id("com.lokalapps.sdk.calling.settings") version "0.1.0-alpha.5"
}
rootProject.name = "LokalCallingSDKDemo"
include(":shared", ":androidApp")

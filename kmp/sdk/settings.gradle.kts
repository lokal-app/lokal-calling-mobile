pluginManagement {
    repositories {
        // Lokal Core's build tools come from Lokal's Maven repository. Maven Local is ahead of it, for Lokal's
        // groups only, so a Core built on this computer is used before the published one.
        mavenLocal { content { includeGroupByRegex("com\\.lokalapps(\\..*)?") } }
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        // Lokal Core's libraries: the same two repositories.
        mavenLocal { content { includeGroupByRegex("com\\.lokalapps(\\..*)?") } }
        maven("https://maven.getlokalapp.com")
        google()
        mavenCentral()
    }
}
rootProject.name = "LokalCallingSDK"
include(
    ":core",
    ":test-kit",
    ":providers:agora",
    ":gradle-plugins:host-spi",
    ":gradle-plugins:calling-plugin",
    ":providers:agora:host-contributor"
)

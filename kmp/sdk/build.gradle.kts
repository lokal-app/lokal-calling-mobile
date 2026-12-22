import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

buildscript {
    repositories {
        mavenLocal { content { includeGroupByRegex("com\\.lokalapps(\\..*)?") } }
        maven("https://maven.getlokalapp.com")
        mavenCentral()
    }
    dependencies { classpath(libs.lokal.sdk.producer.tools) }
}

plugins {
    alias(libs.plugins.lokal.producer)
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
}
allprojects {
    group = "com.lokalapps.sdk.calling"
    version = rootProject.providers.gradleProperty("sdkVersion").get()
}

// One release of Calling as a Maven repository of its own, in a folder: every published module, built and signed,
// laid out as group/artifact/version. `releaseArchive` zips it; .github/workflows/publish-calling.yml attaches that
// file to the release on GitHub, and Lokal's Maven repository takes it from there after checking every signature.
val releaseRepository = layout.buildDirectory.dir("release-repository")

val cleanReleaseRepository = tasks.register<Delete>("cleanReleaseRepository") {
    description = "Empties the folder a release is built into."
    delete(releaseRepository)
}

val publishRelease = tasks.register("publishRelease") {
    group = "publishing"
    description = "Builds every published module into build/release-repository."
    dependsOn(cleanReleaseRepository)
}

tasks.register<Zip>("releaseArchive") {
    group = "publishing"
    description = "Zips the release into build/maven-repository.zip, as Lokal's Maven repository takes it."
    dependsOn(publishRelease)
    from(releaseRepository)
    // A list of one version, which would say this release is the only one. Lokal's repository writes its own.
    exclude("**/maven-metadata.xml*")
    archiveFileName.set("maven-repository.zip")
    destinationDirectory.set(layout.buildDirectory)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// What every published module ships, applied here so new modules inherit it: compiled code and metadata without
// readable Kotlin source archives, klibs that record source paths relative to this project rather than this machine's
// folders, and POMs that name the licence and the repository.
subprojects {
    plugins.withId("org.jetbrains.kotlin.multiplatform") {
        extensions.configure<KotlinMultiplatformExtension> {
            withSourcesJar(publish = false)
            // The SDK's own modules build and test providers, so they may use what core keeps for providers
            // (see CallingProviderApi). An app can't.
            compilerOptions.optIn.add("com.lokalapps.sdk.calling.CallingProviderApi")
            // `call` asks its caller to opt in (see ThrowsInvalidBackendData). Here only tests call it.
            compilerOptions.optIn.add("com.lokalapps.sdk.calling.ThrowsInvalidBackendData")
        }
    }
    tasks.withType<KotlinCompilationTask<*>>().configureEach {
        if (this !is KotlinJvmCompile) compilerOptions.freeCompilerArgs.add("-Xklib-relative-path-base=${rootDir}")
    }
    // The host tests named BackendJsonFixtureTest read these files of the repository, so a change to any of them
    // must run them again.
    tasks.withType<Test>().configureEach {
        inputs.file(rootDir.resolve("../../react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json")).withPathSensitivity(PathSensitivity.NONE)
        inputs.file(rootDir.resolve("docs/backend-contract.md")).withPathSensitivity(PathSensitivity.NONE)
        inputs.file(rootDir.resolve("docs/receiving-calls.md")).withPathSensitivity(PathSensitivity.NONE)
        inputs.file(rootDir.resolve("docs/stream.md")).withPathSensitivity(PathSensitivity.NONE)
    }
    plugins.withId("maven-publish") {
        extensions.configure<PublishingExtension> {
            repositories.maven {
                name = "release"
                url = uri(releaseRepository)
            }
            publications.withType<MavenPublication>().configureEach {
                pom {
                    name.set(project.name)
                    description.set("Lokal Calling SDK: ${project.name}.")
                    url.set("https://github.com/lokal-app/lokal-calling-mobile")
                    licenses {
                        license {
                            name.set("The Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                            distribution.set("repo")
                        }
                    }
                    developers {
                        developer {
                            id.set("lokal")
                            name.set("Lokal")
                            url.set("https://getlokalapp.com")
                        }
                    }
                    scm {
                        url.set("https://github.com/lokal-app/lokal-calling-mobile")
                        connection.set("scm:git:https://github.com/lokal-app/lokal-calling-mobile.git")
                        developerConnection.set("scm:git:ssh://git@github.com/lokal-app/lokal-calling-mobile.git")
                    }
                }
            }
        }
        // Each publication's own task too, or one asked for by name could run first and have its files cleaned away.
        tasks.matching { it.name.endsWith("ToReleaseRepository") }.configureEach { mustRunAfter(cleanReleaseRepository) }
        publishRelease.configure { dependsOn(tasks.matching { it.name == "publishAllPublicationsToReleaseRepository" }) }
        // Signs when a key is given, so publishToMavenLocal and publishRelease work on a computer without one.
        // Lokal's Maven repository refuses an unsigned release. The three properties are the ones the publish
        // workflow sets from the repository's secrets.
        val signingKey = providers.gradleProperty("signingInMemoryKey")
        if (signingKey.isPresent) {
            pluginManager.apply("signing")
            extensions.configure<SigningExtension> {
                useInMemoryPgpKeys(
                    providers.gradleProperty("signingInMemoryKeyId").orNull,
                    signingKey.get(),
                    providers.gradleProperty("signingInMemoryKeyPassword").orNull,
                )
                sign(extensions.getByType<PublishingExtension>().publications)
            }
            // Gradle needs each publish task to come after every signing task of its project, or it stops the build
            // over two tasks that share the same files.
            tasks.withType<AbstractPublishToMaven>().configureEach { mustRunAfter(tasks.withType<Sign>()) }
        }
    }
}

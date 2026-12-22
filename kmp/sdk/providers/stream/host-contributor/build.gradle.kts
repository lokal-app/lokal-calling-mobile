import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
}
kotlin {
    jvmToolchain(17)
    // Published tooling: Kotlin 2.1 metadata and Java 11 classes, like Core's plugins, so any consumer's Gradle reads them.
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        languageVersion.set(KotlinVersion.KOTLIN_2_1)
        apiVersion.set(KotlinVersion.KOTLIN_2_1)
    }
}
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
dependencies {
    implementation(libs.kotlin.stdlib)
    implementation(project(":gradle-plugins:host-spi"))
    compileOnly(gradleApi())
}
// The provider's Swift file travels in this jar. The contributor writes it into the app's build, where the app's
// own Swift package compiles it. So the file always matches the plugin's version.
tasks.processResources {
    val versions = mapOf("videoVersion" to libs.versions.stream.video.ios.get())
    inputs.properties(versions)
    filesMatching("stream-versions.properties") { expand(versions) }
    from(layout.projectDirectory.dir("../ios/LokalStreamShim")) {
        include("*.swift")
        into("lokal-stream-shim")
    }
}
// A provider's build-time contributors use the provider's own group, and are named for what they are.
group = "com.lokalapps.sdk.calling.stream"
publishing {
    publications.create<MavenPublication>("maven") {
        from(components["java"])
        artifactId = "host-contributor"
    }
}

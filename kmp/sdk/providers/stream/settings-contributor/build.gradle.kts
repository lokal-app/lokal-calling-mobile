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
// Nothing of Stream's here: this jar adds Stream's Maven repository, so it must load without it.
dependencies {
    implementation(libs.kotlin.stdlib)
    // The interface Core's settings plugin looks for on the settings classpath.
    implementation(libs.lokal.sdk.settings.spi)
    compileOnly(gradleApi())
}
// A provider's build-time contributors use the provider's own group, and are named for what they are.
group = "com.lokalapps.sdk.calling.stream"
publishing {
    publications.create<MavenPublication>("maven") {
        from(components["java"])
        artifactId = "settings-contributor"
    }
}

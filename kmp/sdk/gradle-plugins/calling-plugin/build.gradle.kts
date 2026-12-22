import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-gradle-plugin`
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

// This jar is named in the host's settings.gradle.kts, so it lives on the settings classpath: Core's SPI jars only,
// never Core's plugin jars. Core's host plugin reads the Kotlin Gradle plugin's classes, which the settings classpath
// cannot see; the host applies Core's plugins on its modules, at Core's version, and they find CallingHostAdapter here.
dependencies {
    implementation(libs.kotlin.stdlib)
    implementation(project(":gradle-plugins:host-spi"))
    // Provider host contributors, run by CallingHostAdapter for the selected providers.
    implementation(project(":providers:agora:host-contributor"))
    implementation(project(":providers:stream:host-contributor"))
    // Settings-phase contributors, which Core's settings plugin finds on the settings classpath.
    implementation(project(":providers:stream:settings-contributor"))
    testImplementation(kotlin("test"))
}

tasks.processResources {
    inputs.property("sdkVersion", project.version.toString())
    inputs.property("coreSdkVersion", libs.versions.lokal.core.sdk.get())
    filesMatching("calling-sdk-version.properties") {
        expand("sdkVersion" to project.version.toString(), "coreSdkVersion" to libs.versions.lokal.core.sdk.get())
    }
}

gradlePlugin {
    plugins.create("lokalCalling") {
        id = "com.lokalapps.sdk.calling.settings"
        implementationClass = "com.lokalapps.sdk.calling.host.LokalCallingPlugin"
    }
}

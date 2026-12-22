import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    `maven-publish`
}

// The vendor pins come from the catalog. The module version is the generated SdkInfo's.
val generateStreamMetadata by tasks.registering {
    val output = layout.buildDirectory.dir("generated/streamMetadata")
    val vendorVersions = mapOf(
        "androidMain" to libs.versions.stream.video.android.get(),
        "iosMain" to libs.versions.stream.video.ios.get(),
    )
    inputs.property("vendorVersions", vendorVersions)
    outputs.dir(output)
    doLast {
        for ((sourceSet, version) in vendorVersions) {
            val file = output.get().file("$sourceSet/com/lokalapps/sdk/calling/stream/StreamMetadata.kt").asFile
            file.parentFile.mkdirs()
            file.writeText("""
                |package com.lokalapps.sdk.calling.stream
                |
                |import com.lokalapps.sdk.calling.ProviderMetadata
                |import com.lokalapps.sdk.calling.metadata.m_providers.m_stream.SdkInfo
                |
                |internal actual val streamMetadata = ProviderMetadata(
                |    moduleVersion = SdkInfo.version,
                |    vendorSdkVersions = mapOf("video" to "$version"),
                |)
            """.trimMargin())
        }
    }
}
kotlin {
    // Every public declaration must say so: nothing becomes SDK API by accident.
    explicitApi()
    val baseline = KotlinVersion.fromVersion(libs.versions.published.kotlin.baseline.get().substringBeforeLast('.'))
    compilerOptions {
        languageVersion.set(baseline)
        apiVersion.set(baseline)
    }
    android {
        namespace = "com.lokalapps.sdk.calling.stream"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        withHostTest {}
    }
    iosArm64()
    iosSimulatorArm64()
    // Kotlin binds the shim's Objective-C header alone. Nothing is linked: the shim's class is found by name
    // when the app runs, so neither this build nor its tests need Stream's iOS SDK.
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("LokalStreamShim") {
            definitionFile.set(layout.projectDirectory.file("src/nativeInterop/cinterop/LokalStreamShim.def"))
            includeDirs(layout.projectDirectory.dir("src/nativeInterop/cinterop"))
        }
    }
    sourceSets {
        matching { it.name in listOf("androidMain", "iosMain") }.configureEach {
            val sourceSetName = name
            kotlin.srcDir(generateStreamMetadata.map {
                layout.buildDirectory.dir("generated/streamMetadata/$sourceSetName").get()
            })
        }
        commonMain.dependencies {
            implementation(kotlin("stdlib", libs.versions.published.kotlin.baseline.get()))
            api(project(":core"))
            implementation(libs.serialization.json)
        }
        // kotlin("test") and Core's test kit (with kotlinx-coroutines-test) come from the producer convention.
        commonTest.dependencies {
            implementation(project(":test-kit"))
        }
        androidMain.dependencies {
            implementation(libs.coroutines.android)
            implementation(libs.androidx.startup)
            implementation(libs.stream.video.android.core)
        }
    }
}
// AGP looks for baseline profiles beside every Android source directory, the generated metadata's too, so Gradle 9
// wants the order between the two tasks declared.
tasks.matching { it.name == "prepareAndroidMainArtProfile" }.configureEach { mustRunAfter(generateStreamMetadata) }

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import com.lokalapps.sdk.core.buildtools.producer.FetchXcFramework
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    `maven-publish`
}
val rtcVersion = libs.versions.agora.rtc.ios.get()
val rtmVersion = libs.versions.agora.rtm.ios.get()
val fetchAgoraRtc by tasks.registering(FetchXcFramework::class) {
    vendorVersion.set(rtcVersion)
    frameworkName.set("AgoraRtcKit.xcframework")
    // Agora's voice-only build, matching the AgoraAudio_iOS package apps get. No checksum pin: the archive only feeds
    // cinterop's headers, the task logs its SHA-256, and the app's SwiftPM verifies the Agora binary it links.
    downloadUrl.set("https://download.agora.io/swiftpm/AgoraAudio_iOS/$rtcVersion/AgoraRtcKit.xcframework.zip")
    outputDirectory.set(layout.buildDirectory.dir("vendorXcFrameworks/rtc/AgoraRtcKit.xcframework"))
}
val fetchAgoraRtm by tasks.registering(FetchXcFramework::class) {
    vendorVersion.set(rtmVersion)
    frameworkName.set("AgoraRtmKit.xcframework")
    downloadUrl.set("https://download.agora.io/rtm2/release/AgoraRtmKit.xcframework_${rtmVersion}_ios.zip")
    outputDirectory.set(layout.buildDirectory.dir("vendorXcFrameworks/rtm/AgoraRtmKit.xcframework"))
}

val interopDefinitions = listOf("AgoraRtcKit" to "nativertc", "AgoraRtmKit" to "nativertm").associate { (module, bindingPackage) ->
    val definition = layout.buildDirectory.file("interop/$module.def")
    val generateDefinition = tasks.register("generate${module}InteropDefinition") {
        inputs.property("module", module)
        inputs.property("bindingPackage", bindingPackage)
        outputs.file(definition)
        doLast {
            definition.get().asFile.apply {
                parentFile.mkdirs()
                writeText("language = Objective-C\nmodules = $module\npackage = com.lokalapps.sdk.calling.agora.$bindingPackage\n")
            }
        }
    }
    tasks.matching { it.name.startsWith("cinterop$module") }.configureEach {
        dependsOn(generateDefinition)
    }
    module to definition
}

// Platform vendor pins come from the same catalog entries used to compile/package the native SDKs.
// The module version is the generated SdkInfo's.
val generateAgoraMetadata by tasks.registering {
    val output = layout.buildDirectory.dir("generated/agoraMetadata")
    val vendorVersions = mapOf(
        "androidMain" to (libs.versions.agora.rtc.android.get() to libs.versions.agora.rtm.android.get()),
        "iosMain" to (rtcVersion to rtmVersion),
    )
    inputs.property("vendorVersions", vendorVersions.mapValues { "${it.value.first}/${it.value.second}" })
    outputs.dir(output)
    doLast {
        for ((sourceSet, versions) in vendorVersions) {
            val file = output.get().file("$sourceSet/com/lokalapps/sdk/calling/agora/AgoraMetadata.kt").asFile
            file.parentFile.mkdirs()
            file.writeText("""
                |package com.lokalapps.sdk.calling.agora
                |
                |import com.lokalapps.sdk.calling.ProviderMetadata
                |import com.lokalapps.sdk.calling.metadata.m_providers.m_agora.SdkInfo
                |
                |internal actual val agoraMetadata = ProviderMetadata(
                |    moduleVersion = SdkInfo.version,
                |    vendorSdkVersions = mapOf("rtc" to "${versions.first}", "rtm" to "${versions.second}"),
                |)
            """.trimMargin())
        }
    }
}
kotlin {
    // Every public declaration must say so: nothing becomes SDK API by accident.
    explicitApi()
    // The public API is kept in api/ and checked by `check` (the producer turns ABI validation on). After a deliberate change,
    // run updateKotlinAbi and review the diff.
    val baseline = KotlinVersion.fromVersion(libs.versions.published.kotlin.baseline.get().substringBeforeLast('.'))
    compilerOptions {
        languageVersion.set(baseline)
        apiVersion.set(baseline)
    }
    android {
        namespace = "com.lokalapps.sdk.calling.agora"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        withHostTest {}
    }
    iosArm64()
    iosSimulatorArm64()
    targets.withType<KotlinNativeTarget>().configureEach {
        val simulator = name.contains("Simulator")
        val rtc = fetchAgoraRtc.flatMap { it.outputDirectory }.get().asFile
        val rtm = fetchAgoraRtm.flatMap { it.outputDirectory }.get().asFile
        val rtcSlice = "${rtc}/${if(simulator) "ios-arm64_x86_64-simulator" else "ios-arm64"}"
        val rtmSlice = "${rtm}/${if(simulator) "ios-arm64_x86_64-simulator" else "ios-arm64_armv7"}"
        compilations.getByName("main").cinterops {
            create("AgoraRtcKit") {
                definitionFile.set(interopDefinitions.getValue("AgoraRtcKit"))
                compilerOpts("-F$rtcSlice")
            }
            create("AgoraRtmKit") {
                definitionFile.set(interopDefinitions.getValue("AgoraRtmKit"))
                compilerOpts("-F$rtmSlice")
            }
        }
        // The tests use fake transports and never touch Agora's classes, so the test binary links Agora weakly:
        // it starts without Agora's frameworks (and the four more Agora's audio framework needs), which apps get
        // from Agora's packages. The published library is unchanged.
        binaries.withType<org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable>().configureEach {
            linkerOpts("-F$rtcSlice", "-F$rtmSlice", "-weak_framework", "AgoraRtcKit", "-weak_framework", "AgoraRtmKit")
        }
    }
    sourceSets {
        matching { it.name in listOf("androidMain", "iosMain") }.configureEach {
            val sourceSetName = name
            kotlin.srcDir(generateAgoraMetadata.map {
                layout.buildDirectory.dir("generated/agoraMetadata/$sourceSetName").get()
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
            implementation(libs.agora.rtc)
            implementation(libs.agora.rtm)
        }
    }
}
// AGP looks for baseline profiles beside every Android source directory, the generated metadata's too, so Gradle 9
// wants the order between the two tasks declared.
tasks.matching { it.name == "prepareAndroidMainArtProfile" }.configureEach { mustRunAfter(generateAgoraMetadata) }

// The framework itself is an input, so switching builds (voice or full) regenerates the bindings.
tasks.matching { it.name.startsWith("cinteropAgoraRtcKit") }.configureEach {
    inputs.dir(fetchAgoraRtc.flatMap { it.outputDirectory })
}
tasks.matching { it.name.startsWith("cinteropAgoraRtmKit") }.configureEach {
    inputs.dir(fetchAgoraRtm.flatMap { it.outputDirectory })
}

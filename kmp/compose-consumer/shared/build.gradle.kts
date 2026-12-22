import java.util.Properties
import com.lokalapps.sdk.calling.host.LokalCallingProvider.AGORA
import com.lokalapps.sdk.calling.host.LokalCallingProvider.STREAM
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.lokal.core.host)
}
val hostFrameworkName = "LokalCallingSDKDemo"
// The host, declared once for every Lokal SDK this module ships (Core's host plugin). The `calling { }`
// block comes from the Calling jar named in settings.gradle.kts: provider selection, and nothing else.
lokalSdkHost {
    calling {
        providers = listOf(AGORA, STREAM)
    }
    ios {
        xcFrameworkName = hostFrameworkName
        xcodeProject = "../iosApp/LokalCalling.xcodeproj"
        infoPlist = "../iosApp/Info.plist"
        minimumVersion = "17.2"
    }
}
kotlin {
    androidTarget { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    val xcf = XCFramework(hostFrameworkName)
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = hostFrameworkName
            isStatic = true
            xcf.add(this)
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(libs.navigation.event)
            implementation(libs.navigation.compose)
            implementation(libs.coroutines.core)
            implementation(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
    }
}
android {
    namespace = "com.lokalapps.sdk.calling.demo.shared"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val generatedAgoraDirectory = layout.buildDirectory.dir("generated/agora/kotlin")
val generateLocalAgoraConfig by tasks.registering {
    // `-PdemoKeysFile=<path>` reads the keys from another file, for example an empty one to check a build without keys.
    val propertiesFile = providers.gradleProperty("demoKeysFile").map { rootProject.layout.projectDirectory.file(it) }
        .getOrElse(rootProject.layout.projectDirectory.file("../../local.properties"))
    inputs.files(propertiesFile)
    outputs.dir(generatedAgoraDirectory)
    doLast {
        // Each provider's keys are optional: a provider without them shows as "not set up" in the app, so testing one
        // provider doesn't need keys for every other. A value that is set but malformed still fails the build.
        val properties = Properties()
        if (propertiesFile.asFile.isFile) propertiesFile.asFile.inputStream().use(properties::load)
        val missing = listOf("AGORA_APP_ID", "AGORA_APP_CERTIFICATE").filter { properties.getProperty(it).isNullOrBlank() }
        if (missing.isNotEmpty()) logger.warn("Agora isn't set up in ${propertiesFile.asFile}: ${missing.joinToString()} missing. The demo builds, and shows Agora as not set up.")
        fun credential(name: String): String {
            val value = properties.getProperty(name, "").trim()
            require(value.isEmpty() || value.matches(Regex("[0-9a-fA-F]{32}"))) {
                "$name in ${propertiesFile.asFile} must contain 32 hexadecimal characters."
            }
            return value
        }
        // Starts empty, so a file left from an older layout can't linger.
        generatedAgoraDirectory.get().asFile.deleteRecursively()
        val destination = generatedAgoraDirectory.get().file("com/lokalapps/sdk/calling/demo/providers/agora/LocalAgoraBuildConfig.kt").asFile
        destination.parentFile.mkdirs()
        destination.writeText("""
            package com.lokalapps.sdk.calling.demo.providers.agora

            internal object LocalAgoraBuildConfig {
                const val appId = "${credential("AGORA_APP_ID")}"
                const val certificate = "${credential("AGORA_APP_CERTIFICATE")}"
            }
        """.trimIndent() + "\n")
        // Stream's keys are optional too. They go into Kotlin text, so only plain characters are taken.
        fun streamKey(name: String): String {
            val value = properties.getProperty(name, "").trim()
            require(value.matches(Regex("[0-9A-Za-z_-]*"))) { "$name in ${propertiesFile.asFile} must hold only letters, digits, - and _." }
            return value
        }
        val stream = generatedAgoraDirectory.get().file("com/lokalapps/sdk/calling/demo/providers/stream/LocalStreamBuildConfig.kt").asFile
        stream.parentFile.mkdirs()
        stream.writeText("""
            package com.lokalapps.sdk.calling.demo.providers.stream

            internal object LocalStreamBuildConfig {
                const val apiKey = "${streamKey("STREAM_API_KEY")}"
                const val secret = "${streamKey("STREAM_API_SECRET")}"
            }
        """.trimIndent() + "\n")
    }
}
kotlin.sourceSets.commonMain { kotlin.srcDir(generatedAgoraDirectory) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateLocalAgoraConfig)
}

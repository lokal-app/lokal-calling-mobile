import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    `maven-publish`
}
kotlin {
    // Every public declaration must say so: nothing becomes SDK API by accident.
    explicitApi()
    // The public API is kept in api/ and checked by `check` (the producer turns ABI validation on). After a deliberate change,
    // run updateKotlinAbi and review the diff.
    // What only provider modules use isn't kept in api/: see CallingProviderApi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation {
        filters { exclude { annotatedWith.add("com.lokalapps.sdk.calling.CallingProviderApi") } }
    }
    val baseline = KotlinVersion.fromVersion(libs.versions.published.kotlin.baseline.get().substringBeforeLast('.'))
    compilerOptions {
        languageVersion.set(baseline)
        apiVersion.set(baseline)
    }
    android {
        namespace = "com.lokalapps.sdk.calling.core"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        // The call notifications' icon, colour and texts, which an app replaces with resources of the same names.
        androidResources { enable = true }
        withHostTest {}
    }
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            implementation(kotlin("stdlib", libs.versions.published.kotlin.baseline.get()))
            api(libs.coroutines.core)
            api(libs.serialization.json)
            // iOS's microphone for Core's Permissions. Core leaves it out so apps without Calling don't contain the
            // microphone's API, which App Store Connect asks every app containing it to describe in its Info.plist.
            implementation(libs.lokal.core.permissions.microphone)
        }
        androidMain.dependencies {
            implementation(libs.coroutines.android)
            implementation(libs.androidx.startup)
            implementation(libs.androidx.lifecycle.process)
            implementation(libs.androidx.core)
            implementation(libs.androidx.media)
            implementation(libs.androidx.core.telecom)
            implementation(libs.androidx.activity)
        }
        // kotlin("test") and Core's test kit (with kotlinx-coroutines-test) come from the producer convention.
        commonTest.dependencies {
            implementation(project(":test-kit"))
        }
    }
}

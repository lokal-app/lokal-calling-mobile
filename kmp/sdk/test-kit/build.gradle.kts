import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// Shared provider contract tests and fakes for every module's commonTest.
// Deliberately not published: it carries kotlin-test as api, which a shipped module must not.
// Fixtures live in commonMain because a dependency's test source set is invisible to consumers.
// Must stay cinterop-free so any module's tests can link it on every target.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}
lokalSdk {
    // Its one test, FakeCallingProviderContractTest, runs the @Test functions it inherits from CallingProviderContract
    // in commonMain, which the producer's text check of src/*Test doesn't see.
    allowNoTests("The fake provider's contract test inherits its @Test functions from CallingProviderContract in commonMain.")
    uncheckedAbi("Not published: only this build's tests link it, so it keeps no api/ dumps.")
}
kotlin {
    val baseline = KotlinVersion.fromVersion(libs.versions.published.kotlin.baseline.get().substringBeforeLast('.'))
    compilerOptions {
        languageVersion.set(baseline)
        apiVersion.set(baseline)
    }
    android {
        namespace = "com.lokalapps.sdk.calling.testkit"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        withHostTest {}
    }
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlin.stdlib)
            api(project(":core"))
            api(libs.lokal.core.test.kit)
            api(kotlin("test"))
            api(libs.coroutines.test)
            api(libs.serialization.json)
        }
        // Main source sets don't get kotlin-test's JUnit flavour automatically.
        androidMain.dependencies { api(kotlin("test-junit")) }
    }
}

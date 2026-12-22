package com.lokalapps.sdk.calling.stream.host

import com.lokalapps.sdk.calling.host.CallingHostContributor
import com.lokalapps.sdk.calling.host.LokalCallingProvider
import com.lokalapps.sdk.core.buildtools.CommonMainDependency
import com.lokalapps.sdk.core.buildtools.DependencyVisibility
import com.lokalapps.sdk.core.buildtools.HostContribution
import com.lokalapps.sdk.core.buildtools.SourceTarget
import com.lokalapps.sdk.core.buildtools.VendorPackage
import org.gradle.api.Project
import java.io.File
import java.util.Properties

/**
 * Stream's module for a host. On iOS it adds Stream's Swift package, and the provider's own Swift file.
 *
 * Stream's iOS SDK is Swift only, which Kotlin can't call. The Swift file reaches Stream for Kotlin, through
 * Objective-C. It ships inside this jar and is compiled by the app's generated Swift package.
 */
class StreamHostContributor : CallingHostContributor {
    override val provider = LokalCallingProvider.STREAM
    private val versions = Properties().apply {
        checkNotNull(StreamHostContributor::class.java.getResourceAsStream("/stream-versions.properties")).use { load(it) }
    }

    private fun shared(sdkVersion: String): List<HostContribution> = listOf(
        CommonMainDependency("com.lokalapps.sdk.calling:stream:$sdkVersion", DependencyVisibility.API, exportToApple = true),
        VendorPackage("https://github.com/GetStream/stream-video-swift.git", versions.getProperty("video"), STREAM_PACKAGE, "StreamVideo"),
    )

    /** Without a project there is nowhere to write the Swift file, so the plugin never calls this one. */
    override fun contribute(sdkVersion: String): List<HostContribution> = shared(sdkVersion)

    override fun contribute(sdkVersion: String, project: Project): List<HostContribution> {
        // In Gradle's own cache folder, not the build folder: this runs while Gradle configures, and a `clean` in the
        // same command would delete the file before the iOS build reads it. One folder for each project.
        val cache = project.gradle.startParameter.projectCacheDir ?: File(project.rootDir, ".gradle")
        val owner = project.path.trim(':').replace(':', '-').ifEmpty { "root" }
        val directory = File(cache, "lokal/spmSources/calling-stream/$owner")
        writeShim(directory)
        return shared(sdkVersion) + SourceTarget(SHIM_TARGET, directory.absolutePath, packages = listOf(STREAM_PACKAGE))
    }

    /** Writes the Swift file from this jar. An unchanged file is left alone, so Xcode doesn't rebuild it. */
    private fun writeShim(directory: File) {
        val source = checkNotNull(StreamHostContributor::class.java.getResourceAsStream("/$SHIM_RESOURCE")) {
            "$SHIM_RESOURCE is missing from Calling's Stream plugin jar"
        }.use { it.readBytes() }
        directory.mkdirs()
        directory.listFiles()?.filter { it.name != SHIM_FILE }?.forEach { it.deleteRecursively() }
        val file = File(directory, SHIM_FILE)
        if (!file.isFile || !file.readBytes().contentEquals(source)) file.writeBytes(source)
    }

    private companion object {
        const val STREAM_PACKAGE = "stream-video-swift"
        const val SHIM_TARGET = "LokalStreamShim"
        const val SHIM_FILE = "StreamBridge.swift"
        const val SHIM_RESOURCE = "lokal-stream-shim/$SHIM_FILE"
    }
}

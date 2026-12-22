package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.ModuleContribution
import org.gradle.api.GradleException
import org.gradle.api.Project
import java.util.ServiceLoader

/** Discovers Calling providers and forwards requirements for selected providers only. */
internal class CallingHostContributions(
    private val selection: LokalCallingSdkExtension,
    private val sdkVersion: String,
    private val coreSdkVersion: String,
    private val project: Project,
) {
    fun contribute(): List<ModuleContribution> {
        val contributors = ServiceLoader.load(
            CallingHostContributor::class.java, CallingHostAdapter::class.java.classLoader,
        ).toList().groupBy { it.provider }
        require(contributors.values.all { it.size == 1 }) { "Duplicate Calling host contributors" }
        return listOf(ModuleContribution("calling/core", CallingCoreContributor().contribute(sdkVersion, coreSdkVersion))) + selection.providers.distinct().map { provider ->
            val contributor = contributors[provider]?.single()
                ?: throw GradleException("No Calling host contributor for '$provider'")
            ModuleContribution("calling/${provider.artifactId}", contributor.contribute(sdkVersion, project))
        }
    }
}

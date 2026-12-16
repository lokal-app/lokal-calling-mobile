package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.metadata.m_core.SdkInfo
import com.lokalapps.sdk.core.logging.Log
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Thread-safe registration and lightweight discovery; native setup remains in each provider. */
@OptIn(ExperimentalAtomicApi::class)
internal class ProviderRegistry {
    private val handlers = AtomicReference<Map<CallingProvider, CallingProviderHandler>>(emptyMap())
    private val unavailableProviders = AtomicReference<Map<CallingProvider, UnavailableProvider>>(emptyMap())

    val registered: Collection<CallingProviderHandler> get() = handlers.load().values

    operator fun get(provider: CallingProvider): CallingProviderHandler? = handlers.load()[provider]

    /**
     * Provider modules register one retained handler instance for the app lifetime.
     * Returns true only for the first registration; a different instance for the same provider is ignored.
     */
    fun register(handler: CallingProviderHandler): Boolean {
        while (true) {
            val registered = handlers.load()
            val existing = registered[handler.provider]
            if (existing != null) {
                if (existing !== handler) Log.unexpected("second_provider_instance", mapOf("provider" to handler.provider.code)) {
                    "Ignoring a second handler instance: provider=${handler.provider.code}"
                }
                return false
            }
            if (handlers.compareAndSet(registered, registered + (handler.provider to handler))) return true
        }
    }

    fun registerUnavailable(
        provider: CallingProvider,
        reasonCode: String,
        reasonMessage: String,
        metadata: ProviderMetadata,
    ) {
        val unavailableProvider = UnavailableProvider(
            provider = provider,
            reasonCode = reasonCode,
            reasonMessage = reasonMessage,
            metadata = metadata,
        )
        updateMap(unavailableProviders) { providers ->
            providers + (provider to unavailableProvider)
        }
    }

    fun status(): ProviderStatusReport {
        val registeredHandlers = handlers.load()
        val unavailableSnapshot = unavailableProviders.load()
        val available = mutableListOf<AvailableProvider>()
        val notReady = mutableListOf<UnavailableProvider>()

        for (handler in registeredHandlers.values) {
            when (val readiness = checkReadiness(handler)) {
                ProviderReadiness.Ready -> available += AvailableProvider(
                    provider = handler.provider,
                    metadata = handler.metadata,
                )
                is ProviderReadiness.NotReady -> notReady += UnavailableProvider(
                    provider = handler.provider,
                    reasonCode = readiness.reasonCode,
                    reasonMessage = readiness.reasonMessage,
                    metadata = handler.metadata,
                )
            }
        }

        // A registered handler takes precedence over an unavailable module entry.
        val unavailableModules = unavailableSnapshot.filterKeys { provider ->
            provider !in registeredHandlers
        }.values

        return ProviderStatusReport(
            callingSdkVersion = SdkInfo.version,
            available = available,
            unavailable = unavailableModules + notReady,
        )
    }

    /** Every registered provider: each is set up with connect data. A module on an unsupported platform registers no handler. */
    fun configurable(): ConfigurableProviders = ConfigurableProviders(
        callingSdkVersion = SdkInfo.version,
        providers = handlers.load().values.sortedBy { it.provider.code }.map { ConfigurableProvider(it.provider, it.metadata) },
    )

    fun unavailableError(provider: CallingProvider): CallingError {
        val unavailableProvider = unavailableProviders.load()[provider]
        if (unavailableProvider == null) {
            return CallingError(
                code = CallingErrorCode.UNSUPPORTED_PROVIDER,
                message = "The selected provider is not registered.",
            )
        }

        return CallingError(
            code = CallingErrorCode.PROVIDER_UNAVAILABLE,
            message = unavailableProvider.reasonMessage,
            providerCode = unavailableProvider.reasonCode,
        )
    }

    fun readinessError(handler: CallingProviderHandler): CallingError? {
        return when (val readiness = checkReadiness(handler)) {
            ProviderReadiness.Ready -> null
            is ProviderReadiness.NotReady -> CallingError(
                code = CallingErrorCode.PROVIDER_UNAVAILABLE,
                message = readiness.reasonMessage,
                providerCode = readiness.reasonCode,
            )
        }
    }

    // A provider readiness failure must become an unavailable result, not leave a call pending.
    private fun checkReadiness(handler: CallingProviderHandler): ProviderReadiness {
        try {
            return handler.readiness()
        } catch (e: Exception) {
            Log.unexpected("provider_readiness_threw", mapOf("provider" to handler.provider.code), e) { "Provider readiness check threw: provider=${handler.provider.code}" }
            return ProviderReadiness.NotReady(
                reasonCode = "readiness_check_failed",
                reasonMessage = "Provider readiness check failed.",
            )
        }
    }

    private fun <K, V> updateMap(
        reference: AtomicReference<Map<K, V>>,
        transform: (Map<K, V>) -> Map<K, V>,
    ) {
        while (true) {
            val current = reference.load()
            val next = transform(current)
            if (reference.compareAndSet(current, next)) return
        }
    }
}

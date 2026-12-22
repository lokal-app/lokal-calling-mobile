package com.lokalapps.sdk.calling

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
public enum class CallingProvider {
    @SerialName("agora") AGORA,
    @SerialName("stream") STREAM;
    @OptIn(ExperimentalSerializationApi::class)
    public val code: String get() = serializer().descriptor.getElementName(ordinal)
    public companion object {
        public fun fromCode(code: String): CallingProvider? = entries.firstOrNull { it.code == code }
    }
}

/** Live snapshot. Omitted modules appear in neither list. Query again after provider-specific setup. */
@Serializable
public data class ProviderStatusReport(
    @SerialName("calling_sdk_version") val callingSdkVersion: String,
    val available: List<AvailableProvider>,
    val unavailable: List<UnavailableProvider>,
) {
    public fun toJson(): String = Json.encodeToString(this)
}

/**
 * The provider modules this app includes that the backend's connect data can set up, whether connected or not.
 * Modules on a platform that can't run them are left out. Send it to your backend when asking for connect data,
 * so it only sends data for these providers.
 */
@Serializable
public data class ConfigurableProviders(
    @SerialName("calling_sdk_version") val callingSdkVersion: String,
    val providers: List<ConfigurableProvider>,
) {
    public fun toJson(): String = Json.encodeToString(this)
}

@Serializable
public data class ConfigurableProvider(val provider: CallingProvider, val metadata: ProviderMetadata)

@Serializable
public data class AvailableProvider(val provider: CallingProvider, val metadata: ProviderMetadata)

@Serializable
public data class UnavailableProvider(
    val provider: CallingProvider,
    @SerialName("reason_code") val reasonCode: String,
    @SerialName("reason_message") val reasonMessage: String,
    val metadata: ProviderMetadata,
)

/** Build metadata for a present provider module, including modules unavailable on this platform. */
@Serializable
public data class ProviderMetadata(
    @SerialName("module_version") val moduleVersion: String,
    /** The vendor SDKs the module is built on, by name, for example Agora's `rtc` and `rtm`. */
    @SerialName("vendor_sdk_versions") val vendorSdkVersions: Map<String, String>,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val extras: Map<String, String> = emptyMap(),
)

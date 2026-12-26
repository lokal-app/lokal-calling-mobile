package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.AvailableProvider
import com.lokalapps.sdk.calling.BackendMessage
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingOptions
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.ConfigurableProvider
import com.lokalapps.sdk.calling.ConfigurableProviders
import com.lokalapps.sdk.calling.ConnectResult
import com.lokalapps.sdk.calling.ProviderConnection
import com.lokalapps.sdk.calling.ProviderMetadata
import com.lokalapps.sdk.calling.ProviderOutcome
import com.lokalapps.sdk.calling.ProviderStatusReport
import com.lokalapps.sdk.calling.UnavailableProvider
import com.lokalapps.sdk.core.reactnative.json.toBridgeMap
import expo.modules.kotlin.records.Field
import expo.modules.kotlin.records.Record
import expo.modules.kotlin.types.ValueOrUndefined

// The SDK's types as JS sees them: camelCase records, enums as their case names, and sealed types tagged by `type`.

internal class ProviderMetadataRecord : Record {
    @Field var moduleVersion: String = ""
    @Field var vendorSdkVersions: Map<String, String> = emptyMap()
    @Field var extras: Map<String, String> = emptyMap()
}

internal class AvailableProviderRecord : Record {
    @Field var provider: String = ""
    @Field var metadata: ProviderMetadataRecord = ProviderMetadataRecord()
}

internal class UnavailableProviderRecord : Record {
    @Field var provider: String = ""
    @Field var reasonCode: String = ""
    @Field var reasonMessage: String = ""
    @Field var metadata: ProviderMetadataRecord = ProviderMetadataRecord()
}

internal class ProviderStatusReportRecord : Record {
    @Field var callingSdkVersion: String = ""
    @Field var available: List<AvailableProviderRecord> = emptyList()
    @Field var unavailable: List<UnavailableProviderRecord> = emptyList()
}

internal class ConfigurableProviderRecord : Record {
    @Field var provider: String = ""
    @Field var metadata: ProviderMetadataRecord = ProviderMetadataRecord()
}

internal class ConfigurableProvidersRecord : Record {
    @Field var callingSdkVersion: String = ""
    @Field var providers: List<ConfigurableProviderRecord> = emptyList()
}

internal class CallingErrorRecord : Record {
    @Field var code: String = ""
    @Field var message: String = ""
    @Field var providerCode: String? = null
}

internal class ProviderOutcomeRecord : Record {
    @Field var type: String = ""
    @Field var error: CallingErrorRecord? = null
}

internal class ConnectResultRecord : Record {
    @Field var type: String = ""
    @Field var error: CallingErrorRecord? = null
    @Field var providers: Map<String, ProviderOutcomeRecord>? = null
    @Field var unknownProviders: List<String>? = null
}

internal class CommandResultRecord : Record {
    @Field var type: String = ""
    @Field var error: CallingErrorRecord? = null
}

internal class ProviderConnectionRecord : Record {
    @Field var state: String = ""
    @Field var error: CallingErrorRecord? = null
}

internal class ConnectionsChangeRecord : Record {
    @Field var connections: Map<String, ProviderConnectionRecord> = emptyMap()
}

internal fun ProviderMetadata.toBridgeRecord() = ProviderMetadataRecord().also { record ->
    record.moduleVersion = moduleVersion
    record.vendorSdkVersions = vendorSdkVersions
    record.extras = extras
}

internal fun AvailableProvider.toBridgeRecord() = AvailableProviderRecord().also { record ->
    record.provider = provider.code
    record.metadata = metadata.toBridgeRecord()
}

internal fun UnavailableProvider.toBridgeRecord() = UnavailableProviderRecord().also { record ->
    record.provider = provider.code
    record.reasonCode = reasonCode
    record.reasonMessage = reasonMessage
    record.metadata = metadata.toBridgeRecord()
}

internal fun ProviderStatusReport.toBridgeRecord() = ProviderStatusReportRecord().also { record ->
    record.callingSdkVersion = callingSdkVersion
    record.available = available.map(AvailableProvider::toBridgeRecord)
    record.unavailable = unavailable.map(UnavailableProvider::toBridgeRecord)
}

internal fun ConfigurableProvider.toBridgeRecord() = ConfigurableProviderRecord().also { record ->
    record.provider = provider.code
    record.metadata = metadata.toBridgeRecord()
}

internal fun ConfigurableProviders.toBridgeRecord() = ConfigurableProvidersRecord().also { record ->
    record.callingSdkVersion = callingSdkVersion
    record.providers = providers.map(ConfigurableProvider::toBridgeRecord)
}

internal class BackendMessageRecord : Record {
    @Field var provider: String = ""
    @Field var body: Map<String, Any?> = emptyMap()
}

/** One SDK value as the JSON text the SDK wrote. Null when there is none, as with no call in progress. */
internal class JsonTextRecord : Record {
    @Field var json: String? = null
}

internal fun BackendMessage.toBridgeRecord() = BackendMessageRecord().also { record ->
    record.provider = provider.code
    record.body = body.toBridgeMap()
}

internal fun CallingError.toBridgeRecord() = CallingErrorRecord().also { record ->
    record.code = code.name
    record.message = message
    record.providerCode = providerCode
}

internal fun ProviderOutcome.toBridgeRecord() = ProviderOutcomeRecord().also { record ->
    when (this) {
        ProviderOutcome.Online -> record.type = "online"
        ProviderOutcome.Offline -> record.type = "offline"
        ProviderOutcome.AfterCall -> record.type = "after_call"
        is ProviderOutcome.Failed -> {
            record.type = "failed"
            record.error = error.toBridgeRecord()
        }
    }
}

internal fun ConnectResult.toBridgeRecord() = ConnectResultRecord().also { record ->
    when (this) {
        is ConnectResult.NoData -> {
            record.type = "no_data"
            record.error = error.toBridgeRecord()
        }
        is ConnectResult.Applied -> {
            record.type = "applied"
            record.providers = providers.entries.associate { (provider, outcome) -> provider.code to outcome.toBridgeRecord() }
            record.unknownProviders = unknownProviders
        }
    }
}

internal fun CommandResult.toBridgeRecord() = CommandResultRecord().also { record ->
    when (this) {
        CommandResult.Accepted -> record.type = "accepted"
        is CommandResult.Rejected -> {
            record.type = "rejected"
            record.error = error.toBridgeRecord()
        }
    }
}

internal fun ProviderConnection.toBridgeRecord() = ProviderConnectionRecord().also { record ->
    record.state = state.name
    record.error = error?.toBridgeRecord()
}

internal fun Map<CallingProvider, ProviderConnection>.toBridgeRecords(): Map<String, ProviderConnectionRecord> =
    entries.associate { (provider, connection) -> provider.code to connection.toBridgeRecord() }

internal class CallingOptionsRecord : Record {
    @Field var startOnSpeaker: Boolean = false
    @Field var foregroundRingingEnabled: Boolean = true
    @Field var ringtone: String? = null
    @Field var endCallWhenAppClosed: Boolean = false
    @Field var showHangUpInNotification: Boolean = true
    @Field var callKitIconName: String? = null
    @Field var showCallsInRecents: Boolean = false
}

internal fun CallingOptions.toBridgeRecord() = CallingOptionsRecord().also { record ->
    record.startOnSpeaker = startOnSpeaker
    record.foregroundRingingEnabled = foregroundRingingEnabled
    record.ringtone = ringtone
    record.endCallWhenAppClosed = endCallWhenAppClosed
    record.showHangUpInNotification = showHangUpInNotification
    record.callKitIconName = callKitIconName
    record.showCallsInRecents = showCallsInRecents
}

/** JS's `configure`: only the keys JS sent are set; the SDK keeps the rest. `ringtone: null` is the phone's ringtone. */
internal class OptionsChangesRecord : Record {
    @Field var startOnSpeaker: ValueOrUndefined<Boolean> = notSent()
    @Field var foregroundRingingEnabled: ValueOrUndefined<Boolean> = notSent()
    @Field var ringtone: ValueOrUndefined<String?> = notSent()
    @Field var endCallWhenAppClosed: ValueOrUndefined<Boolean> = notSent()
    @Field var showHangUpInNotification: ValueOrUndefined<Boolean> = notSent()
    @Field var callKitIconName: ValueOrUndefined<String?> = notSent()
    @Field var showCallsInRecents: ValueOrUndefined<Boolean> = notSent()

    fun apply() {
        val sent = this
        LokalCallingSdk.configure {
            sent.startOnSpeaker.ifSent { startOnSpeaker = it }
            sent.foregroundRingingEnabled.ifSent { foregroundRingingEnabled = it }
            sent.ringtone.ifSent { ringtone = it }
            sent.endCallWhenAppClosed.ifSent { endCallWhenAppClosed = it }
            sent.showHangUpInNotification.ifSent { showHangUpInNotification = it }
            sent.callKitIconName.ifSent { callKitIconName = it }
            sent.showCallsInRecents.ifSent { showCallsInRecents = it }
        }
    }
}

/** "JS didn't send this key", typed for its field. Expo SDK 54's ValueOrUndefined has no typed way to make one. */
@Suppress("UNCHECKED_CAST")
private fun <T> notSent(): ValueOrUndefined<T> = ValueOrUndefined.Undefined as ValueOrUndefined<T>

private inline fun <T> ValueOrUndefined<T>.ifSent(set: (T) -> Unit) {
    if (this is ValueOrUndefined.Value) set(value)
}

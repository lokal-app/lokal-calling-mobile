package com.lokalapps.sdk.calling.host

/**
 * Backs the `calling { }` block inside Core's `lokalSdkHost { }`: provider selection only. `CallingHostAdapter`
 * nests it there when Core's host plugin is applied, so it exists only for a host that named
 * `com.lokalapps.sdk.calling.settings` in its settings. iOS host configuration belongs to `lokalSdkHost { ios { } }`.
 */
open class LokalCallingSdkExtension {
    var providers: List<LokalCallingProvider> = emptyList()
}

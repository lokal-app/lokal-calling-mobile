package com.lokalapps.sdk.calling.testkit

import kotlinx.coroutines.test.TestScope

/** The reference fake must pass the same contract as real providers. */
class FakeCallingProviderContractTest : CallingProviderContract() {
    override fun TestScope.createDriver(): ProviderTestDriver = FakeProviderDriver(FakeCallingProvider(backgroundScope, connected = false))
}

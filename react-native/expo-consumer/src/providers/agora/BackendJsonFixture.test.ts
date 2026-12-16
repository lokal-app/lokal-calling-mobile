import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';

import type { ConfigurableProvidersJson, ProviderStatusReportJson } from '@lokal-dev/react-native-calling';

import { tokenCallId, tokenItems } from './TokenRequests.ts';

// The shared fixture of the JSON a backend exchanges with the SDK. The Kotlin SDK's BackendJsonFixtureTest checks the
// SDK produces and reads it; this checks the test app's token code, which stands in for a backend, reads the request.
const fixtureFile = path.resolve(import.meta.dirname, '../../../../lokal-calling-expo-sdk/test-fixtures/backend-json.json');
const fixture = JSON.parse(fs.readFileSync(fixtureFile, 'utf8'));

test("the test app's token code reads the fixture's credential request", () => {
  const request = fixture.backend_receives.credential_request;
  assert.equal(request.provider, 'agora');
  assert.deepEqual(tokenItems(request.data).map((item) => item.scope), ['signaling', 'media']);
  assert.equal(tokenCallId(request.data), 'call-1');
});

// The package's …Json types are written by hand, so they are held to the fixture here: the compiler checks each
// sample against its type, and the test checks the sample is the fixture. A key Kotlin renames fails one of the two.
test("the package's types for the backend's JSON have the fixture's keys", () => {
  const versions = { rtc: '1.2.3', rtm: '4.5.6' };
  const providers: ConfigurableProvidersJson = {
    calling_sdk_version: '9.9.9',
    providers: [{ provider: 'agora', metadata: { module_version: '9.9.9', vendor_sdk_versions: versions } }],
  };
  const status: ProviderStatusReportJson = {
    calling_sdk_version: '9.9.9',
    available: [{ provider: 'agora', metadata: { module_version: '9.9.9', vendor_sdk_versions: versions, extras: { region: 'demo' } } }],
    unavailable: [{
      provider: 'agora', reason_code: 'not_connected', reason_message: "Agora isn't connected.",
      metadata: { module_version: '9.9.9', vendor_sdk_versions: versions },
    }],
  };
  assert.deepEqual(providers, fixture.backend_receives.configurable_providers);
  assert.deepEqual(status, fixture.backend_receives.provider_status);
});

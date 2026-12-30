import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';

import {
  streamCallData, streamConnectProvider, streamCredentials, streamRingPushData, streamTokenAnswer, streamTokenUser,
} from './StreamDocuments.ts';

// The `stream` section of the shared fixture of the JSON a backend exchanges with the SDK. The Kotlin SDK's Stream
// BackendJsonFixtureTest checks the SDK produces and reads it. This checks the test app, which stands in for a
// backend: it reads what the SDK sends, and what it builds is what the fixture says a backend sends.
const fixtureFile = path.resolve(import.meta.dirname, '../../../../lokal-calling-expo-sdk/test-fixtures/backend-json.json');
const fixture = JSON.parse(fs.readFileSync(fixtureFile, 'utf8')).stream;

test("the test app's token code reads the fixture's Stream credential request", () => {
  const request = fixture.backend_receives.credential_request;
  assert.equal(request.provider, 'stream');
  assert.equal(streamTokenUser(request.data), '1001');
  // Agora's user ID is a number. Stream's is text, and a number isn't read as one.
  assert.equal(streamTokenUser({ user_id: 1001 }), undefined);
});

test("the test app's Stream connect data is the fixture's", () => {
  const expected = fixture.backend_sends.connect_provider;
  const data = expected.provider_data;
  assert.deepEqual(streamConnectProvider({ apiKey: data.api_key, userId: data.user_id, userToken: data.user_token, serverId: data.server_id, joinWhileRinging: data.join_while_ringing }), expected);
  assert.deepEqual(streamCredentials(data), { apiKey: data.api_key, userToken: data.user_token });
  // `server_id` and `join_while_ringing` are optional: without one, the key is left out.
  assert.deepEqual(Object.keys(streamConnectProvider({ apiKey: 'k', userId: '1001', userToken: 't' }).provider_data),
    ['api_key', 'user_id', 'user_token']);
});

test("the test app's Stream call and ring push data are the fixture's", () => {
  const call = fixture.backend_sends.call_data;
  assert.equal(call.provider, 'stream');
  const callData = streamCallData(call.provider_data.peer_id, call.provider_data.stream_call_type);
  assert.deepEqual(callData, call.provider_data);
  const push = fixture.backend_sends.ring_push;
  assert.equal(push.provider, 'stream');
  assert.deepEqual(streamRingPushData(callData), push.provider_data);
});

test("the test app's Stream token answer is the fixture's", () => {
  const answer = fixture.backend_sends.credential_answer;
  assert.deepEqual(streamTokenAnswer(answer.user_token), answer);
});

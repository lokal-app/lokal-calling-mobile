import assert from 'node:assert/strict';
import test from 'node:test';
import { listedProviders, withBadTokens, withBadTokensFor, withProviders } from './ConnectDocuments.ts';

const agora = { provider: 'agora', provider_data: { app_id: 'made-up-app', rtm_token: 'login' } };
const stream = { provider: 'stream', provider_data: { api_key: 'made-up-key', user_token: 'login' } };

test('another provider is added, and one the document lists is left as written', () => {
  const document = { settings: {}, providers: [agora] };
  const both = withProviders(document, [stream, { provider: 'agora', provider_data: { rtm_token: 'other' } }]);
  assert.deepEqual(listedProviders(both), ['agora', 'stream']);
  assert.deepEqual(both.providers, [agora, stream]);
  assert.equal(withProviders(document, []), document);
  assert.deepEqual(withProviders({}, [stream]).providers, [stream]);
});

test('a refused token replaces only the tokens the data carries, for the one provider', () => {
  assert.deepEqual(withBadTokens({ rtm_token: 'login', user_id: 1001 }, { rtm_token: 'invalid', rtc_token: 'invalid' }), { rtm_token: 'invalid', user_id: 1001 });
  const spoiled = withBadTokensFor({ providers: [agora, stream] }, 'stream', { user_token: 'invalid' });
  assert.deepEqual(spoiled.providers, [agora, { provider: 'stream', provider_data: { api_key: 'made-up-key', user_token: 'invalid' } }]);
  assert.deepEqual(withBadTokensFor({ settings: {} }, 'stream', { user_token: 'invalid' }), { settings: {} });
});

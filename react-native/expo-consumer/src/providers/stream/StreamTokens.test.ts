import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { test } from 'node:test';

import { issueStreamServerToken, issueStreamToken, streamConfigurationError } from './StreamTokens.ts';

// Made-up keys.
const KEYS = { apiKey: 'made-up-api-key', secret: 'made-up-secret' };

test('a token is a JWT that names the user and when it expires, signed with the secret', () => {
  const token = issueStreamToken({ ...KEYS, userId: '1001', lifetimeSeconds: 300, nowSeconds: 1_700_000_000 });
  const [header, payload, signature, ...rest] = token.split('.');
  assert.deepEqual(rest, []);
  assert.doesNotMatch(token, /[+/=]/);
  assert.deepEqual(JSON.parse(Buffer.from(header, 'base64url').toString()), { alg: 'HS256', typ: 'JWT' });
  // No "iat": Stream refuses a token issued in its future.
  assert.deepEqual(JSON.parse(Buffer.from(payload, 'base64url').toString()), { user_id: '1001', exp: 1_700_000_300 });
  assert.equal(signature, createHmac('sha256', KEYS.secret).update(`${header}.${payload}`).digest('base64url'));
});

test('a user ID is written as JSON text, whatever it holds', () => {
  const token = issueStreamToken({ ...KEYS, userId: 'a"b\\c', nowSeconds: 1_700_000_000 });
  assert.equal(JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString()).user_id, 'a"b\\c');
});

test('each user, secret and issue time gets its own token', () => {
  const first = issueStreamToken({ ...KEYS, userId: '1001', nowSeconds: 1_700_000_000 });
  assert.notEqual(issueStreamToken({ ...KEYS, userId: '1002', nowSeconds: 1_700_000_000 }), first);
  assert.notEqual(issueStreamToken({ ...KEYS, secret: 'another-secret', userId: '1001', nowSeconds: 1_700_000_000 }), first);
  assert.notEqual(issueStreamToken({ ...KEYS, userId: '1001', nowSeconds: 1_700_000_001 }), first);
});

test('missing keys, blank users and bad lifetimes are refused', () => {
  assert.equal(streamConfigurationError(KEYS), null);
  assert.match(streamConfigurationError({ apiKey: 'made-up-api-key', secret: ' ' }) ?? '', /local\.properties/);
  assert.throws(() => issueStreamToken({ apiKey: '', secret: '', userId: '1001' }), /local\.properties/);
  assert.throws(() => issueStreamToken({ ...KEYS, userId: ' ' }), /Choose a user/);
  assert.throws(() => issueStreamToken({ ...KEYS, userId: '1001', lifetimeSeconds: 59 }), /60 to 86400/);
});

test('token signing does not need Node globals or a network request', () => {
  const savedBuffer = globalThis.Buffer;
  const savedFetch = globalThis.fetch;
  try {
    globalThis.Buffer = undefined as unknown as typeof Buffer;
    globalThis.fetch = (() => { throw new Error('Unexpected HTTP request'); }) as typeof fetch;
    assert.equal(issueStreamToken({ ...KEYS, userId: '1001' }).split('.').length, 3);
  } finally { globalThis.Buffer = savedBuffer; globalThis.fetch = savedFetch; }
});

test("the backend's own token names no user and lasts a minute", () => {
  const token = issueStreamServerToken({ ...KEYS, nowSeconds: 1_700_000_000 });
  const [header, payload, signature] = token.split('.');
  assert.deepEqual(JSON.parse(Buffer.from(payload, 'base64url').toString()), { server: true, exp: 1_700_000_060 });
  assert.equal(signature, createHmac('sha256', KEYS.secret).update(`${header}.${payload}`).digest('base64url'));
  assert.throws(() => issueStreamServerToken({ apiKey: '', secret: '' }), /no Stream API key/);
});

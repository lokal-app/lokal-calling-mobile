import assert from 'node:assert/strict';
import { test } from 'node:test';

import { inflateSync } from 'node:zlib';
import { issueToken } from './LocalTokenSource.ts';

const KEYS = { appId: 'a'.repeat(32), certificate: 'b'.repeat(32) };

test('the token matches the one Agora\'s official builder makes', () => {
  // The same fixed, non-secret inputs as the CMP demo's LocalTokenSourceTest.
  const issued = issueToken({ ...KEYS, userId: '1001', channel: 'cmp-audio-poc', nowSeconds: 1_700_000_000, salt: 12345 });
  assert.equal(issued.expiresAt, 1_700_003_600);
  assert.equal(
    inflateSync(Buffer.from(issued.token.slice(3), 'base64')).toString('hex'),
    inflateSync(Buffer.from('eJxTYLgx/fdbt/Ol4WIXFgUx+z+3i+7KPBitU3zCYEL8MdOpzHsVGBIJAIaPwakCfAwMlgYMDEwMjGAM4jOBSV6G5NwC3cTSlMx83YL8ZBYGQwMDQ5ASiCIIHwCgmSVH', 'base64')).toString('hex'),
  );
});

test('each user, channel and issue time gets its own token', () => {
  const first = issueToken({ ...KEYS, userId: '1001', nowSeconds: 1_700_000_000, salt: 12345 });
  for (const other of [
    { userId: '1002', nowSeconds: 1_700_000_000 },
    { userId: '1001', channel: 'other-channel', nowSeconds: 1_700_000_000 },
    { userId: '1001', nowSeconds: 1_700_003_600 },
  ]) {
    assert.notEqual(issueToken({ ...KEYS, ...other, salt: 12345 }).token, first.token);
  }
});

test('missing keys, blank users and bad lifetimes are refused', () => {
  assert.throws(() => issueToken({ appId: '', certificate: '', userId: '1001' }), /local\.properties/);
  assert.throws(() => issueToken({ ...KEYS, userId: ' ' }), /Choose a user/);
  assert.throws(() => issueToken({ ...KEYS, userId: '1001', lifetimeSeconds: 59 }), /60 to 86400/);
});

test('token generation does not need Node globals or a network request', () => {
  const savedBuffer = globalThis.Buffer;
  const savedFetch = globalThis.fetch;
  try {
    globalThis.Buffer = undefined as unknown as typeof Buffer;
    globalThis.fetch = (() => { throw new Error('Unexpected HTTP request'); }) as typeof fetch;
    assert.match(issueToken({ ...KEYS, userId: '1001', channel: 'rn-call', salt: 12345 }).token, /^007/);
  } finally { globalThis.Buffer = savedBuffer; globalThis.fetch = savedFetch; }
});

import { hmac } from '@noble/hashes/hmac.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { fromByteArray } from 'base64-js';
import { strToU8 } from 'fflate';

// Signs Stream user tokens with the app's API secret, as a backend does. A token is a JWT, signed with HMAC-SHA256,
// that names the user and when it expires. The same as the CMP demo's StreamTokens.kt.

export type StreamKeys = { apiKey: string; secret: string };

export type StreamTokenOptions = StreamKeys & {
  userId: string;
  lifetimeSeconds?: number;
  nowSeconds?: number;
};

const HEADER = '{"alg":"HS256","typ":"JWT"}';

/** Why these keys can't sign a token, or null if they can. */
export function streamConfigurationError(keys: StreamKeys): string | null {
  return keys.apiKey.trim() && keys.secret.trim() ? null : 'This build has no Stream API key and secret in local.properties.';
}

/** A login token for `userId`. */
export function issueStreamToken({ apiKey, secret, userId, lifetimeSeconds = 3600, nowSeconds = Math.floor(Date.now() / 1000) }: StreamTokenOptions): string {
  const problem = streamConfigurationError({ apiKey, secret });
  if (problem) throw new Error(problem);
  if (!Number.isInteger(lifetimeSeconds) || lifetimeSeconds < 60 || lifetimeSeconds > 86400) throw new Error('A token lasts 60 to 86400 seconds.');
  if (!userId.trim()) throw new Error('Choose a user.');
  // No "issued at": Stream refuses a token issued in its future, and a test phone's clock may run ahead.
  return sign(`{"user_id":${JSON.stringify(userId)},"exp":${nowSeconds + lifetimeSeconds}}`, secret);
}

/** The backend's own token, for Stream's server API. It names no user, and lasts a minute. */
export function issueStreamServerToken({ apiKey, secret, nowSeconds = Math.floor(Date.now() / 1000) }: StreamKeys & { nowSeconds?: number }): string {
  const problem = streamConfigurationError({ apiKey, secret });
  if (problem) throw new Error(problem);
  return sign(`{"server":true,"exp":${nowSeconds + 60}}`, secret);
}

function sign(payload: string, secret: string): string {
  const content = `${base64Url(strToU8(HEADER))}.${base64Url(strToU8(payload))}`;
  return `${content}.${base64Url(hmac(sha256, strToU8(secret), strToU8(content)))}`;
}

/** Base64 as a JWT writes it: URL-safe, with no padding. */
function base64Url(bytes: Uint8Array): string {
  return fromByteArray(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

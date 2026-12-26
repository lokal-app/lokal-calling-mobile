/*
MIT License

Copyright (c) 2023 Agora Community

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/

// AccessToken2 format adapted from AgoraIO/Tools, as the CMP demo's LocalTokenSource.kt does.

import { hmac } from '@noble/hashes/hmac.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { concatBytes } from '@noble/hashes/utils.js';
import { fromByteArray } from 'base64-js';
import { strToU8, zlibSync } from 'fflate';

/** The RTC channel the credentials screen starts with. Left as it is, each call gets a room of its own. */
export const DEFAULT_CHANNEL = 'rn-audio-demo';

/** A combined RTC and RTM token, and when it expires, in epoch seconds. */
export type IssuedToken = { token: string; expiresAt: number };

export type TokenOptions = {
  appId: string;
  certificate: string;
  userId: string;
  channel?: string;
  lifetimeSeconds?: number;
  nowSeconds?: number;
  salt?: number;
};

/** One token for both Signaling (RTM, login as `userId`) and audio (RTC, join `channel` and publish audio). */
export function issueToken({
  appId,
  certificate,
  userId,
  channel = DEFAULT_CHANNEL,
  lifetimeSeconds = 3600,
  nowSeconds = Math.floor(Date.now() / 1000),
  salt = Math.floor(Math.random() * 99_999_999) + 1,
}: TokenOptions): IssuedToken {
  if (!isAgoraKey(appId) || !isAgoraKey(certificate)) {
    throw new Error('No valid Agora App ID and certificate in local.properties.');
  }
  if (!Number.isInteger(lifetimeSeconds) || lifetimeSeconds < 60 || lifetimeSeconds > 86400) throw new Error('A token lasts 60 to 86400 seconds.');
  if (!userId.trim()) throw new Error('Choose a user.');
  if (!channel.trim() || strToU8(channel).length > 64) throw new Error('Enter a channel of 1–64 UTF-8 bytes.');

  for (const value of [nowSeconds, salt]) {
    if (!Number.isInteger(value) || value < 0 || value > 0xffff_ffff) throw new Error('Token timestamp and salt must fit uint32.');
  }
  const content = new TokenBytes()
    .string(appId)
    .uint32(nowSeconds)
    .uint32(lifetimeSeconds)
    .uint32(salt)
    .uint16(2)
    .uint16(1) // RTC service, with join and audio-publish privileges only.
    .uint16(2)
    .uint16(1)
    .uint32(lifetimeSeconds)
    .uint16(2)
    .uint32(lifetimeSeconds)
    .string(channel)
    .string(userId)
    .uint16(2) // RTM service, with login for the same string user ID.
    .uint16(1)
    .uint16(1)
    .uint32(lifetimeSeconds)
    .string(userId)
    .toBuffer();
  // AccessToken2 derives the HMAC key using timestamp and salt as keys, in this order.
  const timestampKey = new TokenBytes().uint32(nowSeconds).toBuffer();
  const saltKey = new TokenBytes().uint32(salt).toBuffer();
  const signingKey = hmacSha256(saltKey, hmacSha256(timestampKey, strToU8(certificate)));
  const signature = hmacSha256(signingKey, content);
  const payload = concatBytes(new TokenBytes().bytes(signature).toBuffer(), content);
  return { token: `007${fromByteArray(zlibSync(payload))}`, expiresAt: nowSeconds + lifetimeSeconds };
}

export function isAgoraKey(value: string): boolean {
  return /^[0-9a-fA-F]{32}$/.test(value);
}

function hmacSha256(key: Uint8Array, content: Uint8Array): Uint8Array {
  return hmac(sha256, key, content);
}

/** Little-endian fields, as AccessToken2 packs them. */
class TokenBytes {
  private readonly parts: Uint8Array[] = [];

  uint16(value: number): this {
    const part = new Uint8Array(2);
    new DataView(part.buffer).setUint16(0, value, true);
    this.parts.push(part);
    return this;
  }

  uint32(value: number): this {
    const part = new Uint8Array(4);
    new DataView(part.buffer).setUint32(0, value, true);
    this.parts.push(part);
    return this;
  }

  string(value: string): this { return this.bytes(strToU8(value)); }

  bytes(value: Uint8Array): this {
    this.uint16(value.length);
    this.parts.push(value);
    return this;
  }

  toBuffer(): Uint8Array { return concatBytes(...this.parts); }
}

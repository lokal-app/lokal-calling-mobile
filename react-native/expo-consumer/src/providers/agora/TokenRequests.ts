import { isObject, type JsonObject } from '../../sdk/TestDocuments.ts';

/**
 * A user ID as the SDK's Agora data carries it: a JSON number, such as 1001. An ID that isn't a number goes as text,
 * so the SDK's own error shows what's wrong. So does one a number can't carry unchanged, such as 001001 or one too
 * long: as a number it would be another user than the one its token is for.
 */
export function agoraUserId(id: string): number | string {
  const number = Number(id);
  return /^[0-9]+$/.test(id) && Number.isSafeInteger(number) && String(number) === id ? number : id;
}

/** The items of an Agora token request: `{"user_id": ..., "tokens": [{"scope": ..., "channel_name"?, "call_id"?}]}`. */
export function tokenItems(data: JsonObject | undefined): JsonObject[] {
  return Array.isArray(data?.tokens) ? data.tokens.filter(isObject) : [];
}

/** The call a requested media token is for, if any. */
export function tokenCallId(data: JsonObject | undefined): string | undefined {
  const media = tokenItems(data).find((item) => typeof item.call_id === 'string');
  return media ? String(media.call_id) : undefined;
}

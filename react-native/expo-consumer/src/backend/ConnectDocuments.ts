import { isObject, type JsonObject } from '../sdk/TestDocuments.ts';

/** The provider codes a connect `document` lists, in order. An entry that names none is skipped. */
export function listedProviders(document: JsonObject): string[] {
  const providers = Array.isArray(document.providers) ? document.providers : [];
  return providers.flatMap((entry) => isObject(entry) && typeof entry.provider === 'string' ? [entry.provider] : []);
}

/**
 * The connect `document` with `entries` added to its providers, each `{ provider, provider_data }`. An entry for a
 * provider the document already lists is dropped: what the document says, edits included, comes first.
 */
export function withProviders(document: JsonObject, entries: JsonObject[]): JsonObject {
  const listed = listedProviders(document);
  const added = entries.filter((entry) => typeof entry.provider !== 'string' || !listed.includes(entry.provider));
  if (added.length === 0) return document;
  return { ...document, providers: [...(Array.isArray(document.providers) ? document.providers : []), ...added] };
}

/**
 * `providerData` with its tokens replaced by the `invalid` ones, which the provider refuses. Only the tokens the data
 * already carries change: Agora's connect data has no audio token, so it gets none.
 */
export function withBadTokens(providerData: JsonObject, invalid: JsonObject): JsonObject {
  return { ...providerData, ...Object.fromEntries(Object.entries(invalid).filter(([key]) => key in providerData)) };
}

/** The connect `document` with a refused token for the provider with `code`, and every other entry as it was. */
export function withBadTokensFor(document: JsonObject, code: string, invalid: JsonObject): JsonObject {
  if (!Array.isArray(document.providers)) return document;
  return { ...document, providers: document.providers.map((entry) =>
    !isObject(entry) || entry.provider !== code || !isObject(entry.provider_data) ? entry
      : { ...entry, provider_data: withBadTokens(entry.provider_data, invalid) }) };
}

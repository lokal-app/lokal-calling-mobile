export type TestDocument = 'connect' | 'call' | 'tokens';
export type JsonObject = Record<string, unknown>;

export function readObject(text: string): JsonObject {
  const value: unknown = JSON.parse(text);
  if (!isObject(value)) throw new Error('The top level must be a JSON object.');
  return value;
}

export function isObject(value: unknown): value is JsonObject {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export class TestDocuments {
  private values: Partial<Record<TestDocument, string>> = {};

  edits(): Partial<Record<TestDocument, string>> { return { ...this.values }; }
  reset(document: TestDocument): void { delete this.values[document]; }
  resetAll(): void { this.values = {}; }

  save(document: TestDocument, text: string): void {
    this.parse(document, text);
    this.values = { ...this.values, [document]: text };
  }

  read(document: TestDocument, fallback: JsonObject): JsonObject {
    const edited = this.values[document];
    return edited === undefined ? fallback : this.parse(document, edited);
  }

  private parse(document: TestDocument, text: string): JsonObject {
    const value = readObject(text);
    if (document === 'call') {
      if (!isObject(value.provider_data)) throw new Error('"provider_data" must be a JSON object.');
      if (value.metadata !== undefined && value.metadata !== null && !isObject(value.metadata)) {
        throw new Error('"metadata" must be a JSON object or null.');
      }
    }
    return value;
  }
}

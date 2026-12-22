import type { DemoSettings } from '../data/DemoSettings.ts';
import type { JsonObject, TestDocuments } from '../sdk/TestDocuments.ts';
import { providerFor } from './DemoProvider.ts';

/** The answer to a token request, as the test switches say. An edited token document wins over them. */
export async function answerTokens(setup: DemoSettings, documents: TestDocuments, fresh: () => Promise<JsonObject>): Promise<JsonObject> {
  if (documents.edits().tokens !== undefined) return documents.read('tokens', {});
  switch (setup.tokenAnswer) {
    case 'nothing': return {};
    case 'invalid': return providerFor(setup.backendMode).invalidTokenAnswer;
    case 'error': throw new Error('The backend refused the token answer (test switch).');
    case 'fresh': return fresh();
  }
}

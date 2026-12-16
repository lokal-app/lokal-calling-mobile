import type { DemoSettings } from '../../data/DemoSettings.ts';
import type { JsonObject, TestDocuments } from '../../sdk/TestDocuments.ts';

export async function answerTokens(setup: DemoSettings, documents: TestDocuments, fresh: () => Promise<JsonObject>): Promise<JsonObject> {
  if (documents.edits().tokens !== undefined) return documents.read('tokens', {});
  switch (setup.tokenAnswer) {
    case 'nothing': return {};
    case 'invalid': return { rtm_token: 'invalid', rtc_token: 'invalid' };
    case 'error': throw new Error('The backend refused the token answer (test switch).');
    case 'fresh': return fresh();
  }
}

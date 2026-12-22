import { callingSettings, type DemoSettings } from '../data/DemoSettings.ts';
import type { JsonObject, TestDocument } from '../sdk/TestDocuments.ts';
import { providerFor } from './DemoProvider.ts';

/** The Inspector's default for each test document, for `setup`'s provider and the credentials `setup` holds. */
export function defaultDocument(document: TestDocument, setup: DemoSettings): JsonObject {
  const provider = providerFor(setup.backendMode);
  switch (document) {
    case 'connect': return { settings: callingSettings(setup), providers: [provider.connectProvider(setup)] };
    case 'call': return { call_type: 'audio', push_wakes_callee: true,
      provider_data: provider.callData(setup), title: `${setup.userName} · from the call data`,
      image_url: `https://ui-avatars.com/api/?size=256&format=png&background=166534&color=FFFFFF&name=${encodeURIComponent(setup.userName)}`,
      metadata: { caller_name: setup.userName } };
    case 'tokens': return provider.tokenAnswer(setup);
  }
}

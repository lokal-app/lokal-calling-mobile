import assert from 'node:assert/strict';
import test from 'node:test';

import { TestDocuments } from './TestDocuments.ts';

test('edited documents replace defaults until reset', () => {
  const documents = new TestDocuments();
  documents.save('connect', '{"providers":[]}');
  assert.deepEqual(documents.read('connect', { providers: ['default'] }), { providers: [] });
  documents.reset('connect');
  assert.deepEqual(documents.read('connect', { providers: ['default'] }), { providers: ['default'] });
});

test('rejects invalid document shapes before saving without hiding SDK validation', () => {
  const documents = new TestDocuments();
  for (const value of ['[]', 'null', 'false', 'broken']) assert.throws(() => documents.save('tokens', value));
  assert.throws(() => documents.save('call', '{"provider_data":[]}'), /provider_data/);
  assert.throws(() => documents.save('call', '{"provider_data":{},"metadata":"bad"}'), /metadata/);
  documents.save('tokens', '{"rtc_token":"invalid"}');
  assert.deepEqual(documents.read('tokens', {}), { rtc_token: 'invalid' });
});

import assert from 'node:assert/strict';
import test from 'node:test';

import { defaultSettings } from '../../data/DemoSettings.ts';
import { TestDocuments } from '../../sdk/TestDocuments.ts';
import { answerTokens } from './TokenAnswers.ts';

test('token tests can give no tokens, invalid tokens or an error without calling the backend', async () => {
  const backend = async () => { throw new Error('must not call the backend'); };
  for (const tokenAnswer of ['nothing', 'invalid', 'error'] as const) {
    const action = answerTokens({ ...defaultSettings('1001'), tokenAnswer }, new TestDocuments(), backend);
    if (tokenAnswer === 'error') await assert.rejects(action, /test switch/);
    else assert.deepEqual(await action, tokenAnswer === 'nothing' ? {} : { rtm_token: 'invalid', rtc_token: 'invalid' });
  }
});

test('an edited token answer wins over every token policy', async () => {
  const documents = new TestDocuments();
  documents.save('tokens', '{"rtc_token":"edited"}');
  const result = await answerTokens({ ...defaultSettings('1001'), tokenAnswer: 'error' }, documents, async () => ({}));
  assert.deepEqual(result, { rtc_token: 'edited' });
});

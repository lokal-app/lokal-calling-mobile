import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { generateLocalConfig } from './app.config.ts';

test('demo configuration embeds selected keys and clears them when the keys file disappears', () => {
  const directory = mkdtempSync(join(tmpdir(), 'rn-demo-keys-'));
  const file = join(directory, 'keys.properties');
  const agora = join(directory, 'src/providers/agora/LocalAgoraConfig.generated.ts');
  const stream = join(directory, 'src/providers/stream/LocalStreamConfig.generated.ts');
  try {
    writeFileSync(file, `AGORA_APP_ID=${'a'.repeat(32)}\nAGORA_APP_CERTIFICATE=${'b'.repeat(32)}\n` +
      'STREAM_API_KEY=made-up-api-key\nSTREAM_API_SECRET = made-up-secret \n');
    generateLocalConfig(directory, file);
    assert.match(readFileSync(agora, 'utf8'), /"appId":"a{32}"/);
    assert.match(readFileSync(agora, 'utf8'), /"certificate":"b{32}"/);
    assert.match(readFileSync(stream, 'utf8'), /export const localStreamConfig = \{"apiKey":"made-up-api-key","secret":"made-up-secret"\} as const;/);
    rmSync(file);
    generateLocalConfig(directory, file);
    assert.match(readFileSync(agora, 'utf8'), /"appId":"","certificate":""/);
    assert.match(readFileSync(stream, 'utf8'), /"apiKey":"","secret":""/);
    writeFileSync(file, 'AGORA_APP_CERTIFICATE=invalid-test-secret');
    assert.throws(() => generateLocalConfig(directory, file), (error: Error) =>
      error.message.includes('AGORA_APP_CERTIFICATE') && !error.message.includes('invalid-test-secret'));
  } finally { rmSync(directory, { recursive: true, force: true }); }
});

test('one provider\'s keys are enough: the other\'s are written empty', () => {
  const directory = mkdtempSync(join(tmpdir(), 'rn-demo-keys-'));
  const file = join(directory, 'keys.properties');
  try {
    writeFileSync(file, 'STREAM_API_KEY=made-up-api-key\nSTREAM_API_SECRET=made-up-secret\n');
    generateLocalConfig(directory, file);
    assert.match(readFileSync(join(directory, 'src/providers/agora/LocalAgoraConfig.generated.ts'), 'utf8'), /"appId":"","certificate":""/);
    assert.match(readFileSync(join(directory, 'src/providers/stream/LocalStreamConfig.generated.ts'), 'utf8'), /"apiKey":"made-up-api-key"/);
  } finally { rmSync(directory, { recursive: true, force: true }); }
});

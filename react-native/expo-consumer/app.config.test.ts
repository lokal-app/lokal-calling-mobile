import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { generateLocalAgoraConfig } from './app.config.ts';

test('demo configuration embeds selected keys and clears them when the keys file disappears', () => {
  const directory = mkdtempSync(join(tmpdir(), 'rn-demo-keys-'));
  const file = join(directory, 'keys.properties');
  const generated = join(directory, 'src/providers/agora/LocalAgoraConfig.generated.ts');
  try {
    writeFileSync(file, `AGORA_APP_ID=${'a'.repeat(32)}\nAGORA_APP_CERTIFICATE=${'b'.repeat(32)}\n`);
    generateLocalAgoraConfig(directory, file);
    assert.match(readFileSync(generated, 'utf8'), /"appId":"a{32}"/);
    assert.match(readFileSync(generated, 'utf8'), /"certificate":"b{32}"/);
    rmSync(file);
    generateLocalAgoraConfig(directory, file);
    assert.match(readFileSync(generated, 'utf8'), /"appId":"","certificate":""/);
    writeFileSync(file, 'AGORA_APP_CERTIFICATE=invalid-test-secret');
    assert.throws(() => generateLocalAgoraConfig(directory, file), (error: Error) =>
      error.message.includes('AGORA_APP_CERTIFICATE') && !error.message.includes('invalid-test-secret'));
  } finally { rmSync(directory, { recursive: true, force: true }); }
});

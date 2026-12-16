import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { generateLocalAgoraConfig } from '../app.config.ts';

generateLocalAgoraConfig(resolve(dirname(fileURLToPath(import.meta.url)), '..'), process.env.DEMO_KEYS_FILE);

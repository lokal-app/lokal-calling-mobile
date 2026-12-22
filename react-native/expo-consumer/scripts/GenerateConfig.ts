import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { generateLocalConfig } from '../app.config.ts';

generateLocalConfig(resolve(dirname(fileURLToPath(import.meta.url)), '..'), process.env.DEMO_KEYS_FILE);

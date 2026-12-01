import { mkdirSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

// Keep Vitest worker temporary files in the writable workspace, including on Windows.
const temp = fileURLToPath(new URL('../node_modules/.cache/hub-test-temp/', import.meta.url));
mkdirSync(temp, { recursive: true });
const result = spawnSync(
  process.execPath,
  [
    fileURLToPath(new URL('../node_modules/vitest/vitest.mjs', import.meta.url)),
    'run',
    ...process.argv.slice(2),
  ],
  { stdio: 'inherit', env: { ...process.env, TEMP: temp, TMP: temp, TMPDIR: temp } },
);
if (result.error) throw result.error;
process.exit(result.status ?? 1);

import { mkdirSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

// 将 Vitest 工作进程的临时文件保留在可写工作区，兼容 Windows 权限限制。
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

if (result.error) {
  throw result.error;
}
process.exit(result.status ?? 1);

import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { execFileSync, spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const javaBin = process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  : 'java';

function locateCliJar() {
  const candidates = [
    path.join(root, 'target', 'isolated-build', 'hub-cli', 'hub-cli-0.1.0-SNAPSHOT-exec.jar'),
    path.join(root, 'hub-sdk', 'hub-cli', 'target', 'hub-cli-0.1.0-SNAPSHOT-exec.jar'),
  ];
  return candidates.find((candidate) => fs.existsSync(candidate));
}

function runCli(jarPath, args, env) {
  return new Promise((resolve, reject) => {
    const child = spawn(javaBin, ['-jar', jarPath, ...args], {
      cwd: root,
      env: { ...process.env, ...env },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8');
    child.stderr.setEncoding('utf8');
    child.stdout.on('data', (chunk) => {
      stdout += chunk;
    });
    child.stderr.on('data', (chunk) => {
      stderr += chunk;
    });
    const timer = setTimeout(() => {
      child.kill('SIGKILL');
      reject(new Error('hub-cli 执行超时'));
    }, 30000);
    child.on('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.on('close', (status) => {
      clearTimeout(timer);
      resolve({ status, stdout, stderr });
    });
  });
}

test('New-HubCiToken.ps1 生成符合 hub-sdk 规范的令牌且 SHA-256 精确匹配', () => {
  const output = execFileSync(
    'pwsh',
    [
      '-NoProfile',
      '-File',
      path.join(root, 'scripts', 'ci', 'New-HubCiToken.ps1'),
      '-TokenId',
      'ci-pilot-test',
      '-SubjectId',
      '11111111-2222-3333-4444-555555555555',
      '-ValidDays',
      '30',
      '-Json',
    ],
    { cwd: root, encoding: 'utf8' },
  );
  const parsed = JSON.parse(output);
  assert.equal(parsed.tokenId, 'ci-pilot-test');
  assert.match(parsed.rawToken, /^ci-pilot-test\.[A-Za-z0-9_-]{32,}$/);
  const expectedHash = crypto.createHash('sha256').update(parsed.rawToken, 'utf8').digest('hex');
  assert.equal(parsed.sha256, expectedHash);
  assert.match(parsed.expiresAt, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/);
  assert.ok(parsed.controlPlaneYaml.includes(expectedHash));
  assert.ok(!parsed.controlPlaneYaml.includes(parsed.rawToken));
});

test('hub-cli 完整 CI 灰度链路：Bearer 换会话、全量评测、门禁退出码 0/1/2 与同键幂等重放', async () => {
  const jarPath = locateCliJar();
  assert.ok(
    jarPath,
    '未找到 hub-cli-0.1.0-SNAPSHOT-exec.jar，请先执行 mvn -B -Pisolated-build -pl hub-sdk/hub-cli -am package',
  );

  const commitSha = 'a'.repeat(40);
  const apiToken = 'ci-pilot-loopback.abcdefghijklmnopqrstuvwxyz0123456789';
  const gateCounts = new Map();
  const gateAudits = new Map();
  let tokenExchangeCalls = 0;

  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const rawBody = Buffer.concat(chunks).toString('utf8');
      const body = rawBody ? JSON.parse(rawBody) : null;

      if (req.method === 'GET' && req.url === '/api/v1/auth/me') {
        res.writeHead(401, {
          'Content-Type': 'application/json',
          'Set-Cookie': ['HUB_SESSION=init-session; Path=/', 'XSRF-TOKEN=init-csrf; Path=/'],
        });
        res.end(JSON.stringify({ code: 'UNAUTHORIZED', message: 'login required' }));
        return;
      }

      if (req.method === 'POST' && req.url === '/api/v1/auth/token/session') {
        assert.equal(req.headers.authorization, `Bearer ${apiToken}`);
        assert.equal(req.headers['x-xsrf-token'], 'init-csrf');
        tokenExchangeCalls += 1;
        res.writeHead(200, {
          'Content-Type': 'application/json',
          'Set-Cookie': ['HUB_SESSION=ci-session; Path=/', 'XSRF-TOKEN=ci-csrf; Path=/'],
        });
        res.end(JSON.stringify({ id: 'ci-user', username: 'ci-pilot' }));
        return;
      }

      assert.match(String(req.headers.cookie || ''), /HUB_SESSION=ci-session/);

      if (req.method === 'POST' && req.url === '/api/v1/projects/proj-pilot/evaluations') {
        assert.equal(req.headers['x-xsrf-token'], 'ci-csrf');
        assert.equal(body.performanceMode, true);
        assert.equal(body.commitSha, commitSha);
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id: 'eval-task-001', status: 'RUNNING', progress: 0 }));
        return;
      }

      if (req.method === 'GET' && req.url === '/api/v1/projects/proj-pilot/evaluations/eval-task-001') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id: 'eval-task-001', status: 'SUCCEEDED', progress: 100 }));
        return;
      }

      const gateMatch = req.url.match(/^\/api\/v1\/projects\/proj-pilot\/gates\/([^/]+)\/evaluate$/);
      if (req.method === 'POST' && gateMatch) {
        assert.equal(req.headers['x-xsrf-token'], 'ci-csrf');
        const policyId = gateMatch[1];
        const key = String(req.headers['idempotency-key'] || '');
        const verdict = policyId === 'pol-pass' ? 'PASS' : policyId === 'pol-fail' ? 'FAIL' : 'WARN';
        const composite = `${policyId}:${key}`;
        if (!gateAudits.has(composite)) {
          gateCounts.set(composite, (gateCounts.get(composite) || 0) + 1);
          gateAudits.set(composite, {
            id: `audit-${policyId}-${gateCounts.get(composite)}`,
            policyId,
            taskId: body.taskId,
            sutId: body.sutId,
            commitSha: body.commitSha,
            status: verdict,
            evaluatedAt: '2026-12-19T06:00:00Z',
            reasons: verdict === 'PASS' ? [] : ['REGRESSION_DETECTED'],
            badcaseSampleIds: verdict === 'FAIL' ? ['s-bad-1'] : [],
            ruleResults: [
              {
                ruleId: 'r-1',
                metric: 'recall@5',
                status: verdict,
                currentValue: verdict === 'PASS' ? 0.96 : 0.72,
                baselineValue: 0.95,
                reason: verdict === 'PASS' ? 'OK' : 'DROP_EXCEEDS_TOLERANCE',
              },
            ],
          });
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify(gateAudits.get(composite)));
        return;
      }

      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ code: 'NOT_FOUND', message: 'unknown route' }));
    });
  });

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();
  const env = {
    HUB_ENDPOINT: `http://127.0.0.1:${port}`,
    HUB_PROJECT_ID: 'proj-pilot',
    HUB_API_TOKEN: apiToken,
  };

  try {
    // 1. 提交性能模式全量评测并等待成功
    const evalRes = await runCli(
      jarPath,
      [
        'eval',
        'run',
        '--suite',
        'suite-1',
        '--sut',
        'sut-1',
        '--token-budget',
        '10000',
        '--commit-sha',
        commitSha,
        '--idempotency-key',
        'eval-pilot-key-1',
        '--performance',
        '--wait',
        '--wait-seconds',
        '10',
        '--poll-millis',
        '20',
      ],
      env,
    );
    assert.equal(evalRes.status, 0, evalRes.stderr);
    const task = JSON.parse(evalRes.stdout);
    assert.equal(task.id, 'eval-task-001');
    assert.equal(task.status, 'SUCCEEDED');

    // 2. PASS -> 退出码 0，且同幂等键回放返回相同 auditId 且不重复计数
    const passMd = await runCli(
      jarPath,
      [
        'gate',
        'check',
        '--policy',
        'pol-pass',
        '--task',
        task.id,
        '--sut',
        'sut-1',
        '--commit-sha',
        commitSha,
        '--idempotency-key',
        'gate-pilot-key-1',
        '--mr-id',
        '42',
        '--pipeline-url',
        'https://ci.example.test/pipelines/42',
      ],
      env,
    );
    assert.equal(passMd.status, 0, passMd.stderr);
    assert.match(passMd.stdout, /## 质量门禁 PASS/);

    const passReplay = await runCli(
      jarPath,
      [
        'gate',
        'check',
        '--policy',
        'pol-pass',
        '--task',
        task.id,
        '--sut',
        'sut-1',
        '--commit-sha',
        commitSha,
        '--idempotency-key',
        'gate-pilot-key-1',
        '--json',
      ],
      env,
    );
    assert.equal(passReplay.status, 0, passReplay.stderr);
    const passAudit = JSON.parse(passReplay.stdout);
    assert.equal(passAudit.id, 'audit-pol-pass-1');
    assert.equal(gateCounts.get('pol-pass:gate-pilot-key-1'), 1);

    // 3. FAIL -> 退出码 1
    const failRes = await runCli(
      jarPath,
      [
        'gate',
        'check',
        '--policy',
        'pol-fail',
        '--task',
        task.id,
        '--sut',
        'sut-1',
        '--commit-sha',
        commitSha,
        '--idempotency-key',
        'gate-pilot-key-2',
      ],
      env,
    );
    assert.equal(failRes.status, 1);
    assert.match(failRes.stdout, /## 质量门禁 FAIL/);

    // 4. WARN -> 退出码 2
    const warnRes = await runCli(
      jarPath,
      [
        'gate',
        'check',
        '--policy',
        'pol-warn',
        '--task',
        task.id,
        '--sut',
        'sut-1',
        '--commit-sha',
        commitSha,
        '--idempotency-key',
        'gate-pilot-key-3',
      ],
      env,
    );
    assert.equal(warnRes.status, 2);
    assert.match(warnRes.stdout, /## 质量门禁 WARN/);

    assert.ok(tokenExchangeCalls >= 4);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test('星笺与 myblog 灰度策略模板符合 GateConfigurationRequest 契约并可导出即插即用灰度包', () => {
  for (const pilot of ['stellar', 'myblog']) {
    const policyPath = path.join(root, 'scripts', 'ci', 'pilots', `${pilot}-gray-policy.json`);
    const policy = JSON.parse(fs.readFileSync(policyPath, 'utf8'));
    assert.equal(policy.baselineMode, 'LAST_PASSED_RELEASE');
    assert.equal(policy.baselineMissingBehavior, 'ABSOLUTE_ONLY_WITH_WARNING');
    assert.equal(policy.enabled, true);
    assert.equal(policy.rules.length, 3);
    for (const rule of policy.rules) {
      assert.equal(rule.operator, 'GTE');
      assert.equal(rule.requireStatisticalSignificance, true);
      assert.equal(rule.higherIsBetter, true);
      assert.ok(rule.threshold > 0 && rule.threshold <= 1);
      assert.ok(rule.maxRegression > 0);
    }

    const tmpOut = fs.mkdtempSync(path.join(os.tmpdir(), `hub-pilot-${pilot}-`));
    try {
      const stdout = execFileSync(
        'pwsh',
        [
          '-NoProfile',
          '-File',
          path.join(root, 'scripts', 'ci', 'pilots', 'Start-GrayPilot.ps1'),
          '-Pilot',
          pilot,
          '-Action',
          'ExportWorkflow',
          '-OutputDir',
          tmpOut,
        ],
        { cwd: root, encoding: 'utf8' },
      );
      const result = JSON.parse(stdout);
      assert.equal(result.pilot, pilot);
      assert.ok(fs.existsSync(path.join(result.bundleDir, '.github', 'workflows', 'hub-quality-gate.yml')));
      assert.ok(fs.existsSync(path.join(result.bundleDir, '.gitlab-ci.hub-gate.yml')));
      assert.ok(fs.existsSync(path.join(result.bundleDir, 'scripts', 'ci', 'hub-ci-gate.sh')));
      assert.ok(fs.existsSync(path.join(result.bundleDir, 'README-GRAY-PILOT.md')));
    } finally {
      fs.rmSync(tmpOut, { recursive: true, force: true });
    }
  }
});

test('Start-GrayPilot.ps1 针对回环网关完成星笺 InitPolicy 与 myblog RunObserve 全链路演练', async () => {
  const jarPath = locateCliJar();
  assert.ok(jarPath, '缺少 hub-cli-0.1.0-SNAPSHOT-exec.jar');

  const commitSha = 'b'.repeat(40);
  const apiToken = 'ci-stellar-pilot.zyxwvutsrqponmlkjihgfedcba9876543210';
  let createdPolicyBody = null;
  let gateInvocations = 0;

  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      const body = raw ? JSON.parse(raw) : null;

      if (req.method === 'GET' && req.url === '/api/v1/auth/me') {
        res.writeHead(401, {
          'Content-Type': 'application/json',
          'Set-Cookie': ['HUB_SESSION=s0; Path=/', 'XSRF-TOKEN=csrf0; Path=/'],
        });
        res.end('{}');
        return;
      }
      if (req.method === 'POST' && req.url === '/api/v1/auth/token/session') {
        assert.equal(req.headers.authorization, `Bearer ${apiToken}`);
        res.writeHead(200, {
          'Content-Type': 'application/json',
          'Set-Cookie': ['HUB_SESSION=s1; Path=/', 'XSRF-TOKEN=csrf1; Path=/'],
        });
        res.end(JSON.stringify({ id: 'ci-bot' }));
        return;
      }
      if (req.method === 'POST' && req.url === '/api/v1/projects/proj-stellar/gates') {
        createdPolicyBody = body;
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id: 'policy-stellar-001', ...body }));
        return;
      }
      if (req.method === 'POST' && req.url === '/api/v1/projects/proj-myblog/evaluations') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id: 'eval-myblog-001', status: 'SUCCEEDED', progress: 100 }));
        return;
      }
      if (req.method === 'GET' && req.url === '/api/v1/projects/proj-myblog/evaluations/eval-myblog-001') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id: 'eval-myblog-001', status: 'SUCCEEDED', progress: 100 }));
        return;
      }
      if (req.method === 'POST' && req.url === '/api/v1/projects/proj-myblog/gates/policy-myblog-001/evaluate') {
        gateInvocations += 1;
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(
          JSON.stringify({
            id: 'audit-myblog-001',
            policyId: 'policy-myblog-001',
            taskId: body.taskId,
            sutId: body.sutId,
            commitSha: body.commitSha,
            status: 'PASS',
            evaluatedAt: '2026-12-19T06:55:00Z',
            reasons: [],
            badcaseSampleIds: [],
            ruleResults: [
              {
                ruleId: 'r1',
                metric: 'hub.metric.recall-at-k',
                status: 'PASS',
                currentValue: 0.8889,
                baselineValue: 0.8889,
                reason: 'OK',
              },
            ],
          }),
        );
        return;
      }
      res.writeHead(404).end();
    });
  });

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();
  const gateway = `http://127.0.0.1:${port}`;
  const tmpOut = fs.mkdtempSync(path.join(os.tmpdir(), 'hub-pilot-observe-'));

  function runPwsh(args, env) {
    return new Promise((resolve, reject) => {
      const child = spawn('pwsh', ['-NoProfile', ...args], {
        cwd: root,
        env: { ...process.env, ...env },
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      let stdout = '';
      let stderr = '';
      child.stdout.setEncoding('utf8');
      child.stderr.setEncoding('utf8');
      child.stdout.on('data', (c) => (stdout += c));
      child.stderr.on('data', (c) => (stderr += c));
      child.on('error', reject);
      child.on('close', (status) => resolve({ status, stdout, stderr }));
    });
  }

  try {
    const initRes = await runPwsh(
      [
        '-File',
        path.join(root, 'scripts', 'ci', 'pilots', 'Start-GrayPilot.ps1'),
        '-Pilot',
        'stellar',
        '-Action',
        'InitPolicy',
        '-Gateway',
        gateway,
        '-ProjectId',
        'proj-stellar',
        '-SuiteId',
        'suite-stellar-35',
      ],
      { HUB_API_TOKEN: apiToken },
    );
    assert.equal(initRes.status, 0, initRes.stderr);
    const initJson = JSON.parse(initRes.stdout);
    assert.equal(initJson.policyId, 'policy-stellar-001');
    assert.equal(createdPolicyBody.suiteId, 'suite-stellar-35');
    assert.equal(createdPolicyBody.baselineMode, 'LAST_PASSED_RELEASE');

    const obsRes = await runPwsh(
      [
        '-File',
        path.join(root, 'scripts', 'ci', 'pilots', 'Start-GrayPilot.ps1'),
        '-Pilot',
        'myblog',
        '-Action',
        'RunObserve',
        '-Gateway',
        gateway,
        '-ProjectId',
        'proj-myblog',
        '-SuiteId',
        'suite-myblog-12',
        '-SutId',
        'sut-myblog-post',
        '-PolicyId',
        'policy-myblog-001',
        '-CommitSha',
        commitSha,
        '-OutputDir',
        tmpOut,
      ],
      { HUB_API_TOKEN: apiToken },
    );
    assert.equal(obsRes.status, 0, obsRes.stderr);
    const obsJson = JSON.parse(obsRes.stdout);
    assert.equal(obsJson.verdict, 'PASS');
    assert.equal(obsJson.gateAuditId, 'audit-myblog-001');
    assert.equal(obsJson.gateExitCode, 0);
    assert.equal(obsJson.idempotentMatch, true);
    assert.equal(gateInvocations, 2);
    assert.ok(fs.existsSync(path.join(obsJson.outputDir, 'pilot-observe-report.json')));
  } finally {
    fs.rmSync(tmpOut, { recursive: true, force: true });
    await new Promise((resolve) => server.close(resolve));
  }
});

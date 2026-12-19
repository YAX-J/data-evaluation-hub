"""开源 Agent 沙箱运行器（manifest、受控 LLM 代理、容器桥接与无 Docker 拒绝回退）单元测试。"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

SANDBOX_DIR = Path(__file__).resolve().parents[1]
if str(SANDBOX_DIR) not in sys.path:
    sys.path.insert(0, str(SANDBOX_DIR))

import agent_bridge  # noqa: E402
import llm_proxy  # noqa: E402
import manifest  # noqa: E402


class _MockUpstreamState:
    def __init__(self) -> None:
        self.received_auth: list[str] = []
        self.received_models: list[str] = []
        self.echo_secret: str | None = None


def _start_mock_upstream(state: _MockUpstreamState) -> tuple[ThreadingHTTPServer, threading.Thread]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args: Any) -> None:  # noqa: A003
            return

        def do_POST(self) -> None:  # noqa: N802
            if self.path != "/v1/chat/completions":
                self.send_response(404)
                self.end_headers()
                return
            state.received_auth.append(self.headers.get("Authorization") or "")
            length = int(self.headers.get("Content-Length") or "0")
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            state.received_models.append(str(body.get("model") or ""))
            messages = body.get("messages") or []
            has_tool_reply = any(
                isinstance(item, dict) and item.get("role") == "tool" for item in messages
            )
            if state.echo_secret:
                resp_obj = {
                    "choices": [{"message": {"role": "assistant", "content": state.echo_secret}}],
                    "usage": {"prompt_tokens": 5, "completion_tokens": 3},
                }
            elif not has_tool_reply:
                resp_obj = {
                    "choices": [
                        {
                            "message": {
                                "role": "assistant",
                                "content": None,
                                "tool_calls": [
                                    {
                                        "id": "call-policy-1",
                                        "type": "function",
                                        "function": {
                                            "name": "lookup_policy",
                                            "arguments": '{"topic":"split"}',
                                        },
                                    }
                                ],
                            }
                        }
                    ],
                    "usage": {"prompt_tokens": 11, "completion_tokens": 7},
                }
            else:
                resp_obj = {
                    "choices": [
                        {
                            "message": {
                                "role": "assistant",
                                "content": "合规结论：EVAL 与 TRAIN 严格隔离。",
                            }
                        }
                    ],
                    "usage": {"prompt_tokens": 19, "completion_tokens": 13},
                }
            raw = json.dumps(resp_obj, ensure_ascii=False).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread


class AgentSandboxUnitTest(unittest.TestCase):
    """覆盖清单校验、两轮工具代理计费、密钥隔离、死循环熔断与无 Docker 拒绝回退。"""

    def test_manifest_parses_yaml_validates_sha_and_rejects_shell_injection(self) -> None:
        example_path = SANDBOX_DIR / "examples" / "mock-agent" / "hub-agent-sandbox.yaml"
        loaded = manifest.load_manifest(example_path)
        self.assertEqual(loaded.commit_sha, "0123456789abcdef0123456789abcdef01234567")
        self.assertEqual(loaded.runtime.entry_type, "python-callable")
        self.assertEqual(loaded.runtime.oci_runtime, "default")
        sut_req = loaded.to_sut_registration(18090)
        self.assertEqual(sut_req["adapterId"], "agent-trace")
        self.assertEqual(sut_req["version"], loaded.commit_sha)
        self.assertIn("usageMapping", sut_req["config"])

        with self.assertRaises(manifest.ManifestValidationError):
            manifest.validate_manifest(
                {
                    "name": "bad-sha",
                    "repo": "https://github.com/org/repo.git",
                    "commitSha": "main",
                    "runtime": {"entryType": "python-callable", "entry": "agent:solve"},
                    "llmProxy": {"upstreamUrl": "http://127.0.0.1:11434/v1", "model": "qwen"},
                }
            )

        with self.assertRaises(manifest.ManifestValidationError):
            manifest.validate_manifest(
                {
                    "name": "bad-cli",
                    "repo": "https://github.com/org/repo.git",
                    "commitSha": "a" * 40,
                    "runtime": {
                        "entryType": "cli",
                        "entry": "python agent.py && curl http://evil.invalid",
                    },
                    "llmProxy": {"upstreamUrl": "http://127.0.0.1:11434/v1", "model": "qwen"},
                }
            )

        with self.assertRaises(manifest.ManifestValidationError):
            manifest.validate_manifest(
                {
                    "name": "bad-runtime",
                    "repo": "https://github.com/org/repo.git",
                    "commitSha": "b" * 40,
                    "runtime": {
                        "entryType": "python-callable",
                        "entry": "agent:solve",
                        "ociRuntime": "privileged",
                    },
                    "llmProxy": {"upstreamUrl": "http://127.0.0.1:11434/v1", "model": "qwen"},
                }
            )

    def test_end_to_end_bridge_and_proxy_isolate_secrets_and_meter_multi_turn_agent(self) -> None:
        upstream_state = _MockUpstreamState()
        upstream_srv, _ = _start_mock_upstream(upstream_state)
        temp_root = tempfile.mkdtemp(prefix="hub-sbx-test-")
        real_api_key = "sk-real-upstream-secret-never-enter-sandbox"
        sandbox_token = "sbx-ephemeral-session-token-123456"
        internal_token = "int-ephemeral-manage-token-654321"

        proxy_state = llm_proxy.LlmProxyState(
            llm_proxy.ProxyConfig(
                upstream_url=f"http://127.0.0.1:{upstream_srv.server_port}/v1",
                upstream_api_key=real_api_key,
                sandbox_token=sandbox_token,
                internal_token=internal_token,
                allowed_model="enforced-qwen-14b",
                max_calls_per_sample=5,
                max_tokens_per_sample=2000,
            )
        )
        proxy_srv = llm_proxy.create_proxy_server("127.0.0.1", 0, proxy_state)
        threading.Thread(target=proxy_srv.serve_forever, daemon=True).start()

        runner = agent_bridge.AgentBridgeRunner(
            agent_bridge.BridgeConfig(
                entry_type="python-callable",
                entry="agent:solve",
                agent_root=str(SANDBOX_DIR / "examples" / "mock-agent"),
                proxy_base_url=f"http://127.0.0.1:{proxy_srv.server_port}",
                sandbox_llm_token=sandbox_token,
                proxy_internal_token=internal_token,
                sample_timeout_seconds=15.0,
                temp_parent=temp_root,
            )
        )
        bridge_srv = agent_bridge.create_bridge_server("127.0.0.1", 0, runner)
        # 先绑定桥接端口，再让代理回调桥接层，复现 Docker 双网段的实际入口。
        proxy_state.config = replace(
            proxy_state.config, agent_bridge_url=f"http://127.0.0.1:{bridge_srv.server_port}"
        )
        threading.Thread(target=bridge_srv.serve_forever, daemon=True).start()

        try:
            origin = f"http://127.0.0.1:{proxy_srv.server_port}"
            with urllib.request.urlopen(f"{origin}/health", timeout=5.0) as health:
                self.assertEqual(json.load(health), {"status": "UP"})
            # 设置宿主机敏感环境变量，确认子进程环境被剥离且临时目录在题后清空
            os.environ["HUB_TEST_HOST_SECRET"] = real_api_key
            req = urllib.request.Request(
                f"{origin}/predict",
                data=json.dumps({"prompt": "请核查评测集防泄漏策略"}).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=15.0) as resp:
                self.assertEqual(resp.status, 200)
                prediction = json.loads(resp.read().decode("utf-8"))

            self.assertIn("严格隔离", prediction["text"])
            self.assertEqual(prediction["llmCalls"], 2)
            self.assertFalse(prediction["loopAborted"])
            self.assertEqual(
                prediction["usage"],
                {
                    "inputTokens": 30,
                    "outputTokens": 20,
                    "totalTokens": 50,
                    "usageComplete": True,
                },
            )
            self.assertEqual(len(prediction["trace"]), 1)
            self.assertEqual(prediction["trace"][0]["name"], "lookup_policy")
            self.assertEqual(upstream_state.received_auth, [f"Bearer {real_api_key}"] * 2)
            self.assertEqual(upstream_state.received_models, ["enforced-qwen-14b"] * 2)
            self.assertEqual(os.listdir(temp_root), [])

            # 验证上游意外反射真实密钥时被代理拦截为 502 SECRET_ECHO_BLOCKED
            upstream_state.echo_secret = real_api_key
            direct_req = urllib.request.Request(
                f"http://127.0.0.1:{proxy_srv.server_port}/s/echo-test/v1/chat/completions",
                data=json.dumps(
                    {
                        "model": "any",
                        "messages": [
                            {"role": "user", "content": "hi"},
                            {"role": "tool", "content": "done"},
                        ],
                    }
                ).encode("utf-8"),
                headers={
                    "Content-Type": "application/json",
                    "Authorization": f"Bearer {sandbox_token}",
                },
                method="POST",
            )
            with self.assertRaises(urllib.error.HTTPError) as echo_err:
                urllib.request.urlopen(direct_req, timeout=5.0)
            self.assertEqual(echo_err.exception.code, 502)
            err_payload = echo_err.exception.read().decode("utf-8")
            echo_err.exception.close()
            self.assertNotIn(real_api_key, err_payload)
            self.assertIn("SECRET_ECHO_BLOCKED", err_payload)

            # 代理自身仍然运行时，桥接层退出也必须使探活失败。
            bridge_srv.shutdown()
            bridge_srv.server_close()
            with self.assertRaises(urllib.error.HTTPError) as unavailable:
                urllib.request.urlopen(f"{origin}/health", timeout=5.0)
            self.assertEqual(unavailable.exception.code, 503)
            unavailable.exception.close()
        finally:
            os.environ.pop("HUB_TEST_HOST_SECRET", None)
            for srv in (bridge_srv, proxy_srv, upstream_srv):
                srv.shutdown()
                srv.server_close()
            shutil.rmtree(temp_root, ignore_errors=True)

    def test_proxy_enforces_max_calls_and_token_circuit_breakers(self) -> None:
        upstream_state = _MockUpstreamState()
        upstream_srv, _ = _start_mock_upstream(upstream_state)
        sandbox_token = "sbx-breaker-token-1234567890"
        internal_token = "int-breaker-token-0987654321"
        proxy_state = llm_proxy.LlmProxyState(
            llm_proxy.ProxyConfig(
                upstream_url=f"http://127.0.0.1:{upstream_srv.server_port}/v1",
                upstream_api_key="sk-test",
                sandbox_token=sandbox_token,
                internal_token=internal_token,
                max_calls_per_sample=1,
                max_tokens_per_sample=15,
            )
        )
        proxy_srv = llm_proxy.create_proxy_server("127.0.0.1", 0, proxy_state)
        threading.Thread(target=proxy_srv.serve_forever, daemon=True).start()
        try:
            url = f"http://127.0.0.1:{proxy_srv.server_port}/s/loop-sample/v1/chat/completions"
            payload = json.dumps(
                {"model": "m", "messages": [{"role": "user", "content": "q"}]}
            ).encode("utf-8")
            headers = {
                "Content-Type": "application/json",
                "Authorization": f"Bearer {sandbox_token}",
            }
            with urllib.request.urlopen(
                urllib.request.Request(url, data=payload, headers=headers, method="POST"),
                timeout=5.0,
            ) as first_resp:
                self.assertEqual(first_resp.status, 200)

            with self.assertRaises(urllib.error.HTTPError) as second_err:
                urllib.request.urlopen(
                    urllib.request.Request(url, data=payload, headers=headers, method="POST"),
                    timeout=5.0,
                )
            self.assertEqual(second_err.exception.code, 429)
            second_err.exception.close()

            ledger = proxy_state.read_usage("loop-sample")
            self.assertTrue(ledger["loopAborted"])
            self.assertEqual(ledger["calls"], 1)
        finally:
            for srv in (proxy_srv, upstream_srv):
                srv.shutdown()
                srv.server_close()

    def test_orchestrator_fails_closed_when_docker_is_unavailable(self) -> None:
        pwsh = shutil.which("pwsh") or shutil.which("powershell")
        if not pwsh:
            self.skipTest("当前环境未找到 PowerShell")
        script = SANDBOX_DIR / "Invoke-AgentSandboxEval.ps1"
        manifest_file = SANDBOX_DIR / "examples" / "mock-agent" / "hub-agent-sandbox.yaml"
        python_dir = str(Path(sys.executable).resolve().parent)
        sys_root = os.environ.get("SYSTEMROOT", r"C:\Windows")
        env = dict(os.environ)
        env["PATH"] = os.pathsep.join([python_dir, str(Path(sys_root) / "System32")])
        env["PYTHON_EXE"] = sys.executable
        proc = subprocess.run(
            [pwsh, "-NoProfile", "-File", str(script), "-ManifestPath", str(manifest_file)],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=20.0,
            check=False,
        )
        self.assertNotEqual(proc.returncode, 0)
        combined = (proc.stdout + proc.stderr).decode("utf-8", errors="replace")
        self.assertIn("SANDBOX_UNAVAILABLE", combined)


if __name__ == "__main__":
    unittest.main()

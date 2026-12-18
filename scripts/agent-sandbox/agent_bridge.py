"""开源 Agent 容器内标准化 HTTP 桥接层：提供每题独立临时工作区、超时隔离与代理 Token/轨迹归并。"""

from __future__ import annotations

import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

MAX_REQUEST_BYTES = 512 * 1024
MAX_SUBPROCESS_OUTPUT = 1024 * 1024

_PYTHON_RUNNER = """
import importlib, inspect, json, os, sys
req = json.loads(sys.stdin.buffer.read().decode("utf-8"))
module_name, func_name = req["entry"].split(":", 1)
mod = importlib.import_module(module_name)
fn = getattr(mod, func_name)
sig = inspect.signature(fn)
payload = req["payload"]
workdir = req["workdir"]
if len(sig.parameters) >= 2:
    result = fn(payload, workdir)
elif len(sig.parameters) == 1:
    param = next(iter(sig.parameters.values()))
    if param.name in ("prompt", "query", "question") and isinstance(payload, dict):
        result = fn(str(payload.get("prompt") or payload.get("question") or ""))
    else:
        result = fn(payload)
else:
    result = fn()
if isinstance(result, str):
    out = {"text": result}
elif isinstance(result, dict):
    out = result
else:
    out = {"text": str(result)}
sys.stdout.buffer.write(json.dumps(out, ensure_ascii=False).encode("utf-8"))
sys.stdout.buffer.flush()
"""


@dataclass(frozen=True)
class BridgeConfig:
    """Agent 桥接服务配置。"""

    entry_type: str
    entry: str
    agent_root: str
    proxy_base_url: str
    sandbox_llm_token: str
    proxy_internal_token: str
    sample_timeout_seconds: float = 120.0
    local_http_url: str | None = None
    temp_parent: str | None = None


class AgentBridgeRunner:
    """执行单条评测样本并合并受控 LLM 代理账本。"""

    def __init__(self, config: BridgeConfig) -> None:
        if config.entry_type not in ("python-callable", "cli", "http"):
            raise ValueError("不支持的 entry_type")
        self.config = config

    def execute_sample(self, payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        run_id = f"run-{uuid.uuid4().hex}"
        workdir = tempfile.mkdtemp(prefix=f"hub-sample-{run_id[:12]}-", dir=self.config.temp_parent)
        try:
            scoped_openai_url = f"{self.config.proxy_base_url.rstrip('/')}/s/{run_id}/v1"
            child_env = self._sanitized_child_env(scoped_openai_url, workdir)
            if self.config.entry_type == "python-callable":
                raw = self._run_python_callable(payload, workdir, child_env)
            elif self.config.entry_type == "cli":
                raw = self._run_cli(payload, workdir, child_env)
            else:
                raw = self._run_http(payload, run_id)
        except subprocess.TimeoutExpired:
            self._pop_proxy_usage(run_id)
            return 504, {"error": "AGENT_SAMPLE_TIMEOUT"}
        except RuntimeError as err:
            self._pop_proxy_usage(run_id)
            return 502, {"error": str(err)}
        finally:
            shutil.rmtree(workdir, ignore_errors=True)

        proxy_report = self._pop_proxy_usage(run_id)
        return 200, self._merge_output(raw, proxy_report)

    def _sanitized_child_env(self, scoped_openai_url: str, workdir: str) -> dict[str, str]:
        # 剥离桥接层持有的内部管理令牌，防止不可信 Agent 子进程读取或伪造代理账本。
        allowed_keys = ("PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "LANG", "LC_ALL", "VIRTUAL_ENV")
        env = {k: os.environ[k] for k in allowed_keys if k in os.environ}
        existing_py = os.environ.get("PYTHONPATH", "")
        env["PYTHONPATH"] = (
            f"{self.config.agent_root}{os.pathsep}{existing_py}"
            if existing_py
            else self.config.agent_root
        )
        env["HOME"] = workdir
        env["TMPDIR"] = workdir
        env["TEMP"] = workdir
        env["TMP"] = workdir
        env["HUB_SAMPLE_WORKDIR"] = workdir
        env["OPENAI_BASE_URL"] = scoped_openai_url
        env["OPENAI_API_BASE"] = scoped_openai_url
        env["OPENAI_API_KEY"] = self.config.sandbox_llm_token
        env["PYTHONDONTWRITEBYTECODE"] = "1"
        env["PYTHONUTF8"] = "1"
        env["PYTHONIOENCODING"] = "utf-8"
        return env

    def _run_python_callable(
        self, payload: dict[str, Any], workdir: str, env: dict[str, str]
    ) -> dict[str, Any]:
        stdin_bytes = json.dumps(
            {"entry": self.config.entry, "payload": payload, "workdir": workdir},
            ensure_ascii=False,
        ).encode("utf-8")
        completed = subprocess.run(
            [sys.executable, "-B", "-c", _PYTHON_RUNNER],
            input=stdin_bytes,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            cwd=workdir,
            env=env,
            timeout=self.config.sample_timeout_seconds,
            check=False,
        )
        return self._decode_process_output(completed)

    def _run_cli(
        self, payload: dict[str, Any], workdir: str, env: dict[str, str]
    ) -> dict[str, Any]:
        argv = shlex.split(self.config.entry)
        completed = subprocess.run(
            argv,
            input=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            cwd=workdir,
            env=env,
            timeout=self.config.sample_timeout_seconds,
            check=False,
        )
        return self._decode_process_output(completed)

    def _decode_process_output(self, completed: subprocess.CompletedProcess[bytes]) -> dict[str, Any]:
        if completed.returncode != 0:
            raise RuntimeError("AGENT_PROCESS_FAILED")
        if len(completed.stdout) > MAX_SUBPROCESS_OUTPUT:
            raise RuntimeError("AGENT_OUTPUT_TOO_LARGE")
        text = completed.stdout.decode("utf-8", errors="replace").strip()
        if not text:
            raise RuntimeError("AGENT_EMPTY_OUTPUT")
        try:
            parsed = json.loads(text)
            if isinstance(parsed, dict):
                return parsed
        except json.JSONDecodeError:
            pass
        return {"text": text}

    def _run_http(self, payload: dict[str, Any], run_id: str) -> dict[str, Any]:
        if not self.config.local_http_url:
            raise RuntimeError("AGENT_HTTP_URL_MISSING")
        req = urllib.request.Request(
            self.config.local_http_url,
            data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json",
                "X-Hub-Sample-Id": run_id,
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=self.config.sample_timeout_seconds) as resp:
                raw = resp.read(MAX_SUBPROCESS_OUTPUT + 1)
                if len(raw) > MAX_SUBPROCESS_OUTPUT:
                    raise RuntimeError("AGENT_OUTPUT_TOO_LARGE")
                parsed = json.loads(raw.decode("utf-8"))
                if not isinstance(parsed, dict):
                    raise RuntimeError("AGENT_INVALID_JSON")
                return parsed
        except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError) as exc:
            raise RuntimeError("AGENT_HTTP_FAILED") from exc

    def _pop_proxy_usage(self, run_id: str) -> dict[str, Any]:
        url = f"{self.config.proxy_base_url.rstrip('/')}/internal/usage/{run_id}"
        req = urllib.request.Request(
            url,
            headers={"X-Hub-Internal-Token": self.config.proxy_internal_token},
            method="DELETE",
        )
        try:
            with urllib.request.urlopen(req, timeout=5.0) as resp:
                return json.loads(resp.read(262144).decode("utf-8"))
        except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError):
            return {
                "calls": 0,
                "loopAborted": False,
                "usage": {
                    "inputTokens": 0,
                    "outputTokens": 0,
                    "totalTokens": 0,
                    "usageComplete": False,
                },
                "llmTrace": [],
            }

    def _merge_output(self, agent_out: dict[str, Any], proxy_report: dict[str, Any]) -> dict[str, Any]:
        answer = agent_out.get("text")
        if answer is None:
            answer = agent_out.get("answer", agent_out.get("value", ""))
        trace: list[dict[str, Any]] = []
        for key in ("trace", "tool_calls"):
            items = agent_out.get(key)
            if isinstance(items, list):
                trace.extend(item for item in items if isinstance(item, dict))
        if not trace and isinstance(proxy_report.get("llmTrace"), list):
            trace.extend(item for item in proxy_report["llmTrace"] if isinstance(item, dict))

        contexts = agent_out.get("retrieved_contexts")
        result: dict[str, Any] = {
            "text": str(answer),
            "trace": trace[:256],
            "usage": proxy_report.get(
                "usage",
                {
                    "inputTokens": 0,
                    "outputTokens": 0,
                    "totalTokens": 0,
                    "usageComplete": False,
                },
            ),
            "llmCalls": proxy_report.get("calls", 0),
            "loopAborted": bool(proxy_report.get("loopAborted", False)),
        }
        if isinstance(contexts, list):
            result["retrieved_contexts"] = contexts
        return result


def create_bridge_server(host: str, port: int, runner: AgentBridgeRunner) -> ThreadingHTTPServer:
    """构建面向 hub-eval-engine AgentTraceSutAdapter 的容器内 HTTP 桥接服务器。"""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args: Any) -> None:  # noqa: A003
            return

        def do_GET(self) -> None:  # noqa: N802
            if self.path == "/health":
                self._send_json(200, {"status": "UP"})
                return
            self._send_json(404, {"error": "NOT_FOUND"})

        def do_POST(self) -> None:  # noqa: N802
            if self.path != "/predict":
                self._send_json(404, {"error": "NOT_FOUND"})
                return
            length = int(self.headers.get("Content-Length") or "-1")
            if length <= 0 or length > MAX_REQUEST_BYTES:
                self._send_json(413, {"error": "PAYLOAD_TOO_LARGE"})
                return
            try:
                payload = json.loads(self.rfile.read(length).decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._send_json(400, {"error": "INVALID_JSON"})
                return
            if not isinstance(payload, dict):
                self._send_json(400, {"error": "INVALID_PAYLOAD"})
                return
            status, body = runner.execute_sample(payload)
            self._send_json(status, body)

        def _send_json(self, status: int, body: dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    return ThreadingHTTPServer((host, port), Handler)


def main() -> int:
    runner = AgentBridgeRunner(
        BridgeConfig(
            entry_type=os.environ["HUB_AGENT_ENTRY_TYPE"],
            entry=os.environ["HUB_AGENT_ENTRY"],
            agent_root=os.environ.get("HUB_AGENT_ROOT", "/workspace/repo"),
            proxy_base_url=os.environ["HUB_LLM_PROXY_URL"],
            sandbox_llm_token=os.environ["HUB_SANDBOX_LLM_TOKEN"],
            proxy_internal_token=os.environ["HUB_PROXY_INTERNAL_TOKEN"],
            sample_timeout_seconds=float(os.environ.get("HUB_SAMPLE_TIMEOUT_SECONDS", "120")),
            local_http_url=os.environ.get("HUB_AGENT_LOCAL_HTTP_URL") or None,
        )
    )
    host = os.environ.get("HUB_BRIDGE_BIND", "0.0.0.0")
    port = int(os.environ.get("HUB_BRIDGE_PORT", "8080"))
    server = create_bridge_server(host, port, runner)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

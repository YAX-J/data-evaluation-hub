"""受控大模型出站代理：隔离真实 API Key、按样本统计多轮 Token/工具轨迹并实施防死循环熔断。"""

from __future__ import annotations

import hmac
import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
from collections import OrderedDict
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

MAX_REQUEST_BYTES = 1024 * 1024
MAX_RESPONSE_BYTES = 4 * 1024 * 1024
MAX_TRACKED_SAMPLES = 4096
SAMPLE_PATH_RE = re.compile(r"^/s/([A-Za-z0-9._:-]{1,128})/v1/chat/completions$")
USAGE_PATH_RE = re.compile(r"^/internal/usage/([A-Za-z0-9._:-]{1,128})$")


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """禁止任何上游 3xx 重定向，防止通过重定向绕过白名单端点。"""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: ANN001
        raise urllib.error.HTTPError(req.full_url, code, "Redirect forbidden", headers, fp)


@dataclass
class SampleLedger:
    """单题多轮大模型调用计量与工具调用轨迹账本。"""

    input_tokens: int = 0
    output_tokens: int = 0
    calls: int = 0
    usage_complete: bool = True
    loop_aborted: bool = False
    llm_trace: list[dict[str, Any]] = field(default_factory=list)

    def snapshot(self) -> dict[str, Any]:
        return {
            "calls": self.calls,
            "loopAborted": self.loop_aborted,
            "usage": {
                "inputTokens": self.input_tokens,
                "outputTokens": self.output_tokens,
                "totalTokens": self.input_tokens + self.output_tokens,
                "usageComplete": self.usage_complete and self.calls > 0,
            },
            "llmTrace": list(self.llm_trace),
        }


@dataclass(frozen=True)
class ProxyConfig:
    """受控 LLM 代理运行配置。"""

    upstream_url: str
    upstream_api_key: str
    sandbox_token: str
    internal_token: str
    allowed_model: str | None = None
    max_calls_per_sample: int = 15
    max_tokens_per_sample: int = 32000
    upstream_timeout_seconds: float = 90.0
    agent_bridge_url: str | None = None
    agent_timeout_seconds: float = 135.0


class LlmProxyState:
    """线程安全的按题计量与熔断状态机。"""

    def __init__(self, config: ProxyConfig) -> None:
        if not config.sandbox_token or len(config.sandbox_token) < 16:
            raise ValueError("sandbox_token 长度至少 16 位")
        if not config.internal_token or len(config.internal_token) < 16:
            raise ValueError("internal_token 长度至少 16 位")
        if config.sandbox_token == config.internal_token:
            raise ValueError("沙箱令牌与内部管理令牌必须分离")
        if not (
            config.upstream_url.startswith("http://") or config.upstream_url.startswith("https://")
        ):
            raise ValueError("upstream_url 必须为 HTTP(S) 地址")
        self.config = config
        self._lock = threading.Lock()
        self._ledgers: OrderedDict[str, SampleLedger] = OrderedDict()
        self._opener = urllib.request.build_opener(_NoRedirectHandler)

    def verify_sandbox_bearer(self, header: str | None) -> bool:
        if not header or not header.startswith("Bearer "):
            return False
        presented = header[7:].strip()
        return hmac.compare_digest(presented.encode("utf-8"), self.config.sandbox_token.encode("utf-8"))

    def verify_internal_token(self, header: str | None) -> bool:
        if not header:
            return False
        return hmac.compare_digest(header.strip().encode("utf-8"), self.config.internal_token.encode("utf-8"))

    def check_and_reserve_call(self, sample_id: str) -> tuple[bool, str]:
        with self._lock:
            ledger = self._get_or_create(sample_id)
            if ledger.calls >= self.config.max_calls_per_sample:
                ledger.loop_aborted = True
                return False, "SAMPLE_MAX_CALLS_EXCEEDED"
            if (ledger.input_tokens + ledger.output_tokens) >= self.config.max_tokens_per_sample:
                ledger.loop_aborted = True
                return False, "SAMPLE_TOKEN_BUDGET_EXCEEDED"
            ledger.calls += 1
            return True, ""

    def record_response(
        self, sample_id: str, parsed: dict[str, Any] | None, latency_ms: int, failed: bool
    ) -> None:
        with self._lock:
            ledger = self._get_or_create(sample_id)
            if failed or not isinstance(parsed, dict):
                ledger.usage_complete = False
                ledger.llm_trace.append(
                    {"name": "llm.chat", "status": "error", "latencyMs": latency_ms}
                )
                return

            usage = parsed.get("usage")
            if (
                isinstance(usage, dict)
                and isinstance(usage.get("prompt_tokens"), int)
                and not isinstance(usage.get("prompt_tokens"), bool)
                and isinstance(usage.get("completion_tokens"), int)
                and not isinstance(usage.get("completion_tokens"), bool)
                and usage["prompt_tokens"] >= 0
                and usage["completion_tokens"] >= 0
            ):
                ledger.input_tokens += usage["prompt_tokens"]
                ledger.output_tokens += usage["completion_tokens"]
            else:
                ledger.usage_complete = False

            choices = parsed.get("choices")
            if isinstance(choices, list) and choices and isinstance(choices[0], dict):
                message = choices[0].get("message")
                if isinstance(message, dict) and isinstance(message.get("tool_calls"), list):
                    for call in message["tool_calls"][:32]:
                        if not isinstance(call, dict):
                            continue
                        fn = call.get("function") if isinstance(call.get("function"), dict) else {}
                        name = str(fn.get("name") or call.get("name") or "").strip()[:128]
                        raw_args = fn.get("arguments")
                        args_value: Any = {}
                        if isinstance(raw_args, str):
                            try:
                                args_value = json.loads(raw_args) if raw_args.strip() else {}
                            except json.JSONDecodeError:
                                args_value = raw_args[:2048]
                        elif isinstance(raw_args, dict):
                            args_value = raw_args
                        if name and len(ledger.llm_trace) < 128:
                            ledger.llm_trace.append(
                                {
                                    "name": name,
                                    "arguments": args_value,
                                    "status": "ok",
                                    "source": "llm_tool_call",
                                }
                            )

    def read_usage(self, sample_id: str, pop: bool = False) -> dict[str, Any]:
        with self._lock:
            ledger = self._ledgers.pop(sample_id, None) if pop else self._ledgers.get(sample_id)
            if ledger is None:
                return {
                    "calls": 0,
                    "loopAborted": False,
                    "usage": {
                        "inputTokens": 0,
                        "outputTokens": 0,
                        "totalTokens": 0,
                        "usageComplete": True,
                    },
                    "llmTrace": [],
                }
            return ledger.snapshot()

    def forward_chat(self, payload: dict[str, Any]) -> tuple[int, bytes]:
        outbound = dict(payload)
        if outbound.get("stream") is True:
            # 代理统一转为结构化非流式计费，保证开源 Agent 多轮调用的 usage 可精确审计。
            outbound["stream"] = False
            outbound.pop("stream_options", None)
        if self.config.allowed_model:
            outbound["model"] = self.config.allowed_model

        target = self.config.upstream_url.rstrip("/") + "/chat/completions"
        headers = {"Content-Type": "application/json", "Accept": "application/json"}
        if self.config.upstream_api_key:
            headers["Authorization"] = f"Bearer {self.config.upstream_api_key}"

        req = urllib.request.Request(
            target,
            data=json.dumps(outbound).encode("utf-8"),
            headers=headers,
            method="POST",
        )
        try:
            with self._opener.open(req, timeout=self.config.upstream_timeout_seconds) as resp:
                body = resp.read(MAX_RESPONSE_BYTES + 1)
                if len(body) > MAX_RESPONSE_BYTES:
                    return 502, b'{"error":{"code":"UPSTREAM_TOO_LARGE"}}'
                return resp.status, body
        except urllib.error.HTTPError as err:
            return err.code, b'{"error":{"code":"UPSTREAM_HTTP_ERROR"}}'
        except (urllib.error.URLError, TimeoutError, OSError):
            return 502, b'{"error":{"code":"UPSTREAM_UNREACHABLE"}}'

    def check_agent_health(self) -> tuple[int, dict[str, Any]]:
        if not self.config.agent_bridge_url:
            return 200, {"status": "UP"}
        target = self.config.agent_bridge_url.rstrip("/") + "/health"
        req = urllib.request.Request(target, headers={"Accept": "application/json"}, method="GET")
        try:
            with self._opener.open(req, timeout=3.0) as resp:
                body = json.loads(resp.read(65536).decode("utf-8"))
                if resp.status == 200 and isinstance(body, dict) and body.get("status") == "UP":
                    return 200, {"status": "UP"}
        except (urllib.error.URLError, TimeoutError, OSError, ValueError):
            pass
        return 503, {"status": "STARTING"}

    def forward_agent_predict(self, raw_body: bytes) -> tuple[int, bytes]:
        if not self.config.agent_bridge_url:
            return 404, b'{"error":"AGENT_BRIDGE_NOT_CONFIGURED"}'
        target = self.config.agent_bridge_url.rstrip("/") + "/predict"
        req = urllib.request.Request(
            target,
            data=raw_body,
            headers={"Content-Type": "application/json; charset=utf-8", "Accept": "application/json"},
            method="POST",
        )
        try:
            with self._opener.open(req, timeout=self.config.agent_timeout_seconds) as resp:
                body = resp.read(MAX_RESPONSE_BYTES + 1)
                if len(body) > MAX_RESPONSE_BYTES:
                    return 502, b'{"error":"AGENT_RESPONSE_TOO_LARGE"}'
                return resp.status, body
        except urllib.error.HTTPError as err:
            err_body = err.read(65536) if err.fp else b'{"error":"AGENT_HTTP_ERROR"}'
            err.close()
            return err.code, err_body or b'{"error":"AGENT_HTTP_ERROR"}'
        except (urllib.error.URLError, TimeoutError, OSError):
            return 502, b'{"error":"AGENT_UNREACHABLE"}'

    def _get_or_create(self, sample_id: str) -> SampleLedger:
        if sample_id in self._ledgers:
            self._ledgers.move_to_end(sample_id)
            return self._ledgers[sample_id]
        while len(self._ledgers) >= MAX_TRACKED_SAMPLES:
            self._ledgers.popitem(last=False)
        ledger = SampleLedger()
        self._ledgers[sample_id] = ledger
        return ledger


def create_proxy_server(host: str, port: int, state: LlmProxyState) -> ThreadingHTTPServer:
    """构建绑定指定状态的受控 LLM 代理 HTTP 服务器实例。"""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args: Any) -> None:  # noqa: A003
            # 禁止默认访问日志打印样本路径或请求摘要。
            return

        def do_GET(self) -> None:  # noqa: N802
            if self.path == "/health":
                code, payload = state.check_agent_health()
                self._send_json(code, payload)
                return
            match = USAGE_PATH_RE.fullmatch(self.path)
            if match:
                if not state.verify_internal_token(self.headers.get("X-Hub-Internal-Token")):
                    self._send_json(401, {"error": "UNAUTHORIZED"})
                    return
                self._send_json(200, state.read_usage(match.group(1), pop=False))
                return
            self._send_json(404, {"error": "NOT_FOUND"})

        def do_DELETE(self) -> None:  # noqa: N802
            match = USAGE_PATH_RE.fullmatch(self.path)
            if not match:
                self._send_json(404, {"error": "NOT_FOUND"})
                return
            if not state.verify_internal_token(self.headers.get("X-Hub-Internal-Token")):
                self._send_json(401, {"error": "UNAUTHORIZED"})
                return
            self._send_json(200, state.read_usage(match.group(1), pop=True))

        def do_POST(self) -> None:  # noqa: N802
            if self.path == "/predict" and state.config.agent_bridge_url:
                length = int(self.headers.get("Content-Length") or "-1")
                if length <= 0 or length > MAX_REQUEST_BYTES:
                    self._send_json(413, {"error": "PAYLOAD_TOO_LARGE"})
                    return
                raw_req = self.rfile.read(length)
                status, resp_bytes = state.forward_agent_predict(raw_req)
                if (
                    state.config.upstream_api_key
                    and state.config.upstream_api_key.encode("utf-8") in resp_bytes
                ):
                    self._send_json(502, {"error": {"code": "SECRET_ECHO_BLOCKED"}})
                    return
                self._send_raw(status, resp_bytes)
                return

            sample_id: str | None = None
            match = SAMPLE_PATH_RE.fullmatch(self.path)
            if match:
                sample_id = match.group(1)
            elif self.path == "/v1/chat/completions":
                header_id = (self.headers.get("X-Hub-Sample-Id") or "default").strip()
                if re.fullmatch(r"[A-Za-z0-9._:-]{1,128}", header_id):
                    sample_id = header_id
            if sample_id is None:
                self._send_json(404, {"error": "NOT_FOUND"})
                return

            if not state.verify_sandbox_bearer(self.headers.get("Authorization")):
                self._send_json(401, {"error": {"code": "SANDBOX_AUTH_INVALID"}})
                return

            length = int(self.headers.get("Content-Length") or "-1")
            if length <= 0 or length > MAX_REQUEST_BYTES:
                self._send_json(413, {"error": {"code": "PAYLOAD_TOO_LARGE"}})
                return
            raw_body = self.rfile.read(length)
            try:
                payload = json.loads(raw_body.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._send_json(400, {"error": {"code": "INVALID_JSON"}})
                return
            if not isinstance(payload, dict):
                self._send_json(400, {"error": {"code": "INVALID_PAYLOAD"}})
                return

            allowed, reason = state.check_and_reserve_call(sample_id)
            if not allowed:
                self._send_json(429, {"error": {"code": reason, "message": "Sample budget exceeded"}})
                return

            started = time.monotonic()
            status, response_bytes = state.forward_chat(payload)
            latency_ms = int((time.monotonic() - started) * 1000)
            parsed: dict[str, Any] | None = None
            if 200 <= status < 300:
                try:
                    decoded = json.loads(response_bytes.decode("utf-8"))
                    if isinstance(decoded, dict):
                        parsed = decoded
                except (UnicodeDecodeError, json.JSONDecodeError):
                    parsed = None
            state.record_response(sample_id, parsed, latency_ms, failed=(parsed is None))
            if state.config.upstream_api_key and state.config.upstream_api_key.encode("utf-8") in response_bytes:
                self._send_json(502, {"error": {"code": "SECRET_ECHO_BLOCKED"}})
                return
            self._send_raw(status, response_bytes)

        def _send_json(self, status: int, body: dict[str, Any]) -> None:
            self._send_raw(status, json.dumps(body, ensure_ascii=False).encode("utf-8"))

        def _send_raw(self, status: int, raw: bytes) -> None:
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    return ThreadingHTTPServer((host, port), Handler)


def main() -> int:
    config = ProxyConfig(
        upstream_url=os.environ["HUB_LLM_UPSTREAM_URL"],
        upstream_api_key=os.environ.get("HUB_LLM_UPSTREAM_API_KEY", ""),
        sandbox_token=os.environ["HUB_SANDBOX_LLM_TOKEN"],
        internal_token=os.environ["HUB_PROXY_INTERNAL_TOKEN"],
        allowed_model=os.environ.get("HUB_LLM_ALLOWED_MODEL") or None,
        max_calls_per_sample=int(os.environ.get("HUB_MAX_CALLS_PER_SAMPLE", "15")),
        max_tokens_per_sample=int(os.environ.get("HUB_MAX_TOKENS_PER_SAMPLE", "32000")),
        agent_bridge_url=os.environ.get("HUB_AGENT_BRIDGE_URL") or None,
        agent_timeout_seconds=float(os.environ.get("HUB_AGENT_TIMEOUT_SECONDS", "135")),
    )
    host = os.environ.get("HUB_PROXY_BIND", "0.0.0.0")
    port = int(os.environ.get("HUB_PROXY_PORT", "18080"))
    server = create_proxy_server(host, port, LlmProxyState(config))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""开源 Agent 沙箱声明式清单解析、安全边界校验与 Hub SUT 配置导出工具。"""

from __future__ import annotations

import argparse
import json
import re
import shlex
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

SHA_RE = re.compile(r"^[0-9a-f]{40}$")
CALLABLE_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_.]*:[A-Za-z_][A-Za-z0-9_]*$")
MEMORY_RE = re.compile(r"^([1-9][0-9]{0,4})(m|g)$", re.IGNORECASE)
NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
FORBIDDEN_SHELL_TOKENS = ("&&", "||", ";", "|", "`", "$(", ">", "<", "\n", "\r")


class ManifestValidationError(ValueError):
    """清单字段违反沙箱安全或格式约束时抛出。"""


@dataclass(frozen=True)
class RuntimeSpec:
    """容器运行期入口声明。"""

    entry_type: str
    entry: str
    dockerfile: str | None
    base_image: str
    install_cmd: str | None
    port: int
    health_path: str
    sample_timeout_seconds: int
    oci_runtime: str = "default"


@dataclass(frozen=True)
class ResourceSpec:
    """容器隔离配额。"""

    cpus: float
    memory: str
    memory_mb: int
    pids_limit: int
    ttl_minutes: int


@dataclass(frozen=True)
class LlmProxySpec:
    """受控大模型出站代理与防死循环熔断策略。"""

    upstream_url: str
    model: str
    max_calls_per_sample: int
    max_tokens_per_sample: int


@dataclass(frozen=True)
class AgentSandboxManifest:
    """经过校验的开源 Agent 沙箱不可变清单。"""

    name: str
    repo: str
    commit_sha: str
    runtime: RuntimeSpec
    resources: ResourceSpec
    llm_proxy: LlmProxySpec

    def to_sut_registration(self, host_port: int) -> dict[str, Any]:
        """生成可直接提交给 Hub 的 agent-trace SUT 注册请求体。"""
        if host_port < 1024 or host_port > 65535:
            raise ManifestValidationError("宿主机映射端口必须在 1024..65535 之间")
        return {
            "name": self.name,
            "version": self.commit_sha,
            "adapterId": "agent-trace",
            "endpoint": f"http://127.0.0.1:{host_port}/predict",
            "config": {
                "usageMapping": {
                    "inputTokens": "$.usage.inputTokens",
                    "outputTokens": "$.usage.outputTokens",
                    "totalTokens": "$.usage.totalTokens",
                    "usageComplete": "$.usage.usageComplete",
                }
            },
        }


def parse_simple_yaml_or_json(content: str) -> dict[str, Any]:
    """在不依赖第三方库的前提下解析 JSON 或两层受控缩进 YAML。"""
    stripped = content.strip()
    if not stripped:
        raise ManifestValidationError("清单内容为空")
    if stripped.startswith("{"):
        try:
            parsed = json.loads(stripped)
        except json.JSONDecodeError as exc:
            raise ManifestValidationError("JSON 清单格式不合法") from exc
        if not isinstance(parsed, dict):
            raise ManifestValidationError("清单根节点必须为对象")
        return parsed

    root: dict[str, Any] = {}
    current_section: dict[str, Any] | None = None
    for raw_line in content.splitlines():
        line = _strip_comment(raw_line)
        if not line.strip():
            continue
        indent = len(line) - len(line.lstrip(" "))
        if "\t" in line[:indent]:
            raise ManifestValidationError("YAML 缩进禁止使用 Tab")
        key, sep, raw_val = line.strip().partition(":")
        if not sep or not key.strip():
            raise ManifestValidationError("YAML 行缺少键值分隔符")
        key = key.strip()
        val_text = raw_val.strip()
        if indent == 0:
            if not val_text:
                section: dict[str, Any] = {}
                root[key] = section
                current_section = section
            else:
                root[key] = _parse_scalar(val_text)
                current_section = None
        elif indent in (2, 4):
            if current_section is None:
                raise ManifestValidationError("YAML 子字段缺少父级块")
            if not val_text:
                raise ManifestValidationError("仅支持两层键值结构")
            current_section[key] = _parse_scalar(val_text)
        else:
            raise ManifestValidationError("不支持的 YAML 缩进层级")
    return root


def _strip_comment(line: str) -> str:
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if idx == 0 or line[idx - 1].isspace():
                return line[:idx]
    return line


def _parse_scalar(text: str) -> Any:
    if (text.startswith('"') and text.endswith('"')) or (
        text.startswith("'") and text.endswith("'")
    ):
        return text[1:-1]
    lower = text.lower()
    if lower == "true":
        return True
    if lower == "false":
        return False
    if lower in ("null", "none", "~"):
        return None
    if re.fullmatch(r"[-+]?[0-9]+", text):
        return int(text)
    if re.fullmatch(r"[-+]?[0-9]+\.[0-9]+", text):
        return float(text)
    return text


def parse_memory_mb(raw: Any) -> tuple[str, int]:
    """解析内存限额字符串（如 512m、2g）并检查范围 256MB..16384MB。"""
    if isinstance(raw, int):
        mb = raw
        normalized = f"{mb}m"
    elif isinstance(raw, str):
        match = MEMORY_RE.fullmatch(raw.strip())
        if not match:
            raise ManifestValidationError("内存格式须为 <整数>m 或 <整数>g")
        amount = int(match.group(1))
        unit = match.group(2).lower()
        mb = amount * 1024 if unit == "g" else amount
        normalized = f"{amount}{unit}"
    else:
        raise ManifestValidationError("内存配额类型无效")
    if mb < 256 or mb > 16384:
        raise ManifestValidationError("内存配额须在 256m 至 16g 之间")
    return normalized, mb


def validate_manifest(data: dict[str, Any]) -> AgentSandboxManifest:
    """校验清单字典并返回不可变配置对象。"""
    if not isinstance(data, dict):
        raise ManifestValidationError("清单必须为对象")

    repo = data.get("repo")
    if not isinstance(repo, str) or not repo.strip() or len(repo) > 512:
        raise ManifestValidationError("缺少有效的 repo 地址")
    repo = repo.strip()
    if any(ch in repo for ch in ("\n", "\r", "\x00", " ")):
        raise ManifestValidationError("repo 地址包含非法空白或控制字符")

    name = str(data.get("name") or Path(repo.rstrip("/")).stem or "open-agent").strip()
    if not NAME_RE.fullmatch(name):
        raise ManifestValidationError("name 仅允许字母、数字、点、下划线和连字符（1..64）")

    commit_sha = data.get("commitSha")
    if not isinstance(commit_sha, str) or not SHA_RE.fullmatch(commit_sha.strip()):
        raise ManifestValidationError("commitSha 必须为固定的 40 位小写十六进制提交号")
    commit_sha = commit_sha.strip()

    raw_runtime = data.get("runtime")
    if not isinstance(raw_runtime, dict):
        raise ManifestValidationError("缺少 runtime 配置段")
    entry_type = str(raw_runtime.get("entryType", "")).strip()
    if entry_type not in ("http", "python-callable", "cli"):
        raise ManifestValidationError("entryType 仅支持 http、python-callable 或 cli")

    entry = raw_runtime.get("entry")
    if not isinstance(entry, str) or not entry.strip() or len(entry) > 512:
        raise ManifestValidationError("缺少有效的 runtime.entry")
    entry = entry.strip()
    if entry_type == "python-callable":
        if not CALLABLE_RE.fullmatch(entry):
            raise ManifestValidationError("python-callable 的 entry 须符合 module.path:callable 格式")
    else:
        if any(tok in entry for tok in FORBIDDEN_SHELL_TOKENS):
            raise ManifestValidationError("entry 禁止包含管道、重定向或子命令等 Shell 元字符")
        try:
            argv = shlex.split(entry)
        except ValueError as exc:
            raise ManifestValidationError("entry 参数引号不闭合") from exc
        if not argv:
            raise ManifestValidationError("entry 不能为空命令")

    dockerfile = raw_runtime.get("dockerfile")
    if dockerfile is not None:
        if not isinstance(dockerfile, str) or ".." in dockerfile or dockerfile.startswith(("/", "\\")):
            raise ManifestValidationError("dockerfile 必须为仓库内相对路径且禁止 .. 越界")
        dockerfile = dockerfile.strip() or None

    base_image = str(raw_runtime.get("baseImage") or "python:3.12-slim").strip()
    if not re.fullmatch(r"[A-Za-z0-9./_:@-]+", base_image):
        raise ManifestValidationError("baseImage 包含非法字符")

    install_cmd = raw_runtime.get("installCmd")
    if install_cmd is not None:
        if not isinstance(install_cmd, str) or len(install_cmd) > 512:
            raise ManifestValidationError("installCmd 长度不合法")
        if any(tok in install_cmd for tok in FORBIDDEN_SHELL_TOKENS):
            raise ManifestValidationError("installCmd 禁止包含复合 Shell 控制符")
        install_cmd = install_cmd.strip() or None

    port = _int_in_range(raw_runtime.get("port", 8080), 1024, 65535, "runtime.port")
    health_path = str(raw_runtime.get("healthPath", "/health")).strip()
    if not health_path.startswith("/") or len(health_path) > 128 or " " in health_path:
        raise ManifestValidationError("healthPath 必须以 / 开头且不含空白")
    timeout = _int_in_range(
        raw_runtime.get("sampleTimeoutSeconds", 120), 1, 600, "runtime.sampleTimeoutSeconds"
    )
    oci_runtime = str(raw_runtime.get("ociRuntime", "default")).strip()
    if oci_runtime not in ("default", "runsc"):
        raise ManifestValidationError("runtime.ociRuntime 仅支持 default 或 runsc")

    raw_resources = data.get("resources") or {}
    if not isinstance(raw_resources, dict):
        raise ManifestValidationError("resources 必须为对象")
    try:
        cpus = float(raw_resources.get("cpus", "2.0"))
    except (TypeError, ValueError) as exc:
        raise ManifestValidationError("resources.cpus 必须为数值") from exc
    if not (0.25 <= cpus <= 16.0):
        raise ManifestValidationError("resources.cpus 须在 0.25..16.0 之间")
    memory_str, memory_mb = parse_memory_mb(raw_resources.get("memory", "2g"))
    pids_limit = _int_in_range(raw_resources.get("pidsLimit", 128), 16, 512, "resources.pidsLimit")
    ttl_minutes = _int_in_range(raw_resources.get("ttlMinutes", 30), 1, 240, "resources.ttlMinutes")

    raw_proxy = data.get("llmProxy")
    if not isinstance(raw_proxy, dict):
        raise ManifestValidationError("缺少 llmProxy 配置段")
    upstream_url = str(raw_proxy.get("upstreamUrl", "")).strip()
    if not (upstream_url.startswith("http://") or upstream_url.startswith("https://")) or len(
        upstream_url
    ) > 512:
        raise ManifestValidationError("llmProxy.upstreamUrl 必须为有效的 HTTP(S) 地址")
    model = str(raw_proxy.get("model", "")).strip()
    if not model or len(model) > 128:
        raise ManifestValidationError("缺少 llmProxy.model")
    max_calls = _int_in_range(
        raw_proxy.get("maxCallsPerSample", 15), 1, 100, "llmProxy.maxCallsPerSample"
    )
    max_tokens = _int_in_range(
        raw_proxy.get("maxTokensPerSample", 32000), 64, 500000, "llmProxy.maxTokensPerSample"
    )

    return AgentSandboxManifest(
        name=name,
        repo=repo,
        commit_sha=commit_sha,
        runtime=RuntimeSpec(
            entry_type=entry_type,
            entry=entry,
            dockerfile=dockerfile,
            base_image=base_image,
            install_cmd=install_cmd,
            port=port,
            health_path=health_path,
            sample_timeout_seconds=timeout,
            oci_runtime=oci_runtime,
        ),
        resources=ResourceSpec(
            cpus=cpus,
            memory=memory_str,
            memory_mb=memory_mb,
            pids_limit=pids_limit,
            ttl_minutes=ttl_minutes,
        ),
        llm_proxy=LlmProxySpec(
            upstream_url=upstream_url,
            model=model,
            max_calls_per_sample=max_calls,
            max_tokens_per_sample=max_tokens,
        ),
    )


def load_manifest(path: str | Path) -> AgentSandboxManifest:
    """从磁盘文件加载并验证沙箱清单。"""
    content = Path(path).read_text(encoding="utf-8")
    return validate_manifest(parse_simple_yaml_or_json(content))


def _int_in_range(value: Any, low: int, high: int, field: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < low or value > high:
        raise ManifestValidationError(f"{field} 必须为 {low}..{high} 之间的整数")
    return value


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="校验开源 Agent 沙箱清单并导出 SUT 配置")
    parser.add_argument("--manifest", required=True, help="hub-agent-sandbox.yaml 路径")
    parser.add_argument("--host-port", type=int, default=18090, help="宿主机回环映射端口")
    parser.add_argument(
        "--emit-sut-request", action="store_true", help="输出 Hub SUT 注册请求 JSON"
    )
    args = parser.parse_args(argv)
    try:
        manifest = load_manifest(args.manifest)
        if args.emit_sut_request:
            print(json.dumps(manifest.to_sut_registration(args.host_port), ensure_ascii=False, indent=2))
        else:
            print(
                json.dumps(
                    {
                        "name": manifest.name,
                        "repo": manifest.repo,
                        "commitSha": manifest.commit_sha,
                        "entryType": manifest.runtime.entry_type,
                        "entry": manifest.runtime.entry,
                        "cpus": manifest.resources.cpus,
                        "memory": manifest.resources.memory,
                        "model": manifest.llm_proxy.model,
                    },
                    ensure_ascii=False,
                )
            )
        return 0
    except (OSError, ManifestValidationError) as exc:
        print(f"MANIFEST_INVALID: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

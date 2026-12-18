"""最小可运行开源工具调用 Agent 示例：使用标准环境变量 OPENAI_BASE_URL 调用模型并执行本地受控工具。"""

from __future__ import annotations

import json
import os
import urllib.request
from pathlib import Path
from typing import Any


def _call_openai_chat(messages: list[dict[str, Any]]) -> dict[str, Any]:
    base_url = os.environ["OPENAI_BASE_URL"].rstrip("/")
    api_key = os.environ["OPENAI_API_KEY"]
    req = urllib.request.Request(
        f"{base_url}/chat/completions",
        data=json.dumps(
            {
                "model": "mock-tool-model",
                "messages": messages,
                "tools": [
                    {
                        "type": "function",
                        "function": {
                            "name": "lookup_policy",
                            "parameters": {
                                "type": "object",
                                "properties": {"topic": {"type": "string"}},
                                "required": ["topic"],
                            },
                        },
                    }
                ],
            }
        ).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=15.0) as resp:
        return json.loads(resp.read().decode("utf-8"))


def solve(payload: dict[str, Any], workdir: str) -> dict[str, Any]:
    """执行两轮对话与一次本地工具查询，同时验证跨题工作目录隔离。"""
    scratch = Path(workdir) / "state.txt"
    existed_before = scratch.exists()
    scratch.write_text("touched", encoding="utf-8")

    question = str(payload.get("prompt") or payload.get("question") or "")
    messages: list[dict[str, Any]] = [{"role": "user", "content": question}]
    first = _call_openai_chat(messages)
    msg = first["choices"][0]["message"]
    tool_calls = msg.get("tool_calls") or []
    trace: list[dict[str, Any]] = []

    if tool_calls:
        call = tool_calls[0]
        fn = call.get("function") or {}
        args = json.loads(fn.get("arguments") or "{}")
        tool_output = f"Policy({args.get('topic', 'general')}): immutable-eval-split"
        trace.append({"name": fn.get("name", "lookup_policy"), "arguments": args, "status": "ok"})
        messages.append(msg)
        messages.append(
            {
                "role": "tool",
                "tool_call_id": call.get("id", "call-1"),
                "content": tool_output,
            }
        )
        second = _call_openai_chat(messages)
        final_text = second["choices"][0]["message"].get("content") or ""
    else:
        final_text = msg.get("content") or ""

    return {
        "text": final_text,
        "trace": trace,
        "workdirClean": not existed_before,
    }

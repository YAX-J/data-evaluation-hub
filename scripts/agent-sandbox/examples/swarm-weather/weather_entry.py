"""在隔离容器内运行 Swarm 原版天气示例，只允许调用本地天气工具。"""
import json
import os
from pathlib import Path

from examples.weather_agent.agents import get_weather, weather_agent
from openai import OpenAI
from swarm import Swarm


def solve(payload, workdir):
    """从实际的工具响应构造轨迹，拒绝仅有模型调用意图的预测。"""
    # 原生 JSONL 可能保留样本编号。只将问题发给模型，其他字段一律拒绝。
    if "prompt" not in payload or set(payload) - {"prompt", "id", "sampleId"}:
        raise ValueError("天气示例只接受问题和样本编号")
    assert "HUB_LLM_UPSTREAM_API_KEY" not in os.environ
    assert "HUB_PROXY_INTERNAL_TOKEN" not in os.environ
    marker = Path(workdir) / "sample.lock"
    marker.touch(exist_ok=False)
    weather_agent.functions = [get_weather]
    with OpenAI(timeout=10, max_retries=0) as client:
        response = Swarm(client=client).run(
            agent=weather_agent,
            messages=[{"role": "user", "content": payload["prompt"]}],
            max_turns=4,
        )
    trace = []
    for message in response.messages:
        if message["role"] == "tool":
            value = json.loads(message["content"])
            if message["tool_name"] != "get_weather" or value["temperature"] != "65":
                raise ValueError("天气工具执行异常")
            trace.append({"name": message["tool_name"], "arguments": {"location": value["location"]}, "status": "ok"})
    if not trace or response.messages[-1]["role"] != "assistant":
        raise ValueError("缺少已执行的天气工具或最终答复")
    return {"trace": trace, "text": response.messages[-1]["content"]}

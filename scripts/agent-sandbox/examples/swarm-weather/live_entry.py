"""Swarm 实时天气入口。模型自行选择工具和参数，最终答复保持原文。"""

import json
import urllib.request

from examples.weather_agent.agents import weather_agent
from openai import OpenAI
from swarm import Swarm


class WeatherSwarm(Swarm):
    """首轮保留 Swarm 的工具选择。收到工具响应后，仅约束最终输出的字段和类型。"""

    def get_chat_completion(self, agent, history, context_variables, model_override, stream, debug):
        if not history or history[-1]["role"] != "tool":
            return super().get_chat_completion(agent, history, context_variables, model_override, stream, debug)
        fields = {
            "city": {"type": "string"},
            "temp_c": {"type": "number"},
            "weather": {"type": "string"},
            "utc": {"type": "string"},
        }
        schema = {"type": "object", "properties": fields, "required": list(fields), "additionalProperties": False}
        return self.client.chat.completions.create(
            model=model_override or agent.model,
            messages=[{"role": "system", "content": agent.instructions}, *history],
            response_format={
                "type": "json_schema",
                "json_schema": {"name": "current_weather", "strict": True, "schema": schema},
            },
        )


def solve(payload):
    """只把问题发送给模型。每次工具执行由可信天气服务按本次请求编号关联。"""
    if set(payload) != {"prompt", "requestId"}:
        raise ValueError("实时天气输入字段不合法")
    trace = []

    def get_weather(location: str):
        """Get current weather for a city. Use just the English city name."""
        request = urllib.request.Request(
            "http://weather:8090/lookup",
            data=json.dumps({"city": location, "requestId": payload["requestId"]}).encode(),
            headers={"Content-Type": "application/json"},
        )
        with urllib.request.urlopen(request, timeout=6) as response:
            result = json.load(response)
        trace.append({"name": "get_weather", "arguments": {"location": location}, "status": "ok"})
        return json.dumps(result, ensure_ascii=False, separators=(",", ":"))

    weather_agent.functions = [get_weather]
    weather_agent.instructions = (
        "For a weather question use the available tool once. "
        "Then answer with only the JSON object returned by the tool. "
        "Preserve all fields, signs, decimals and UTC time. Do not use Markdown."
    )
    with OpenAI(timeout=10, max_retries=0) as client:
        result = WeatherSwarm(client=client).run(
            agent=weather_agent,
            messages=[{"role": "user", "content": payload["prompt"]}],
            max_turns=4,
        )
    last = result.messages[-1]
    if last["role"] != "assistant" or last.get("tool_calls"):
        raise ValueError("模型未生成最终答复")
    return {"text": last.get("content") or "", "trace": trace}

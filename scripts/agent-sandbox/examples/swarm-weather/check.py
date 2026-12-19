"""从回环代理入口校验限流、真实工具执行和合成用量。"""
import json
import os
import sys
import urllib.error
import urllib.request


def call(path, payload, token=""):
    request = urllib.request.Request(
        sys.argv[1] + path,
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + token},
    )
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(request, timeout=40) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        with error:
            return error.code, json.load(error)


if __name__ == "__main__":
    if not sys.argv[1].startswith("http://127.0.0.1:"):
        raise ValueError("验收代理必须绑定本机回环地址")
    path = "/s/limit/v1/chat/completions"
    body = {
        "messages": [{"role": "user", "content": "Weather in Paris?"}],
        "tools": [{"function": {"name": "get_weather"}}],
    }
    assert call(path, body)[0] == 401
    token = os.environ["HUB_SANDBOX_LLM_TOKEN"]
    assert [call(path, body, token)[0] for _ in range(3)] == [200, 200, 429]
    for city in ("Beijing", "Paris", "Tokyo"):
        payload = {"prompt": f"Weather in {city}?"}
        if city == "Paris":
            payload["id"] = "weather-paris"
        elif city == "Tokyo":
            payload["sampleId"] = "weather-tokyo"
        status, result = call("/predict", payload)
        assert status == 200 and result["text"] == city + " 65"
        assert result["llmCalls"] == 2 and not result["loopAborted"]
        assert result["usage"] == dict(inputTokens=30, outputTokens=20, totalTokens=50, usageComplete=True)
        assert result["trace"] == [{"name": "get_weather", "arguments": {"location": city}, "status": "ok"}]
        assert os.environ["HUB_LLM_UPSTREAM_API_KEY"] not in str(result)
        print(city, "get_weather OK", result["usage"])

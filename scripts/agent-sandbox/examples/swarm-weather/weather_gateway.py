"""三城验收专用的天气工具与独立核验入口。仅可信服务访问 Open-Meteo。"""

import http.client
import json
import math
import secrets
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlencode

CITIES = {"Beijing": (39.9042, 116.4074), "Paris": (48.8566, 2.3522), "Tokyo": (35.6762, 139.6503)}
QUESTIONS = {f"Weather in {city}?": city for city in CITIES}
# https://open-meteo.com/en/docs#weathervariables
CONDITIONS = {
    0: "clear", 1: "mainly clear", 2: "partly cloudy", 3: "overcast",
    45: "fog", 48: "rime fog", 51: "light drizzle", 53: "moderate drizzle", 55: "dense drizzle",
    56: "light freezing drizzle", 57: "dense freezing drizzle", 61: "slight rain", 63: "moderate rain",
    65: "heavy rain", 66: "light freezing rain", 67: "heavy freezing rain", 71: "slight snow",
    73: "moderate snow", 75: "heavy snow", 77: "snow grains", 80: "slight rain showers",
    81: "moderate rain showers", 82: "violent rain showers", 85: "slight snow showers",
    86: "heavy snow showers", 95: "thunderstorm", 96: "thunderstorm with slight hail",
    99: "thunderstorm with heavy hail",
}


def observation(city, data, fetched):
    """校验气象网格、单位和时效。上游缺数、过期或返回异常时禁止回退固定值。"""
    lat, lon = CITIES[city]
    if not (abs(data["latitude"] - lat) < 0.25 and abs(data["longitude"] - lon) < 0.25):
        raise ValueError("返回网格与请求城市不符")
    units = data["current_units"]
    if data["utc_offset_seconds"] != 0 or units["temperature_2m"] != "°C" or units["weather_code"] != "wmo code":
        raise ValueError("气象单位或时区不匹配")
    current = data["current"]
    instant = datetime.strptime(current["time"], "%Y-%m-%dT%H:%M").replace(tzinfo=timezone.utc)
    if not -60 <= (fetched - instant).total_seconds() <= 1800:
        raise ValueError("天气数据超出有效时间窗")
    temp = current["temperature_2m"]
    code = current["weather_code"]
    if type(temp) not in (float, int) or not math.isfinite(temp) or not -100 <= temp <= 70:
        raise ValueError("缺少有效气温")
    if type(code) is not int or code not in CONDITIONS:
        raise ValueError("未知天气代码")
    return {"city": city, "temp_c": temp, "weather": CONDITIONS[code], "utc": current["time"] + "Z"}


def unique_fields(items):
    """拒绝重复字段，防止后一项覆盖前一项错误。"""
    if len(dict(items)) != len(items):
        raise ValueError("重复字段")
    return dict(items)


def assess(city, calls, prediction):
    """用真实请求记录核对工具轨迹，独立比较最终答复，不读取模型自报的正确性。"""
    trace = prediction.get("trace")
    tool_ok = (
        len(calls) == 1 and calls[0]["city"] == city
        and trace == [{"name": "get_weather", "arguments": {"location": city}, "status": "ok"}]
    )
    try:
        answer = json.loads(prediction["text"], object_pairs_hook=unique_fields)
    except (TypeError, ValueError, KeyError):
        answer = None
    expected = None
    if len(calls) == 1 and calls[0]["city"] == city:
        call = calls[0]
        expected = observation(city, call["source"], datetime.fromisoformat(call["fetched"]))
    fields = {key: False for key in ("city", "temp_c", "weather", "utc")}
    if expected and isinstance(answer, dict):
        for key in fields:
            fields[key] = answer.get(key) == expected[key]
        fields["temp_c"] &= type(answer.get("temp_c")) in (int, float)
    # 额外陈述无法由本次观测证实，也不能算整条答复正确。
    answer_ok = all(fields.values()) and set(answer) == set(fields)
    return {"toolOK": tool_ok, "fields": fields, "answerOK": answer_ok, "passed": tool_ok and answer_ok}


class Weather:
    """复用 TLS 连接。每次工具调用都发出新的 HTTPS 请求，不缓存天气值。"""

    def __init__(self):
        self.connection = http.client.HTTPSConnection("api.open-meteo.com", timeout=4)
        self.lock = threading.Lock()

    def fetch(self, city):
        lat, lon = CITIES[city]
        query = urlencode({"latitude": lat, "longitude": lon, "current": "temperature_2m,weather_code",
                           "timezone": "UTC", "temperature_unit": "celsius"}, safe=",")
        with self.lock:
            try:
                self.connection.request("GET", "/v1/forecast?" + query)
                response = self.connection.getresponse()
                raw = response.read(16385)
                if response.status != 200 or len(raw) > 16384:
                    raise ValueError("天气服务异常")
                data = json.loads(raw)
            except Exception:
                self.connection.close()
                raise
        now = datetime.now(timezone.utc).replace(microsecond=0)
        result = observation(city, data, now)
        return result, {"city": city, "fetched": now.isoformat(), "source": data}


class Handler(BaseHTTPRequestHandler):
    """只接受限定题目与本次预测内的一次查询，不代理用户提供的外部地址。"""

    def log_message(self, *args):
        pass

    def send_json(self, status, data):
        raw = json.dumps(data, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if self.path != "/health" or self.server.server_port != 8091:
            return self.send_json(404, {})
        try:
            status, data = self.forward("GET", "/health", None)
        except (OSError, ValueError, http.client.HTTPException):
            status, data = 503, {"status": "STARTING"}
        self.send_json(status, data)

    @staticmethod
    def forward(method, path, body):
        conn = http.client.HTTPConnection("proxy", 18080, timeout=30)
        try:
            conn.request(method, path, body, {"Content-Type": "application/json"})
            response = conn.getresponse()
            return response.status, json.loads(response.read(1048576))
        finally:
            conn.close()

    def do_POST(self):
        self.connection.settimeout(6)
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 4096:
                return self.send_json(413, {})
            body = json.loads(self.rfile.read(length), object_pairs_hook=unique_fields)
            if not isinstance(body, dict):
                return self.send_json(400, {})
            if self.server.server_port == 8090 and self.path == "/lookup":
                return self.lookup(body)
            if self.server.server_port == 8091 and self.path == "/predict":
                return self.predict(body)
            self.send_json(404, {})
        except (KeyError, ValueError, TypeError, OSError, http.client.HTTPException):
            self.send_json(502, {"error": "WEATHER_REQUEST_FAILED"})

    def lookup(self, body):
        city, key = body["city"], body["requestId"]
        if city not in CITIES or set(body) != {"city", "requestId"}:
            return self.send_json(400, {})
        with lock:
            record = pending.get(key)
            if record is None or record["used"]:
                return self.send_json(403, {})
            record["used"] = True
        result, evidence = weather.fetch(city)
        record["calls"].append(evidence)
        self.send_json(200, result)

    def predict(self, body):
        if set(body) - {"prompt", "id", "sampleId"} or body.get("prompt") not in QUESTIONS:
            return self.send_json(400, {})
        city = QUESTIONS[body["prompt"]]
        key = secrets.token_hex(24)
        record = {"used": False, "calls": []}
        with lock:
            pending[key] = record
        try:
            data = json.dumps({"prompt": body["prompt"], "requestId": key}).encode()
            status, prediction = self.forward("POST", "/predict", data)
        finally:
            with lock:
                pending.pop(key, None)
        verdict = assess(city, record["calls"], prediction)
        # 保留模型原文、接口原始观测和逐字段结果，不把核验结论回填到模型答复。
        audit = {"city": city, "status": status, "calls": record["calls"], "answer": prediction.get("text"),
                 "trace": prediction.get("trace"), "usage": prediction.get("usage"),
                 "llmCalls": prediction.get("llmCalls"), **verdict}
        print(json.dumps(audit, ensure_ascii=False), flush=True)
        self.send_json(status, prediction)


if __name__ == "__main__":
    weather, lock, pending = Weather(), threading.Lock(), {}
    tools = ThreadingHTTPServer(("0.0.0.0", 8090), Handler)
    threading.Thread(target=tools.serve_forever, daemon=True).start()
    ThreadingHTTPServer(("0.0.0.0", 8091), Handler).serve_forever()

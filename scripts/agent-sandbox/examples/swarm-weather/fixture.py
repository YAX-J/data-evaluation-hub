"""只响应合成天气问题的 Chat Completions 协议测试服务。"""
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        assert self.path == "/v1/chat/completions"
        assert self.headers["Authorization"] == "Bearer " + os.environ["FIXTURE_KEY"]
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        assert body["model"] == "weather-fixture"
        assert [t["function"]["name"] for t in body["tools"]] == ["get_weather"]
        messages = body["messages"]
        prompt = next(m["content"] for m in messages if m["role"] == "user")
        city = next(c for c in ("Beijing", "Paris", "Tokyo") if prompt == f"Weather in {c}?")
        if messages[-1]["role"] != "tool":
            fn = {"name": "get_weather", "arguments": json.dumps({"location": city})}
            msg = dict(role="assistant", content=None, tool_calls=[dict(id="weather1", type="function", function=fn)])
            reason, inp, out = "tool_calls", 11, 7
        else:
            assert messages[-1]["tool_call_id"] == "weather1"
            assert json.loads(messages[-1]["content"]) == dict(location=city, time="now", temperature="65")
            msg = dict(role="assistant", content=city + " 65")
            reason, inp, out = "stop", 19, 13
        print(reason, flush=True)
        usage = dict(prompt_tokens=inp, completion_tokens=out, total_tokens=inp + out)
        raw = json.dumps(dict(id="chatcmpl-fixture", object="chat.completion", model=body["model"], created=1,
                              choices=[dict(index=0, finish_reason=reason, message=msg)], usage=usage)).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8000), Handler).serve_forever()

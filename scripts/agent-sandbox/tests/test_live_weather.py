"""真实天气验收的离线反例。所有测试均不需要外部 API 或模型凭证。"""

import copy
import json
import sys
import unittest
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples" / "swarm-weather"))
from weather_gateway import assess, observation  # noqa: E402
from verify_evidence import verify  # noqa: E402


class WeatherVerificationTest(unittest.TestCase):
    """确认工具执行证据和最终答复分别计分。"""

    def setUp(self):
        self.fetched = datetime.fromisoformat("2026-12-18T14:35:00+00:00")
        self.source = {
            "latitude": 39.9, "longitude": 116.36, "utc_offset_seconds": 0,
            "current_units": {"temperature_2m": "°C", "weather_code": "wmo code"},
            "current": {"time": "2026-12-18T14:30", "temperature_2m": -4.3, "weather_code": 3},
        }
        self.calls = [{"city": "Beijing", "fetched": self.fetched.isoformat(), "source": self.source}]
        self.trace = [{"name": "get_weather", "arguments": {"location": "Beijing"}, "status": "ok"}]
        self.answer = {"weather": "overcast", "temp_c": -4.3, "utc": "2026-12-18T14:30Z", "city": "Beijing"}

    def evaluate(self, answer):
        return assess("Beijing", self.calls, {"trace": self.trace, "text": json.dumps(answer)})

    def test_negative_temperature_and_exact_utc(self):
        self.assertEqual(observation("Beijing", self.source, self.fetched), self.answer)
        self.assertTrue(self.evaluate(self.answer)["passed"])

    def test_incorrect_claims_fail_despite_valid_tool(self):
        for key, wrong in [("temp_c", 4.3), ("temp_c", "-4.3"), ("city", "Paris"),
                           ("weather", "clear"), ("utc", "2026-12-18T14:45Z")]:
            with self.subTest(field=key, value=wrong):
                verdict = self.evaluate({**self.answer, key: wrong})
                self.assertTrue(verdict["toolOK"])
                self.assertFalse(verdict["fields"][key])
                self.assertFalse(verdict["answerOK"])
                self.assertFalse(verdict["passed"])

    def test_missing_extra_duplicate_or_invalid_fields(self):
        for answer in [None, {}, {**self.answer, "wind": 2}, {k: v for k, v in self.answer.items() if k != "utc"}]:
            self.assertFalse(self.evaluate(answer)["answerOK"])
        for raw in ["not JSON", '{"city":"Paris",' + json.dumps(self.answer)[1:]]:
            verdict = assess("Beijing", self.calls, {"trace": self.trace, "text": raw})
            self.assertFalse(verdict["passed"])

    def test_missing_duplicate_or_wrong_city_request(self):
        for calls in [[], self.calls * 2, [{**self.calls[0], "city": "Tokyo"}]]:
            verdict = assess("Beijing", calls, {"text": json.dumps(self.answer), "trace": self.trace})
            self.assertFalse(verdict["toolOK"])
            self.assertFalse(verdict["passed"])

    def test_correct_answer_cannot_cover_up_a_wrong_trace(self):
        self.trace[0]["arguments"]["location"] = "Tokyo"
        verdict = self.evaluate(self.answer)
        self.assertTrue(verdict["answerOK"])
        self.assertFalse(verdict["toolOK"])
        self.assertFalse(verdict["passed"])

    def test_invalid_weather_source_is_not_scored(self):
        for parent, key, value in [
            (None, "latitude", 48.85), (None, "utc_offset_seconds", 3600),
            ("current_units", "temperature_2m", "°F"), ("current", "time", "2026-12-18T14:00"),
            ("current", "time", "2026-12-18T14:45"), ("current", "weather_code", 999),
            ("current", "temperature_2m", None), ("current", "temperature_2m", float("nan")),
        ]:
            with self.subTest(field=key, value=value):
                source = copy.deepcopy(self.source)
                (source[parent] if parent else source)[key] = value
                with self.assertRaises(ValueError):
                    observation("Beijing", source, self.fetched)

    def test_replay_rejects_copied_observation_with_correct_city_counts(self):
        rows = []
        for city in ("Beijing", "Paris", "Tokyo"):
            calls = self.calls if city == "Beijing" else []
            prediction = {"trace": self.trace, "text": json.dumps(self.answer)}
            row = {"city": city, "trace": self.trace, "answer": prediction["text"], "calls": calls,
                   "status": 200, "llmCalls": 2, "usage": None, **assess(city, calls, prediction)}
            rows.extend([row, copy.deepcopy(row)])
        with self.assertRaisesRegex(ValueError, "抓取记录重复"):
            verify(rows, 2)

    def test_replay_requires_full_coverage_and_checks_verdict(self):
        rows = []
        for city in ("Beijing", "Paris", "Tokyo"):
            row = {"city": city, "trace": [], "answer": "", "calls": [], "status": 502,
                   "llmCalls": 0, "usage": None}
            rows.append({**row, **assess(city, [], {"text": "", "trace": []})})
        self.assertEqual(verify(rows, 1)["passed"], 0)
        with self.assertRaises(ValueError):
            verify(rows + [rows[0]], 1)
        with self.assertRaises(ValueError):
            verify(rows[:-1], 1)
        rows[0]["answerOK"] = True
        with self.assertRaises(ValueError):
            verify(rows, 1)

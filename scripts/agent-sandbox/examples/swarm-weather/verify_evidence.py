"""重放天气证据，无需联网。按原始观测复算分数，拒绝漏题、重复计分或混入额外记录。"""

import argparse
from collections import Counter
import json
from pathlib import Path

from weather_gateway import CITIES, assess, unique_fields


def verify(rows, repeat):
    """核对每个城市的预测数，按调用核算工具、逐字段及整条答复命中数。"""
    if repeat < 1 or Counter(row["city"] for row in rows) != Counter({city: repeat for city in CITIES}):
        raise ValueError("城市覆盖或重复采样数量不符")
    counts = Counter()
    observations = set()
    for row in rows:
        # 同一个气象时次的多次查询是有效的，但不能重复计入同一份抓取记录。
        for call in row["calls"]:
            key = json.dumps(call, sort_keys=True)
            if key in observations:
                raise ValueError("天气抓取记录重复")
            observations.add(key)
        prediction = {"trace": row["trace"], "text": row["answer"]}
        result = assess(row["city"], row["calls"], prediction)
        if any(row[key] != value for key, value in result.items()):
            raise ValueError("独立重算与采集时的结论不一致")
        counts["requests"] += 1
        counts["weatherResponses"] += len(row["calls"])
        counts["modelCalls"] += row["llmCalls"] or 0
        counts["toolOK"] += result["toolOK"]
        counts["answerOK"] += result["answerOK"]
        counts.update(result["fields"])
        counts["passed"] += result["passed"] and row["status"] == 200
        usage = row["usage"] or {}
        if usage.get("usageComplete") is True:
            if usage["inputTokens"] + usage["outputTokens"] != usage["totalTokens"]:
                raise ValueError("用量与分项不符")
            counts["metered"] += 1
            counts["tokens"] += usage["totalTokens"]
    return dict(counts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path, help="仅含天气网关逐题记录的 JSONL 文件")
    parser.add_argument("--repeat", type=int, default=1, help="每座城市的独立采样次数")
    args = parser.parse_args()
    records = [json.loads(line, object_pairs_hook=unique_fields)
               for line in args.evidence.read_text(encoding="utf-8").splitlines()]
    summary = verify(records, args.repeat)
    print(json.dumps(summary, ensure_ascii=False))
    if summary["passed"] != len(records) or summary.get("metered") != len(records):
        raise SystemExit("天气答案、工具调用或用量完整性未通过")

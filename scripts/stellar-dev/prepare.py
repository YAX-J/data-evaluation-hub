"""只从星笺实时公开视图核对开发集，拒绝种子语料、留出重叠和原文漂移。"""

import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).parent
COUNTS = {"extract": 15, "semantic": 10, "multi": 5, "insufficient": 10, "interference": 5, "boundary": 5}
REFUSALS = [
    "文章里没有找到依据。",
    "这几篇文章里没有找到能回答这个问题的依据。可以换个说法，或者先去写一篇。",
    "文章里没有找到依据。本次没有检索到指定来源中能回答所问事实的段落。",
]


def normalize(text):
    return re.sub(r"[\W_]", "", text).casefold()


def schema(sources, answerable):
    """多来源题的每个来源都必须出现在候选中，正文是否真正利用需另行复核。"""
    citations = {"type": "array"}
    if answerable:
        citations["allOf"] = [
            {"contains": {"type": "object", "required": ["kind", "postId"], "properties": {
                "kind": {"const": "post"}, "postId": {"enum": [src["id"], str(src["id"])]},
            }}} for src in sources
        ]
    return {
        "type": "object", "required": ["answer", "doneReason", "evidenceSufficient", "citations"],
        "properties": {
            "answer": {"type": "string", "minLength": 1},
            "doneReason": {"const": "stop" if answerable else "refused"},
            "evidenceSufficient": {"const": answerable}, "citations": citations,
        },
    }


def build(questions, docs, excluded, exclusive_titles):
    if {k: len(v) for k, v in questions.items()} != COUNTS or not excluded:
        raise ValueError("题量或隔离清单无效")
    seen = {normalize(case["question"]) for case in excluded}
    blocked = {int(i) for case in excluded for i in case["expectedPostIds"]}
    groups = {"strict": [], "open": []}
    for category in COUNTS:
        group = "open" if category in ("semantic", "multi") else "strict"
        answerable = category not in ("insufficient", "interference")
        for index, (prompt, *refs) in enumerate(questions[category], 1):
            key = f"dev1-{category}-{index:02}"
            if not normalize(prompt) or normalize(prompt) in seen:
                raise ValueError(f"{key} 题面重复")
            seen.add(normalize(prompt))
            sources = []
            for item in refs:
                if type(item) is int:
                    if item in blocked or item not in docs:
                        raise ValueError(f"{key} 来源不独立或不可用")
                    sources.append({"kind": "post", "id": item, "version": docs[item]["version"], "quotes": []})
                elif sources and isinstance(item, str) and item.strip() and item in docs[sources[-1]["id"]]["text"]:
                    sources[-1]["quotes"].append(item)
                else:
                    raise ValueError(f"{key} 证据缺失")
            ids = {s["id"] for s in sources}
            if (len(ids) != (2 if category == "multi" else 1) or len(ids) != len(sources)
                    or any(bool(s["quotes"]) != answerable for s in sources)):
                raise ValueError(f"{key} 来源或作答预期错误")
            titles = tuple(docs[s["id"]]["title"] for s in sources) if group == "strict" else ()
            if exclusive_titles(prompt) != titles:
                raise ValueError(f"{key} 限定标题不匹配")
            gold = {"answerable": answerable, "sources": sources}
            if not answerable:
                gold["refusals"] = REFUSALS
            groups[group].append({"id": key, "category": category, "prompt": prompt, "topK": 5,
                                  "gold": gold, "reference": schema(sources, answerable)})
    return groups


def freeze(groups, corpus, holdout_bytes, output):
    """先核对全部摘要，再写文件。换输出目录也不能悄悄更新 v1。"""
    proof = {"corpus": hashlib.sha256(json.dumps(corpus).encode()).hexdigest(),
             "excluded": hashlib.sha256(holdout_bytes).hexdigest()}
    files = {}
    for group, rows in groups.items():
        content = "".join(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n" for row in rows)
        files[output / (group + ".jsonl")] = content.encode()
        proof[group] = hashlib.sha256(content.encode()).hexdigest()
    if proof != json.loads((ROOT / "dev-v1.lock.json").read_text(encoding="utf-8")):
        raise ValueError("开发集、公开语料或隔离清单变化，请核对后另建版本")
    record = output / "proof.json"
    if record.exists():
        if json.loads(record.read_text(encoding="utf-8")) != proof:
            raise ValueError("输出目录内的来源证明不符")
    else:
        files[record] = json.dumps(proof, indent=2).encode()
    if any(path.exists() and path.read_bytes() != data for path, data in files.items()):
        raise ValueError("输出目录内存在不同的冻结内容")
    output.mkdir(exist_ok=True, parents=True)
    for path, data in files.items():
        if not path.exists():
            with path.open("xb") as stream:
                stream.write(data)
    print(json.dumps(proof))


def main(output):
    from app.rag.corpus import cached_posts, source_mode
    from app.rag.public_corpus import document_hash
    from app.rag.source_scope import exclusive_titles
    if source_mode() != "online":
        raise ValueError("需要在线公开语料")
    docs = cached_posts()
    posts = {d.post_id: {"title": d.title, "text": d.plain, "version": document_hash(d)}
             for d in docs if d.kind == "post"}
    holdout = Path(sys.prefix).parent / "tests/fixtures/eval/holdout_v3.json"
    holdout_bytes = holdout.read_bytes()
    excluded = json.loads(holdout_bytes)["cases"]
    questions = json.loads((ROOT / "questions.json").read_text(encoding="utf-8"))
    groups = build(questions, posts, excluded, exclusive_titles)
    corpus = sorted((d.kind, d.post_id, document_hash(d)) for d in docs)
    freeze(groups, corpus, holdout_bytes, output)


if __name__ == "__main__":
    main(Path(sys.argv[1]))

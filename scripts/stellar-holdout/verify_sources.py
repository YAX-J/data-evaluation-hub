"""使用星笺自己的规则校验当前公开语料与冻结题集。"""

import hashlib
import json
from pathlib import Path
import sys

from app.rag.corpus import cached_corpus
from app.rag.eval_runner import EvalDataset
from app.rag.eval_sources import validate_sources


def main() -> None:
    """记录原文校验和题集摘要，供随后提交的 Hub 评测核对。"""
    fixture, output = map(Path, sys.argv[1:])
    cases = EvalDataset.load(fixture).cases
    proof = validate_sources(fixture, cases, cached_corpus())
    if not proof or not proof["validated"]:
        raise ValueError("holdout_v3 缺少有效的原文来源清单")
    proof["fixtureSha256"] = hashlib.sha256(fixture.read_bytes()).hexdigest()
    output.write_text(json.dumps(proof, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()

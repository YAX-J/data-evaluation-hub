"""用合成公开文档和隔离清单验证开发集准备逻辑，不连接星笺或 Hub。"""

import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "stellar-dev"))
import prepare


class StellarDevTest(unittest.TestCase):
    def setUp(self):
        self.questions = json.loads((prepare.ROOT / "questions.json").read_text(encoding="utf-8"))
        self.excluded = [{"question": "保留的独立问题", "expectedPostIds": [999]}]
        self.docs = {}
        self.titles = {}
        for category, cases in self.questions.items():
            for prompt, *refs in cases:
                for ref in refs:
                    if type(ref) is int:
                        doc = self.docs.setdefault(ref, {"title": str(ref), "text": "", "version": "v1"})
                    else:
                        doc["text"] += ref + "\n"
                if category not in ("semantic", "multi"):
                    self.titles[prompt] = (str(refs[0]),)

    def build(self):
        return prepare.build(self.questions, self.docs, self.excluded, lambda q: self.titles.get(q, ()))

    def test_groups_and_sources(self):
        groups = self.build()
        self.assertEqual([35, 15], [len(groups["strict"]), len(groups["open"])])
        for row in groups["open"]:
            required = row["reference"]["properties"]["citations"]["allOf"]
            self.assertEqual(2 if row["category"] == "multi" else 1, len(required))
        refusals = [r for r in groups["strict"] if not r["gold"]["answerable"]]
        self.assertEqual(15, len(refusals))
        self.assertTrue(all(not r["gold"]["sources"][0]["quotes"] for r in refusals))

    def test_reject_holdout_title_and_source(self):
        self.excluded[0]["question"] = self.questions["semantic"][0][0] + "！"
        with self.assertRaisesRegex(ValueError, "题面重复"):
            self.build()
        self.excluded = [{"question": "隔离题", "expectedPostIds": [1]}]
        with self.assertRaisesRegex(ValueError, "来源不独立"):
            self.build()

    def test_reject_changed_evidence_and_scope(self):
        self.docs[1]["title"] = "变化"
        with self.assertRaisesRegex(ValueError, "标题不匹配"):
            self.build()
        self.docs[1].update(title="1", text="")
        with self.assertRaisesRegex(ValueError, "证据缺失"):
            self.build()

    def test_reject_missing_source_and_duplicate_binding(self):
        self.questions["multi"][0][3] = self.questions["multi"][0][1]
        self.docs[7]["text"] += self.docs[25]["text"]
        with self.assertRaisesRegex(ValueError, "来源或作答预期错误"):
            self.build()
        self.questions["multi"].pop()
        with self.assertRaisesRegex(ValueError, "题量"):
            self.build()

    def test_lock_and_existing_files(self):
        groups = self.build()
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            with self.assertRaisesRegex(ValueError, "变化"):
                prepare.freeze(groups, [], b"other", output)
            self.assertFalse(list(output.iterdir()))
            with patch.object(prepare, "ROOT", output), patch("builtins.print"):
                proof = {"corpus": prepare.hashlib.sha256(b"[]").hexdigest(),
                         "excluded": prepare.hashlib.sha256(b"fixture").hexdigest(),
                         "strict": prepare.hashlib.sha256(b"").hexdigest()}
                (output / "dev-v1.lock.json").write_text(json.dumps(proof))
                prepare.freeze({"strict": []}, [], b"fixture", output)
                prepare.freeze({"strict": []}, [], b"fixture", output)
                frozen = output / "strict.jsonl"
                frozen.write_bytes(b"kept")
                with self.assertRaisesRegex(ValueError, "冻结内容"):
                    prepare.freeze({"strict": []}, [], b"fixture", output)
                self.assertEqual(b"kept", frozen.read_bytes())


if __name__ == "__main__":
    unittest.main()

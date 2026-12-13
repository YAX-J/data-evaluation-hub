"""在两个独立临时目录中导出和恢复合成明细，标准输出只承载 Native 或 JSON。"""

import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile


def schema():
    """沿用评测端的真实建表和物化列迁移，按版本号执行。"""
    root = Path(__file__).resolve().parents[2]
    directory = root / "hub-eval-engine/src/main/resources/analytics/migration"
    files = sorted(directory.glob("V*__*.sql"), key=lambda f: int(f.name.split("__")[0][1:]))
    return "\n".join(f.read_text(encoding="utf-8").rstrip().rstrip(";") + ";" for f in files)


def main():
    """源进程退出后销毁源表，恢复进程只能从标准输入读取已备份的 Native 数据。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("binary")
    parser.add_argument("mode", choices=["export", "restore"])
    args = parser.parse_args()
    query = schema()
    if args.mode == "export":
        # 一次写入两个修订，以 FINAL 核对最终计费，避免把重试重复计入。
        sample = json.load(sys.stdin)
        rows = []
        for revision in (1, 2):
            reporting = dict(billedInputTokens=10, billedOutputTokens=revision)
            rows.append(json.dumps(dict(sample, revision=revision, input_tokens=10,
                                        output_tokens=revision, prediction_json=json.dumps(
                                            dict(reporting=reporting)))))
        query += """
        INSERT INTO eval_sample_results
            (project_id, eval_task_id, sample_id, sample_hash, dataset_version_id, split,
             target_id, sut_version, config_hash, event_month, observed_at, revision,
             input_tokens, output_tokens, prediction_json)
        SELECT project_id, eval_task_id, sample_id, sample_hash, dataset_version_id, split,
               'target', 'v1', repeat('a', 64), toDate('2026-12-01'),
               toDateTime64('2026-12-01 00:00:00', 3), revision, input_tokens, output_tokens, prediction_json
        FROM file('stdin', 'JSONEachRow',
            'project_id String, eval_task_id String, sample_id String, sample_hash String,
             dataset_version_id String, split String, revision UInt64, input_tokens UInt64,
             output_tokens UInt64, prediction_json String');
        SELECT * FROM eval_sample_results ORDER BY revision FORMAT Native
        """
    else:
        query += """
        INSERT INTO eval_sample_results SELECT * FROM file('stdin', 'Native');
        SELECT project_id, eval_task_id, sample_id, sample_hash, dataset_version_id, split,
               revision, input_tokens + output_tokens AS tokens,
               report_observation.sample.reporting.billedInputTokens
                 + report_observation.sample.reporting.billedOutputTokens AS billed
        FROM eval_sample_results FINAL FORMAT JSONEachRow
        """
    with tempfile.TemporaryDirectory(prefix="hub-dr-") as directory:
        subprocess.run([args.binary, "local", "--path", directory, "--max_threads=2",
                        "--output_format_json_quote_64bit_integers=0", "--query", query],
                       input="\n".join(rows).encode() if args.mode == "export" else sys.stdin.buffer.read(),
                       stdout=sys.stdout.buffer, check=True, timeout=60)


if __name__ == "__main__":
    main()

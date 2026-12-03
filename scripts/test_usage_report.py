"""Run with python3 -B -m unittest discover -s scripts -p test_usage_report.py."""

import csv
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPTS = Path(__file__).resolve().parent
PRICES = SCRIPTS / "usage-prices.example.json"
SESSION = SCRIPTS / "fixtures" / "usage-session.jsonl"


def run_report(*logs, prices=PRICES):
    price_argument = ["--prices", str(prices)] if prices is not None else []
    return subprocess.run(
        [
            sys.executable,
            "-B",
            str(SCRIPTS / "usage-report.py"),
            *price_argument,
            *map(str, logs),
        ],
        text=True,
        capture_output=True,
        timeout=3,
    )


def rows_for(result):
    if result.returncode != 0:
        raise AssertionError(result.stderr)
    return {
        (row["provider"], row["model"], row["route"]): row
        for row in csv.DictReader(result.stdout.splitlines(), delimiter="\t")
    }


def write_events(log, *records):
    log.write_text(
        "".join(f"{json.dumps(record)}\n" for record in records), encoding="utf-8"
    )


def usage(timestamp, provider, model, route, **counts):
    return {
        "event": "llm.usage",
        "timeMillis": timestamp,
        "data": {"provider": provider, "model": model, "route": route, **counts},
    }


class UsageReportTest(unittest.TestCase):
    def test_prices_routes_cache_and_voice_without_double_billing(self):
        result = run_report(SESSION)
        rows = rows_for(result)
        self.assertEqual(7, len(rows))
        self.assertIn("Skipped 1 legacy or incomplete llm.usage event", result.stderr)
        chat = rows["anthropic", "claude-sonnet-5-5", "CHAT"]
        self.assertEqual("2", chat["requests"])
        self.assertEqual("1", chat["unpriced"])
        self.assertEqual("10000", chat["inputTokens"])
        self.assertEqual("1000", chat["outputTokens"])
        self.assertEqual("7000", chat["cacheReadTokens"])
        self.assertEqual("1000", chat["cacheWriteTokens"])
        self.assertEqual("70.00", chat["cacheHitPct"])
        self.assertAlmostEqual(0.0172, float(chat["estimatedUSD"]), places=9)
        self.assertAlmostEqual(0.0128, float(chat["cacheSavedUSD"]), places=9)
        self.assertAlmostEqual(0.0344, float(chat["USDPerHour"]), places=9)
        action = rows["anthropic", "claude-sonnet-5-5", "ACTION"]
        self.assertAlmostEqual(0.00026, float(action["estimatedUSD"]), places=9)
        self.assertAlmostEqual(-0.00001, float(action["cacheSavedUSD"]), places=9)
        event = rows["openai", "gpt-5.4-mini", "EVENT"]
        self.assertEqual("10", event["reasoningTokens"])
        self.assertAlmostEqual(0.00057, float(event["estimatedUSD"]), places=9)
        unsupported = rows["openai_compat", "gpt-5.4-mini", "EVENT"]
        self.assertEqual("n/a", unsupported["estimatedUSD"])
        self.assertEqual("40.00", unsupported["cacheHitPct"])
        planner = rows["gemini", "gemini-3.5-flash-lite", "PLANNER"]
        self.assertEqual("n/a", planner["cacheHitPct"])
        self.assertEqual("n/a", planner["estimatedUSD"])
        tts = rows["openai_realtime", "gpt-realtime-2.1-mini", "TTS"]
        self.assertEqual("100", tts["inputTextTokens"])
        self.assertEqual("200", tts["outputAudioTokens"])
        self.assertEqual("54.17", tts["cacheHitPct"])
        self.assertAlmostEqual(0.0042031, float(tts["estimatedUSD"]), places=9)
        self.assertAlmostEqual(0.0000809, float(tts["cacheSavedUSD"]), places=9)
        stt = rows["openai", "gpt-transcribe", "STT"]
        self.assertEqual("556", stt["inputTokens"])
        self.assertEqual("30", stt["durationSeconds"])
        self.assertEqual("1", stt["unpriced"])
        self.assertAlmostEqual(0.00225, float(stt["estimatedUSD"]), places=9)
        self.assertEqual("n/a", stt["cacheSavedUSD"])

    def test_observed_hours_unite_overlaps_and_exclude_gaps(self):
        with tempfile.TemporaryDirectory() as temp:
            overlap = Path(temp) / "overlap.jsonl"
            overlap.write_text(
                '{"timeMillis":1700002700000}\n{"timeMillis":1700000900000}\n',
                encoding="utf-8",
            )
            later = Path(temp) / "later.jsonl"
            later.write_text(
                '{"timeMillis":1700003600000}\n{"timeMillis":1700004500000}\n',
                encoding="utf-8",
            )
            nested = Path(temp) / "nested.jsonl"
            write_events(
                nested, {"timeMillis": 1700001200000}, {"timeMillis": 1700001300000}
            )
            rows = rows_for(run_report(later, overlap, nested, SESSION, SESSION))
        chat = rows["anthropic", "claude-sonnet-5-5", "CHAT"]
        self.assertEqual("2", chat["requests"])
        self.assertEqual("1.000000", chat["observedHours"])
        self.assertAlmostEqual(0.0172, float(chat["USDPerHour"]), places=9)

    def test_one_instant_malformed_tail_and_impossible_cache(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "partial.jsonl"
            data = {
                "provider": "openai",
                "model": "gpt-5.4-mini",
                "route": "RECOVERY",
                "inputTokens": "10",
                "outputTokens": "0",
                "cacheReadTokens": "11",
                "inputTextTokens": -1,
                "reasoningTokens": True,
            }
            log.write_text(
                '\n[]\n{"broken"\n'
                + json.dumps({"event": "llm.usage", "timeMillis": 1, "data": data})
                + '\n{"partial"\n',
                encoding="utf-8",
            )
            result = run_report(log)
        row = rows_for(result)["openai", "gpt-5.4-mini", "RECOVERY"]
        self.assertEqual("1", row["requests"])
        self.assertEqual("0", row["outputTokens"])
        for key in (
            "cacheHitPct",
            "estimatedUSD",
            "USDPerHour",
            "inputTextTokens",
            "reasoningTokens",
        ):
            self.assertEqual("n/a", row[key])
        self.assertIn("Skipped 3 malformed JSONL line", result.stderr)

    def test_weighted_cache_coverage_and_zero_cost(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "cache.jsonl"
            name = ("openai", "gpt-5.4-mini", "CHAT")
            write_events(
                log,
                usage(1, *name, inputTokens=100, outputTokens=1, cacheReadTokens=50),
                usage(2, *name, inputTokens=900, outputTokens=1, cacheReadTokens=900),
                usage(3, *name, inputTokens=1, outputTokens=1, cacheReadTokens=None),
                usage(4, *name, inputTokens=0, outputTokens=0, cacheReadTokens=None),
                usage(5, *name, inputTokens=None, outputTokens=1, cacheReadTokens=0),
                usage(
                    6, *name, inputTokens=100, outputTokens=None, cacheReadTokens=None
                ),
            )
            row = rows_for(run_report(log))[name]
        self.assertEqual("3", row["unpriced"])
        self.assertEqual("2", row["cacheMeasuredRequests"])
        self.assertEqual("95.00", row["cacheHitPct"])
        self.assertAlmostEqual(0.00011775, float(row["estimatedUSD"]), places=9)

    def test_realtime_zero_cache_and_ambiguous_cache_split(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "tts.jsonl"
            name = ("openai_realtime", "gpt-realtime-2.1-mini", "TTS")
            counts = {
                "inputTokens": 10,
                "inputTextTokens": 10,
                "inputAudioTokens": 0,
                "outputTokens": 1000,
                "outputTextTokens": 0,
                "outputAudioTokens": 1000,
            }
            write_events(
                log,
                usage(1, *name, **counts, cacheReadTokens=0, cacheReadTextTokens=0),
                usage(1, *name, **counts, cacheReadTokens=0, cacheReadAudioTokens=0),
                usage(1, *name, **counts, cacheReadTokens=2),
                usage(
                    1,
                    *name,
                    **counts,
                    cacheReadTokens=1,
                    cacheReadTextTokens=1,
                    cacheReadAudioTokens=1,
                ),
                usage(
                    1, *name, **{**counts, "outputAudioTokens": 500}, cacheReadTokens=0
                ),
                usage(
                    1, *name, **{**counts, "outputAudioTokens": None}, cacheReadTokens=0
                ),
                usage(1, *name, **counts, cacheReadTokens=0, cacheReadAudioTokens=1),
                usage(
                    1,
                    *name,
                    **counts,
                    cacheReadTokens=0,
                    cacheReadTextTokens=1,
                    cacheReadAudioTokens=0,
                ),
                usage(
                    1,
                    *name,
                    **counts,
                    cacheReadTokens=1,
                    cacheReadTextTokens=0,
                    cacheReadAudioTokens=1,
                ),
                usage(
                    1,
                    *name,
                    **{**counts, "inputTokens": None},
                    cacheReadTextTokens=0,
                    cacheReadAudioTokens=0,
                ),
            )
            row = rows_for(run_report(log))[name]
        self.assertEqual("7", row["unpriced"])
        self.assertEqual("n/a", row["USDPerHour"])
        self.assertAlmostEqual(0.060018, float(row["estimatedUSD"]), places=9)

    def test_cache_partitions_and_zero_priced_writes(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "cache.jsonl"
            name = ("test", "cache-model", "ACTION")
            no_cache = ("test", "no-cache-model", "ACTION")
            write_events(
                log,
                usage(
                    1,
                    *name,
                    inputTokens=100,
                    outputTokens=0,
                    cacheReadTokens=60,
                    cacheWriteTokens=60,
                ),
                usage(
                    3,
                    *name,
                    inputTokens=100,
                    outputTokens=0,
                    cacheReadTokens=10,
                    cacheWriteTokens=50,
                ),
                usage(4, *name, inputTokens=100, outputTokens=0, cacheReadTokens=10),
                usage(5, *no_cache, inputTokens=100, outputTokens=0),
            )
            prices = Path(temp) / "prices.json"
            prices.write_text(
                json.dumps(
                    {
                        "providers": {
                            "test": {
                                "cache-model": {
                                    "input": 2,
                                    "cacheRead": "0.0",
                                    "cacheWrite": 0,
                                    "output": 9,
                                },
                                "no-cache-model": {
                                    "input": 2,
                                    "cacheRead": None,
                                    "cacheWrite": None,
                                    "output": 9,
                                },
                            }
                        }
                    }
                ),
                encoding="utf-8",
            )
            rows = rows_for(run_report(log, prices=prices))
        row = rows[name]
        self.assertEqual("2", row["unpriced"])
        self.assertEqual("10.00", row["cacheHitPct"])
        self.assertAlmostEqual(0.000080, float(row["estimatedUSD"]), places=9)
        self.assertAlmostEqual(0.0002, float(rows[no_cache]["estimatedUSD"]), places=9)

    def test_duration_rejects_invalid_values(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "stt.jsonl"
            name = ("openai", "gpt-transcribe", "STT")
            write_events(
                log,
                usage(1, *name, durationSeconds=-0.5),
                usage(2, *name, durationSeconds="NaN"),
                usage(3, *name, durationSeconds="not available"),
                usage(4, *name, durationSeconds=True),
                usage(5, *name, durationSeconds=2.5),
                usage(6, *name, durationSeconds=0),
            )
            row = rows_for(run_report(log))[name]
        self.assertEqual("4", row["unpriced"])
        self.assertEqual("6", row["requests"])
        self.assertEqual("2.5", row["durationSeconds"])
        self.assertAlmostEqual(0.0001875, float(row["estimatedUSD"]), places=9)

    def test_rejects_bad_price_table_and_identifies_log_io_failure(self):
        with tempfile.TemporaryDirectory() as temp:
            prices = Path(temp) / "prices.json"
            rates = {"input": 1, "cacheRead": None, "cacheWrite": None, "output": 1}
            for override in (
                {"input": None},
                {"output": None},
                {"input": -1},
                {"audioPerMinute": "invalid"},
                {"audioPerMinute": 1},
                {"audio": {**rates, "input": None}},
            ):
                prices.write_text(
                    json.dumps({"providers": {"x": {"test": {**rates, **override}}}}),
                    encoding="utf-8",
                )
                invalid = run_report(SESSION, prices=prices)
                self.assertEqual(2, invalid.returncode)
                self.assertIn("invalid price table", invalid.stderr)
            missing = run_report(Path(temp) / "absent.jsonl")
        self.assertEqual(2, missing.returncode)
        self.assertIn("absent.jsonl", missing.stderr)
        missing_prices = run_report(SESSION, prices=None)
        self.assertEqual(2, missing_prices.returncode)
        self.assertIn(
            "the following arguments are required: --prices", missing_prices.stderr
        )

    def test_records_with_unknown_model_remain_visible(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "partial.jsonl"
            write_events(log, usage(1, "anthropic", "", "RECOVERY", inputTokens=17))
            rows = rows_for(run_report(log))
        row = rows["anthropic", "n/a", "RECOVERY"]
        self.assertEqual("17", row["inputTokens"])
        self.assertEqual("1", row["unpriced"])

    def test_reports_legacy_only_input(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "old.jsonl"
            write_events(log, {"event": "llm.attempt", "timeMillis": 1})
            result = run_report(log)
        self.assertEqual({}, rows_for(result))
        self.assertIn("No structured llm.usage events found.", result.stderr)


if __name__ == "__main__":
    unittest.main()

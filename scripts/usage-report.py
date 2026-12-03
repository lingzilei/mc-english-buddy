#!/usr/bin/env python3
"""Summarize Friendai llm.usage JSONL records as tab-separated rows.

Run: python3 scripts/usage-report.py --prices scripts/usage-prices.example.json LOG [LOG ...]
Each usage event counts once, including HTTP retries and stream fallback attempts.
Counts sum observed values; n/a means no values. Cache hit % is cache reads / all
input tokens over cacheMeasuredRequests reporting both figures. Reasoning is
part of output.

Prices match the exact provider/model; token rates are USD per million tokens.
Input includes cache reads and writes. Charge each input token once at its rate.
Null cache prices mark categories that do not apply; null counts for a chargeable
category leave the request unpriced. For text/audio rates use the modality
breakdown; for per-minute rates use only reported audio duration. Estimated USD
sums priced requests only. Cache savings compare priced token requests with the
same input all priced at the standard rate, including the cost of cache writes.
List-price estimates omit taxes, billing tiers, and cache storage fees.

USD/hour uses the union of per-file windows from first to last timed record,
including idle time inside each window. Single instants yield no hourly rate;
pass each file once. Use a matching price table for the logs' dates and billing.
This read-only script can be removed without affecting Friendai or its logs.
Test: python3 -B -m unittest discover -s scripts -p test_usage_report.py
"""

import argparse
import csv
import json
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Optional


IDENTITY = ("provider", "model", "route")
TOKEN_FIELDS = (
    "inputTokens",
    "outputTokens",
    "cacheReadTokens",
    "cacheWriteTokens",
    "reasoningTokens",
    "inputTextTokens",
    "outputTextTokens",
    "inputAudioTokens",
    "outputAudioTokens",
    "cacheReadTextTokens",
    "cacheReadAudioTokens",
)
RATE_FIELDS = ("input", "cacheRead", "cacheWrite", "output")
DURATION = "durationSeconds"


def count(value):
    if isinstance(value, str) and value.isascii() and value.isdecimal():
        value = int(value)
    return value if type(value) is int and value >= 0 else None


def quantity(value):
    if type(value) not in (str, int, Decimal):
        return None
    try:
        parsed = Decimal(value)
    except InvalidOperation:
        return None
    return parsed if parsed.is_finite() and parsed >= 0 else None


@dataclass(frozen=True)
class Price:
    tokens: tuple
    audio: tuple = ()
    audio_per_minute: Optional[Decimal] = None


def token_rates(entry, duration_only=False):
    rates = tuple(entry[key] for key in RATE_FIELDS)
    if any(rate is not None and quantity(rate) is None for rate in rates):
        raise ValueError("negative or invalid rates")
    if not duration_only and (rates[0] is None or rates[3] is None):
        raise ValueError("missing input or output rate")
    return tuple(quantity(rate) for rate in rates)


def load_prices(path):
    try:
        with path.open(encoding="utf-8") as source:
            providers = json.load(source, parse_float=Decimal)["providers"]
        prices = {}
        for provider, models in providers.items():
            for model, entry in models.items():
                minute = quantity(entry.get("audioPerMinute"))
                if "audioPerMinute" in entry and minute is None:
                    raise ValueError("invalid per-minute rate")
                tokens = token_rates(entry, duration_only=minute is not None)
                audio = token_rates(entry["audio"]) if "audio" in entry else ()
                if minute is not None and (
                    audio or any(rate is not None for rate in tokens)
                ):
                    raise ValueError("mixed token and duration rates")
                prices[provider, model] = Price(tokens, audio, minute)
        return prices
    except (AttributeError, KeyError, TypeError, ValueError) as invalid:
        raise ValueError(
            f"{path}: invalid price table; see usage-prices.example.json"
        ) from invalid


def token_cost(counts, rates):
    inputs, read, written, outputs = counts
    if inputs is None or outputs is None:
        return None
    for cache_count, cache_rate in zip((read, written), rates[1:3]):
        if (cache_count is None and cache_rate is not None and inputs > 0) or (
            cache_count and cache_rate is None
        ):
            return None
    read = read or 0
    written = written or 0
    if read + written > inputs:
        return None
    input_rate, read_rate, write_rate, output_rate = rates
    input_cost = (
        (inputs - read - written) * input_rate
        + read * (read_rate or 0)
        + written * (write_rate or 0)
    )
    return (
        (input_cost + outputs * output_rate) / 1_000_000,
        (inputs * input_rate - input_cost) / 1_000_000,
    )


def estimate(counts, price):
    if price is None:
        return None
    if price.audio_per_minute is not None:
        duration = counts[DURATION]
        return (
            (duration * price.audio_per_minute / 60, None)
            if duration is not None
            else None
        )
    if not price.audio:
        return token_cost(
            tuple(
                counts[key]
                for key in (
                    "inputTokens",
                    "cacheReadTokens",
                    "cacheWriteTokens",
                    "outputTokens",
                )
            ),
            price.tokens,
        )
    modalities = []
    for base in ("input", "cacheRead", "output"):
        total = counts[f"{base}Tokens"]
        text = counts[f"{base}TextTokens"]
        audio = counts[f"{base}AudioTokens"]
        if total == 0 and text in (None, 0) and audio in (None, 0):
            text, audio = 0, 0
        if (
            text is None
            or audio is None
            or (total is not None and total != text + audio)
        ):
            return None
        modalities.append((text, audio))
    text_counts, audio_counts = zip(*modalities)
    text = token_cost((*text_counts[:2], None, text_counts[2]), price.tokens)
    audio = token_cost((*audio_counts[:2], None, audio_counts[2]), price.audio)
    return (
        tuple(a + b for a, b in zip(text, audio))
        if text is not None and audio is not None
        else None
    )


@dataclass
class Summary:
    requests: int = 0
    unpriced: int = 0
    counts: Counter = field(default_factory=Counter)
    cache_input: int = 0
    cache_read: int = 0
    cache_requests: int = 0

    def add(self, data, price):
        counts = {key: count(data.get(key)) for key in TOKEN_FIELDS}
        counts[DURATION] = quantity(data.get(DURATION))
        self.requests += 1
        self.counts.update(
            {key: value for key, value in counts.items() if value is not None}
        )
        inputs, read = counts["inputTokens"], counts["cacheReadTokens"]
        cache_write = counts["cacheWriteTokens"] or 0
        if inputs is not None and read is not None and read + cache_write <= inputs:
            self.cache_input += inputs
            self.cache_read += read
            self.cache_requests += 1
        cost = estimate(counts, price)
        if cost is None:
            self.unpriced += 1
            return
        self.counts["estimatedUSD"] += cost[0]
        if cost[1] is not None:
            self.counts["cacheSavedUSD"] += cost[1]


def read_log(path, prices, groups):
    first = last = None
    malformed = legacy = 0
    with path.open(encoding="utf-8") as source:
        for line in source:
            if not line.strip():
                continue
            try:
                record = json.loads(line, parse_float=Decimal)
            except json.JSONDecodeError:
                malformed += 1
                continue
            if not isinstance(record, dict):
                malformed += 1
                continue
            time_ms = count(record.get("timeMillis"))
            if time_ms is not None:
                first = time_ms if first is None else min(first, time_ms)
                last = time_ms if last is None else max(last, time_ms)
            if record.get("event") != "llm.usage":
                continue
            data = record.get("data")
            if not isinstance(data, dict) or not any(key in data for key in IDENTITY):
                legacy += 1
                continue
            group = tuple(
                value if isinstance(value, str) and value else "n/a"
                for value in (data.get(key) for key in IDENTITY)
            )
            groups[group].add(data, prices.get(group[:2]))
    if malformed:
        print(f"{path}: Skipped {malformed} malformed JSONL line(s).", file=sys.stderr)
    if legacy:
        print(
            f"{path}: Skipped {legacy} legacy or incomplete llm.usage event(s).",
            file=sys.stderr,
        )
    return (first, last) if first is not None else None


def observed_hours(windows):
    millis = end = 0
    for start, stop in sorted(windows):
        millis += max(0, stop - max(start, end))
        end = max(end, stop)
    return Decimal(millis) / 3_600_000


def display(value, digits=""):
    return "n/a" if value is None else format(value, digits)


def write_rows(groups, hours):
    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    writer.writerow(
        (
            *IDENTITY,
            "requests",
            "unpriced",
            *TOKEN_FIELDS,
            DURATION,
            "cacheMeasuredRequests",
            "cacheHitPct",
            "cacheSavedUSD",
            "estimatedUSD",
            "observedHours",
            "USDPerHour",
        )
    )
    for labels, group in sorted(groups.items()):
        cache_pct = (
            Decimal(100 * group.cache_read) / group.cache_input
            if group.cache_input
            else None
        )
        dollars = group.counts.get("estimatedUSD")
        hourly = dollars / hours if dollars is not None and hours > 0 else None
        writer.writerow(
            (
                *labels,
                group.requests,
                group.unpriced,
                *(display(group.counts.get(key)) for key in (*TOKEN_FIELDS, DURATION)),
                group.cache_requests,
                display(cache_pct, ".2f"),
                display(group.counts.get("cacheSavedUSD"), ".9f"),
                display(dollars, ".9f"),
                display(hours, ".6f"),
                display(hourly, ".9f"),
            )
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--prices", required=True, type=Path, help="JSON price table")
    parser.add_argument(
        "logs", nargs="+", type=Path, help="session or client JSONL log(s)"
    )
    args = parser.parse_args()
    groups = defaultdict(Summary)
    try:
        prices = load_prices(args.prices)
        paths = dict.fromkeys(path.resolve() for path in args.logs)
        windows = [read_log(path, prices, groups) for path in paths]
    except (OSError, ValueError) as problem:
        parser.error(str(problem))
    if not groups:
        print("No structured llm.usage events found.", file=sys.stderr)
    write_rows(
        groups, observed_hours(window for window in windows if window is not None)
    )


if __name__ == "__main__":
    main()

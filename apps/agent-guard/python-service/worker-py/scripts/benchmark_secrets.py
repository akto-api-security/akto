"""Local scanner benchmark. Run the same script and interpreter against both source trees.

PYTHONPATH=src .venv/bin/python scripts/benchmark_secrets.py --workers 4 --rounds 50
Point PYTHONPATH at the base checkout's worker src directory to compare.
"""

import argparse
import base64
import gc
import json
import multiprocessing
import random
import resource
import statistics
import sys
import time
from concurrent.futures import ProcessPoolExecutor

import psutil

from scanners import secrets


def workload(seed):
    """One deterministic 100-scan mix. No production prompts or external services."""
    rng = random.Random(seed)
    prompt = "Please review the attached notes and summarize next steps for the June meeting. "

    def encode(data):
        return base64.b64encode(data.encode() if isinstance(data, str) else data).decode()

    def attachment(data):
        return json.dumps({"file": encode(data), "summary": "please read this report"})

    return (
        [prompt] * 40
        + ["export AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE"] * 5
        + [prompt * 53] * 12
        + [(prompt + "\n") * 32] * 4
        + [json.dumps({"ids": [str(rng.getrandbits(96)) for _ in range(60)]})] * 6
        + [attachment('{"password":"Blue7!"}')] * 8
        + [json.dumps([encode(prompt + str(i)) for i in range(32)])] * 2
        + [json.dumps([encode(prompt)] * 32)] * 3
        + [attachment(prompt * 39)] * 6
        + [attachment(rng.randbytes(3072))] * 4
        + [attachment(prompt * 630)] * 2
        + [attachment(rng.randbytes(49152)), attachment(prompt * 630 + "\npassword=Blue7!")]
        + [attachment("\n".join(f"row{i}: value{i}" for i in range(800)))]
        + [json.dumps([encode(json.dumps({"code": i, "state": "completed"})) for i in range(32)])] * 2
        + ["ENVIRONMENT=PRODUCTION\nLOG_LEVEL=DEBUG\nREGION=us-east-1"] * 3
    )


def run_worker(seed, rounds):
    rng = random.Random(seed)
    inputs = workload(seed)
    for text in set(inputs):
        secrets.scan("prompt", text, {})
    gc.collect()
    process = psutil.Process()
    rss_before = process.memory_info().rss
    durations = []
    start = time.perf_counter()
    cpu = time.process_time()
    for _ in range(rounds):
        rng.shuffle(inputs)
        for text in inputs:
            before = time.perf_counter_ns()
            secrets.scan("prompt", text, {})
            durations.append((time.perf_counter_ns() - before) / 1e6)
    cpu = time.process_time() - cpu
    end = time.perf_counter()
    growth = process.memory_info().rss - rss_before
    peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss * (1 if sys.platform == "darwin" else 1024)
    return durations, start, end, cpu, growth, peak


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--rounds", type=int, default=50)
    args = parser.parse_args()
    if min(args.workers, args.rounds) < 1:
        parser.error("workers and rounds must be positive")
    with ProcessPoolExecutor(args.workers, mp_context=multiprocessing.get_context("spawn")) as pool:
        results = list(pool.map(run_worker, range(args.workers), [args.rounds] * args.workers))
    timings, starts, ends, cpu_seconds, growth_bytes, peaks = zip(*results, strict=True)
    durations = [d for worker in timings for d in worker]
    percentiles = statistics.quantiles(durations, n=100, method="inclusive")
    print(f"{len(durations)} scans across {args.workers} workers")
    print(f"p50 {percentiles[49]:.3f} ms, p95 {percentiles[94]:.3f} ms, p99 {percentiles[98]:.3f} ms")
    print(f"Throughput {len(durations) / (max(ends) - min(starts)):.0f} scans/s")
    print(f"CPU {1000 * sum(cpu_seconds) / len(durations):.3f} ms/scan")
    print(
        f"Peak worker RSS {max(peaks) / 2**20:.2f} MiB, "
        f"mean RSS change after warmup {statistics.mean(growth_bytes) / 2**20:+.2f} MiB"
    )

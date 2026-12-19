"""Recalculate latency from archived request samples. No server required."""
import csv
import math
from pathlib import Path
from statistics import mean, median

ROOT = Path(__file__).parent


def rows(name):
    with (ROOT / name).open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def p95(values):
    return sorted(values)[math.ceil(len(values) * .95) - 1]


def check_june():
    samples = rows("june/jtl_samples.csv")
    assert len(samples) == 2400
    for expected in rows("june/jtl_summary.csv"):
        label = expected["label"]
        group = [s for s in samples if s["label"] == label]
        assert len(group) == int(expected["samples"]) == 600
        assert all(s["ok"] == "true" for s in group)
        times = [int(s["elapsed_ms"]) for s in group]
        assert abs(mean(times) - float(expected["mean_ms"])) < 1e-6
        assert p95(times) == float(expected["p95_ms"])
        print(f"{label}: mean {mean(times):.4f} ms, p95 {p95(times)} ms")


def check_december():
    micro, http = [], []
    for i in range(1, 4):
        micro.extend(rows(f"december/micro-{i}.csv"))
        batch = rows(f"december/http-{i}.csv")
        assert len(batch) == 360
        assert all(r["concurrency"] == "30" and r["code"] == "200"
                   and r["bytes"] == "2624" and not r["error"] for r in batch)
        for variant in ("cohortIndex", "cohortFullHeap", "cohortFinal"):
            assert {int(r["request"]) for r in batch if r["variant"] == variant} == set(range(120))
        http.extend(batch)
    assert len({r["sha256"] for r in http}) == 1
    for variant, expected in [("cohortIndex", 35.9026), ("cohortFullHeap", 24.4735),
                              ("cohortFinal", 30.0277)]:
        times = [int(r["ns"]) / 1e6 for r in http if r["variant"] == variant]
        assert p95(times) == expected
        print(f"{variant}: pooled p95 {p95(times):.4f} ms")
    for n, k, variant, expected in [(100000, 12, "sort", 21.2942), (100000, 12, "heap", 0.8252),
                                    (5000, 21, "text", 1.0473), (5000, 21, "mask", 0.6218)]:
        times = [int(r["ns"]) / 1e6 for r in micro if r["variant"] == variant
                 and int(r["n"]) == n and int(r["k"]) == k and r["distribution"] == "uniform"]
        assert len(times) == 15 and median(times) == expected
        print(f"{variant}: median {median(times):.4f} ms, p95 {p95(times):.4f} ms")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run without -O to enable checks")
    check_june()
    check_december()

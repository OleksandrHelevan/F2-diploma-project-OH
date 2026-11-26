import csv
import json
import pathlib
import sys

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

RESULTS = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "results/lab8")
OUT = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "../docs/img/lab8")
OUT.mkdir(parents=True, exist_ok=True)
BLUE, ORANGE, GREEN, RED = "#4c78a8", "#f58518", "#54a24b", "#e45756"


def load(name):
    path = RESULTS / f"{name}.json"
    return json.loads(path.read_text(encoding="utf-8-sig")) if path.exists() else None


def runs(prefix):
    return [json.loads(path.read_text(encoding="utf-8-sig")) for path in sorted(RESULTS.glob(f"{prefix}-r[0-9].json"))]


def average(reports, field, counter=False):
    values = [(r["counters"][field] if counter else r[field]) for r in reports]
    return sum(values) / len(values) if values else 0


def stampede():
    names = [("stampede-none", "unprotected"), ("stampede-single-flight", "single-flight"),
             ("stampede-lock", "distributed lock"), ("stampede-swr", "SWR")]
    groups = [(label, runs(name)) for name, label in names]
    groups = [(label, reports) for label, reports in groups if reports]
    fig, (left, middle, right) = plt.subplots(1, 3, figsize=(14, 4.2))
    labels = [label for label, _ in groups]
    colors = [RED, GREEN, GREEN, GREEN][: len(labels)]
    left.bar(labels, [average(r, "dbLoads", True) for _, r in groups], color=colors)
    left.set_title("Database loads for one cold key (mean of 3)")
    left.set_ylabel("loads")
    middle.bar([i - 0.2 for i in range(len(labels))], [average(r, "p95Ms") for _, r in groups], 0.4, label="p95", color=BLUE)
    middle.bar([i + 0.2 for i in range(len(labels))], [average(r, "p99Ms") for _, r in groups], 0.4, label="p99", color=ORANGE)
    middle.set_xticks(range(len(labels)))
    middle.set_xticklabels(labels)
    middle.set_title("Latency of the burst (mean of 3)")
    middle.set_ylabel("ms")
    middle.legend()
    right.bar(labels, [average(r, "errorRate") * 100 for _, r in groups], color=colors)
    right.set_title("Failed requests")
    right.set_ylabel("%")
    for axis in (left, middle, right):
        axis.tick_params(axis="x", labelsize=8)
    fig.tight_layout()
    fig.savefig(OUT / "stampede.png", dpi=130)
    plt.close(fig)


def series(name):
    path = RESULTS / f"{name}-dbloads.csv"
    if not path.exists():
        return [], []
    seconds, deltas, previous = [], [], None
    for row in csv.DictReader(path.open(encoding="utf-8-sig")):
        value = int(row["dbLoads"])
        if previous is not None:
            seconds.append(float(row["second"]))
            deltas.append(max(value - previous, 0))
        previous = value
    return seconds, deltas


def avalanche():
    fig, ax = plt.subplots(figsize=(9, 4))
    for name, label, color in (("avalanche-no-jitter", "TTL jitter 0%", RED), ("avalanche-jitter-50", "TTL jitter 50%", GREEN)):
        seconds, deltas = series(name)
        if seconds:
            ax.plot(seconds, deltas, label=label, color=color, linewidth=1.6)
    ax.set_xlabel("seconds since the start of the sampler")
    ax.set_ylabel("database loads per second")
    ax.set_title("Cache avalanche: 100 keys, TTL 20 s, 150 req/s")
    ax.legend()
    fig.tight_layout()
    fig.savefig(OUT / "avalanche.png", dpi=130)
    plt.close(fig)


def penetration():
    names = [("penetration-unprotected", "no negative caching"), ("penetration-negative-cache", "negative caching 15 s")]
    reports = [(label, load(name)) for name, label in names]
    reports = [(label, report) for label, report in reports if report]
    fig, (left, right) = plt.subplots(1, 2, figsize=(10, 4))
    labels = [label for label, _ in reports]
    left.bar(labels, [r["counters"]["dbLoads"] for _, r in reports], color=[RED, GREEN][: len(labels)])
    left.set_title("Database lookups of non-existent ids")
    right.bar(labels, [r["rps"] for _, r in reports], color=[RED, GREEN][: len(labels)])
    right.set_title("Throughput, req/s")
    fig.tight_layout()
    fig.savefig(OUT / "penetration.png", dpi=130)
    plt.close(fig)


stampede()
avalanche()
penetration()
print("charts written to", OUT)

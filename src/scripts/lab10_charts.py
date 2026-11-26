import json
import pathlib
import sys

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

RESULTS = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "results")
OUT = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "../docs/img/lab10")
OUT.mkdir(parents=True, exist_ok=True)
BLUE, ORANGE, GREEN, RED = "#4c78a8", "#f58518", "#54a24b", "#e45756"


def load(path):
    p = RESULTS / path
    return json.loads(p.read_text(encoding="utf-8-sig")) if p.exists() else None


def baseline_vs_final():
    scenarios = [("a", "A: Read-Intensive"), ("b", "B: Write-Intensive"), ("c", "C: Complex Workflow")]
    fig, axes = plt.subplots(2, 3, figsize=(15, 7))
    for col, (key, title) in enumerate(scenarios):
        base = load(f"lab10-baseline/single-{key}.json")
        final = load(f"lab10-final/single-{key}.json")
        if not base or not final:
            continue
        for series, label, color in ((base, "baseline (Lab 5/6 build)", BLUE), (final, "final", GREEN)):
            rows = series["rows"]
            vus = [r["vus"] for r in rows]
            axes[0][col].plot(vus, [r["rps"] for r in rows], marker="o", label=label, color=color)
            axes[1][col].plot(vus, [r["p95Ms"] for r in rows], marker="o", label=label, color=color)
        axes[0][col].set_title(title)
        axes[0][col].set_ylabel("throughput, RPS")
        axes[1][col].set_ylabel("p95, ms")
        axes[1][col].set_xlabel("VUs")
        axes[1][col].set_yscale("log")
        axes[0][col].legend(fontsize=8)
    fig.tight_layout()
    fig.savefig(OUT / "baseline-vs-final.png", dpi=130)
    plt.close(fig)


def ablation():
    groups = [
        ("Кеш", [("caching-disabled", "вимкнено"), ("caching-enabled", "увімкнено")]),
        ("Інстанси user-service", [("scaling-1-instance", "1"), ("scaling-2-instances", "2"), ("scaling-3-instances", "3")]),
        ("Реплікація БД (БД 0.3 CPU)", [("replication-single-primary", "Primary"), ("replication-1-replica", "+1 Replica"), ("replication-2-replicas", "+2 Replicas")]),
    ]
    fig, axes = plt.subplots(1, 3, figsize=(15, 4.2))
    for axis, (title, runs) in zip(axes, groups):
        labels, rps = [], []
        for name, label in runs:
            report = load(f"lab10-ablation/{name}.json")
            if report:
                labels.append(label)
                rps.append(report["rows"][-1]["rps"])
        axis.bar(labels, rps, color=[BLUE, ORANGE, GREEN][: len(labels)])
        axis.set_title(f"{title} (200 VU)")
        axis.set_ylabel("RPS")
    fig.tight_layout()
    fig.savefig(OUT / "ablation.png", dpi=130)
    plt.close(fig)


baseline_vs_final()
ablation()
print("charts written to", OUT)

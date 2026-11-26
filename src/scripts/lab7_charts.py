import json
import pathlib
import sys

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

RESULTS = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "results/lab7")
OUT = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "../docs/img/lab7")
OUT.mkdir(parents=True, exist_ok=True)
BLUE, ORANGE, GREEN, RED = "#4c78a8", "#f58518", "#54a24b", "#e45756"


def load(name):
    path = RESULTS / name
    return json.loads(path.read_text(encoding="utf-8-sig")) if path.exists() else None


def last_row(report):
    return report["rows"][-1] if report else None


def shard_cpu(run):
    env = load(f"{run}-env.json")
    result = {}
    if env:
        for item in env["cpuProfile"]:
            if "sites-db-a" in item["container"]:
                result["shard-a"] = item["p90CpuPercent"]
            if "sites-db-b" in item["container"]:
                result["shard-b"] = item["p90CpuPercent"]
    return result


def hot_shard():
    cases = [("hot-company-key", "key = company\n(hot tenant 80%)"), ("hot-composite-key", "key = composite\n(company + entropy)")]
    fig, axes = plt.subplots(1, 3, figsize=(14, 4.2))
    for index, (run, title) in enumerate(cases):
        distribution = load(f"distribution-{run}.json")
        if not distribution:
            continue
        shards = distribution["shards"]
        positions = range(len(shards))
        axes[0].bar([p + index * 0.38 for p in positions], [s["rowsPct"] for s in shards], 0.38,
                    label=title.replace("\n", " "), color=[BLUE, ORANGE][index])
    axes[0].set_xticks([0.19, 1.19])
    axes[0].set_xticklabels(["shard-a", "shard-b"])
    axes[0].set_ylabel("share of rows, %")
    axes[0].set_title("Data distribution")
    axes[0].legend(fontsize=8)
    for index, (run, title) in enumerate(cases):
        cpu = shard_cpu(run)
        axes[1].bar([0 + index * 0.38, 1 + index * 0.38], [cpu.get("shard-a", 0), cpu.get("shard-b", 0)], 0.38,
                    label=title.replace("\n", " "), color=[BLUE, ORANGE][index])
    axes[1].set_xticks([0.19, 1.19])
    axes[1].set_xticklabels(["shard-a", "shard-b"])
    axes[1].set_ylabel("p90 CPU of the database container, %")
    axes[1].set_title("Shard CPU under write load")
    axes[1].legend(fontsize=8)
    labels, p95, p99 = [], [], []
    for run, title in cases:
        row = last_row(load(f"{run}.json"))
        if row:
            labels.append(title.replace("\n", " "))
            p95.append(row["p95Ms"])
            p99.append(row["p99Ms"])
    positions = range(len(labels))
    axes[2].bar([p - 0.2 for p in positions], p95, 0.4, label="p95", color=BLUE)
    axes[2].bar([p + 0.2 for p in positions], p99, 0.4, label="p99", color=RED)
    axes[2].set_xticks(list(positions))
    axes[2].set_xticklabels(labels, fontsize=8)
    axes[2].set_ylabel("latency, ms (top stage)")
    axes[2].set_title("Write latency")
    axes[2].legend()
    fig.tight_layout()
    fig.savefig(OUT / "hot-shard.png", dpi=130)
    plt.close(fig)


def benchmark():
    modes = [("write", "write (POST)"), ("read-local", "shard-local read"), ("fanout", "cross-shard fan-out")]
    fig, (left, right) = plt.subplots(1, 2, figsize=(12, 4.2))
    for index, (topology, color) in enumerate([("single", BLUE), ("sharded", GREEN)]):
        rps, p95 = [], []
        for mode, _ in modes:
            row = last_row(load(f"bench-{topology}-{mode}.json"))
            rps.append(row["rps"] if row else 0)
            p95.append(row["p95Ms"] if row else 0)
        positions = range(len(modes))
        left.bar([p + index * 0.38 for p in positions], rps, 0.38, label=topology, color=color)
        right.bar([p + index * 0.38 for p in positions], p95, 0.38, label=topology, color=color)
    for axis, title, label in ((left, "Throughput at the top stage", "RPS"), (right, "p95 latency at the top stage", "ms")):
        axis.set_xticks([0.19, 1.19, 2.19])
        axis.set_xticklabels([name for _, name in modes])
        axis.set_title(title)
        axis.set_ylabel(label)
        axis.legend()
    fig.tight_layout()
    fig.savefig(OUT / "single-vs-sharded.png", dpi=130)
    plt.close(fig)


def reshard():
    fig, ax = plt.subplots(figsize=(6.5, 4))
    targets = [3, 4]
    modulo, consistent = [], []
    for target in targets:
        plan = load(f"reshard-2-to-{target}.json")
        modulo.append(plan["modulo"]["movedRowsPct"] if plan else 0)
        consistent.append(plan["consistent"]["movedRowsPct"] if plan else 0)
    ax.bar([0 - 0.2, 1 - 0.2], modulo, 0.4, label="key % N (virtual buckets, modulo)", color=RED)
    ax.bar([0 + 0.2, 1 + 0.2], consistent, 0.4, label="consistent hashing", color=GREEN)
    ax.plot([-0.4, 0.4], [33.3, 33.3], "k--", linewidth=1)
    ax.plot([0.6, 1.4], [50, 50], "k--", linewidth=1, label="ideal 1 - N_old/N_new")
    ax.set_xticks([0, 1])
    ax.set_xticklabels(["2 -> 3 shards", "2 -> 4 shards"])
    ax.set_ylabel("rows to move, %")
    ax.legend(fontsize=8)
    ax.set_title("Resharding cost")
    fig.tight_layout()
    fig.savefig(OUT / "resharding.png", dpi=130)
    plt.close(fig)


hot_shard()
benchmark()
reshard()
print("charts written to", OUT)

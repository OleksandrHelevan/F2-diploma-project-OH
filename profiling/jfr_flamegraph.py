import html
import pathlib
import re
import subprocess
import sys
from collections import Counter

JFR = sys.argv[1]
OUT = pathlib.Path(sys.argv[2])
EVENT = sys.argv[3] if len(sys.argv) > 3 else "jdk.ExecutionSample"
TITLE = sys.argv[4] if len(sys.argv) > 4 else "CPU flame graph"
OUT.mkdir(parents=True, exist_ok=True)

text = subprocess.run(
    ["jfr", "print", "--events", EVENT, "--stack-depth", "64", JFR],
    capture_output=True, text=True, encoding="utf-8", errors="replace", check=True,
).stdout

FRAME = re.compile(r"^\s+([\w.$<>\[\]/]+)\(.*?\)(?:\s+line:.*)?$")
WINDOW = int(sys.argv[5]) if len(sys.argv) > 5 else 0
events = []
current = None
when = 0.0
thread = ""
for line in text.splitlines():
    stripped = line.strip()
    if stripped.startswith("startTime ="):
        clock = stripped.split("=")[1].strip().split(" ")[0]
        h, m, sec = clock.split(":")
        when = int(h) * 3600 + int(m) * 60 + float(sec)
    elif stripped.startswith("sampledThread ="):
        thread = stripped.split('"')[1] if '"' in stripped else ""
    elif stripped.startswith("stackTrace = ["):
        current = []
    elif current is not None and stripped == "]":
        if current:
            events.append((when, thread, tuple(reversed(current))))
        current = None
    elif current is not None:
        match = FRAME.match(line)
        if match:
            current.append(match.group(1))
        elif stripped and not stripped.startswith("..."):
            current.append(stripped.split("(")[0])

window_note = ""
if WINDOW and events:
    http = [e for e in events if e[1].startswith("http-nio")]
    per_second = Counter(int(e[0]) for e in http)
    if per_second:
        best = max(range(min(per_second), max(per_second) - WINDOW + 2),
                   key=lambda start: sum(per_second.get(start + i, 0) for i in range(WINDOW)))
        events = [e for e in events if best <= e[0] < best + WINDOW and e[1].startswith("http-nio")]
        window_note = f"steady-state window: {WINDOW} s starting at second {best}, HTTP worker threads only"

stacks = Counter(e[2] for e in events)

total = sum(stacks.values())
(OUT / "folded.txt").write_text(
    "\n".join(f"{';'.join(stack)} {count}" for stack, count in stacks.most_common()), encoding="utf-8")


def category(frame):
    rules = [
        ("com.bricklayers", "application"),
        ("org.springframework.security", "spring-security"),
        ("com.nimbusds", "jwt (nimbus)"),
        ("org.springframework.data.redis", "redis client"),
        ("io.lettuce", "redis client"),
        ("org.hibernate", "hibernate"),
        ("org.postgresql", "postgres driver"),
        ("com.zaxxer.hikari", "hikari pool"),
        ("tools.jackson", "jackson json"),
        ("com.fasterxml", "jackson json"),
        ("org.apache.tomcat", "tomcat"),
        ("org.apache.catalina", "tomcat"),
        ("org.apache.coyote", "tomcat"),
        ("org.springframework.web", "spring web"),
        ("org.springframework", "spring other"),
        ("sun.nio", "nio / network"),
        ("java.net", "nio / network"),
        ("java.security", "crypto"),
        ("sun.security", "crypto"),
        ("javax.crypto", "crypto"),
        ("java.util.concurrent", "concurrency"),
        ("jdk.internal", "jdk internal"),
        ("java.", "jdk"),
    ]
    for prefix, name in rules:
        if frame.startswith(prefix):
            return name
    return "other"


self_time = Counter()
inclusive = Counter()
by_category_self = Counter()
for stack, count in stacks.items():
    if not stack:
        continue
    self_time[stack[-1]] += count
    by_category_self[category(stack[-1])] += count
    for frame in set(stack):
        inclusive[frame] += count


def pct(value):
    return f"{100.0 * value / total:5.1f}%" if total else "0%"


report = [f"# {TITLE}", "", f"Samples: {total}" + (f" ({window_note})" if window_note else ""), "", "## Self time by category", "", "| Category | Samples | Share |", "|---|---:|---:|"]
for name, count in by_category_self.most_common():
    report.append(f"| {name} | {count} | {pct(count)} |")
report += ["", "## Top 25 methods by self time", "", "| Method | Samples | Share |", "|---|---:|---:|"]
for frame, count in self_time.most_common(25):
    report.append(f"| `{frame}` | {count} | {pct(count)} |")
report += ["", "## Top 25 methods by inclusive time (on the stack)", "", "| Method | Samples | Share |", "|---|---:|---:|"]
for frame, count in inclusive.most_common(25):
    report.append(f"| `{frame}` | {count} | {pct(count)} |")
(OUT / "summary.md").write_text("\n".join(report) + "\n", encoding="utf-8")

tree = {"name": "all", "value": 0, "children": {}}
for stack, count in stacks.items():
    node = tree
    node["value"] += count
    for frame in stack:
        node = node["children"].setdefault(frame, {"name": frame, "value": 0, "children": {}})
        node["value"] += count

WIDTH, ROW, MIN_PX = 1400.0, 16, 0.6
rects = []
max_depth = 0


def layout(node, x, depth):
    global max_depth
    width = WIDTH * node["value"] / total if total else 0
    if width < MIN_PX:
        return
    max_depth = max(max_depth, depth)
    rects.append((x, depth, width, node["name"], node["value"]))
    cursor = x
    for child in sorted(node["children"].values(), key=lambda c: c["name"]):
        layout(child, cursor, depth + 1)
        cursor += WIDTH * child["value"] / total


layout(tree, 0.0, 0)
PALETTE = {
    "application": "#e45756", "spring-security": "#f58518", "jwt (nimbus)": "#eeca3b", "redis client": "#b279a2",
    "hibernate": "#54a24b", "postgres driver": "#4c78a8", "hikari pool": "#72b7b2", "jackson json": "#9d755d",
    "tomcat": "#bab0ac", "spring web": "#ff9da6", "spring other": "#d4a373", "nio / network": "#a0cbe8",
    "crypto": "#f2cf5b", "concurrency": "#8cd17d", "jdk internal": "#c9c9c9", "jdk": "#d9d9d9", "other": "#e0e0e0",
}
height = (max_depth + 3) * ROW
parts = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH + 20}" height="{height}" font-family="monospace" font-size="11">',
         f'<text x="10" y="14" font-size="13" font-weight="bold">{html.escape(TITLE)} ({total} samples)</text>']
for x, depth, width, name, value in rects:
    y = height - (depth + 1) * ROW - 4
    fill = "#f0f0f0" if depth == 0 else PALETTE.get(category(name), "#e0e0e0")
    label = name if width > 40 else ""
    shown = label[: int(width / 6.5)] if label else ""
    parts.append(f'<g><title>{html.escape(name)} ({value} samples, {pct(value).strip()})</title>'
                 f'<rect x="{x + 10:.1f}" y="{y}" width="{width - 0.5:.1f}" height="{ROW - 1}" fill="{fill}" stroke="#fff" stroke-width="0.3"/>'
                 f'<text x="{x + 13:.1f}" y="{y + 11}">{html.escape(shown)}</text></g>')
parts.append("</svg>")
(OUT / "flamegraph.svg").write_text("\n".join(parts), encoding="utf-8")
print(f"{EVENT}: {total} samples -> {OUT}")

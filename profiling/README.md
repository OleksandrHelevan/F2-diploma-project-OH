# profiling: артефакти Лабораторної №9

Звіт: [docs/lab9-profiling.md](../docs/lab9-profiling.md).

| Файл / тека | Що це |
|---|---|
| `profile-lab9.ps1` | Запускає `user-service` (1 репліка × 1 CPU) із JFR, навантажує сценарієм A, витягує запис і будує flame graph |
| `run-lab9-ab.ps1` | A/B: 4 конфігурації кешу × 2 повтори (таймаут Redis, поріг breaker) |
| `jfr_flamegraph.py` | `jfr print` → folded stacks → `flamegraph.svg` і `summary.md` (self / inclusive); `45` в кінці означає «стабільне вікно 45 с» |
| `artifacts/before`, `artifacts/after` | `cpu/` і `alloc/` (`flamegraph.svg`, `summary.md`, `folded.txt`), `pg-counters.txt`. Самі `.jfr` (≈ 16 МБ) у git не додаються |
| `artifacts/explain/explain-analyze.txt` | `EXPLAIN (ANALYZE, BUFFERS)` трьох запитів сценарію |

Відкрити flame graph: `artifacts/before/cpu/flamegraph.svg` у браузері (наведення показує метод і частку семплів).
Повторно проаналізувати запис: `jfr print --events jdk.ExecutionSample artifacts/before/lab9.jfr`.

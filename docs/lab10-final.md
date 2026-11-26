# Лабораторна №10: Final Optimization і Architecture Review

Підсумок проєкту Bricklayers: фінальна архітектура, контрольний прогін проти baseline з Lab 5, атрибуція покращень, межі
масштабування, відмови під навантаженням, SPOF, консистентність і вартість складності.
`market-service` не змінювався і в цей аналіз не входить.

## 1. Фінальна архітектура (C4, Container Level)

Лише фактично реалізовані компоненти. `Shard Router` і шарди (Lab 7) належать `site-service`; реплікація Primary/Replica (Lab 6) належить
`users_db`. Шарди `site-service` самі не мають реплік (див. SPOF).

```mermaid
flowchart TB
    CL[Клієнт: браузер / k6]
    subgraph EDGE[Вхід]
        LB[HAProxy: балансування, health checks]
    end
    subgraph APP[Застосунки, stateless]
        U[user-service x2<br/>REST + gRPC]
        C[chat-service x2<br/>WebSocket / STOMP]
        N[notification-service x2<br/>outbox + Quartz]
        S[site-service x1<br/>Shard Router]
    end
    KC[Keycloak<br/>OIDC, JWT]
    R[(Redis<br/>кеш профілів, sticky, pub/sub)]
    subgraph USERS[users_db, Lab 6]
        P[(Primary)]
        RP[(Replica, hot standby)]
    end
    subgraph SHARDS[sites_db, Lab 7]
        SA[(Shard A)]
        SB[(Shard B)]
    end
    NDB[(notifications_db<br/>outbox + Quartz)]
    MQ{{RabbitMQ<br/>site.events}}
    MG[(MongoDB Atlas<br/>повідомлення чату)]

    CL --> LB
    LB --> U & C & N & S
    CL -. OIDC .-> KC
    U & C & N & S -. перевірка JWT, JWK .-> KC
    U --> R
    C <--> R
    U -->|запис, строгі читання| P
    U -->|eventual читання| RP
    P -->|WAL streaming| RP
    S -->|bucket -> shard| SA & SB
    S -. outbox після commit .-> MQ --> N
    N --> NDB
    U -. HTTP async .-> N
    C --> MG
    S -. HTTP / Feign / gRPC .-> U
```

| Шар | Компонент | Роль | Масштабування / надійність |
|---|---|---|---|
| Вхід | HAProxy | Round robin / least conn / IP hash, активні health checks (`GET /health`, 1 с), DNS-виявлення реплік | **один екземпляр** |
| Застосунки | `user-service` ×2 | Профілі, адмін, довідник колег; Redis-кеш із захистом (Lab 4, 8) | stateless, горизонтально |
| | `chat-service` ×2 | Чати, WebSocket; події між репліками через Redis pub/sub (Lab 2) | stateless |
| | `notification-service` ×2 | Outbox листів, Quartz-кластер, споживач RabbitMQ | кластер Quartz, ідемпотентність |
| | `site-service` ×1 | Об'єкти будівництва, `ShardRouter`, outbox подій | 2 шарди за `company_id` |
| Кеш | Redis | Профілі (TTL + jitter), sticky-ключі read-your-writes, pub/sub чату | **один вузол**, відмову переживає breaker |
| Дані | PostgreSQL `users_db` Primary + Replica | Запис / eventual-читання (Lab 6) | async-реплікація, ручний failover |
| | PostgreSQL Shard A / B | Дані `site-service` (Lab 7) | без реплік |
| | MongoDB Atlas | Повідомлення чату | керований кластер провайдера |
| Ідентичність | Keycloak | OIDC, JWT, Admin API | **один вузол** (dev mode, вбудована БД) |
| Брокер | RabbitMQ | Події об'єктів (Extra) | **один вузол**, durable-черги |

## 2. Request Flow: «прораб відкриває довідник колег»

Один наскрізний сценарій: `GET /api/v1/users` (сценарій A з Lab 5). Затримки розраховано з **виміряних** величин: повна затримка
з k6 при 10 VU (p50 ≈ 6 мс, p95 ≈ 89 мс), частки CPU з flame graph Lab 9 (≈ 6.9 мс CPU на запит) і час `EXPLAIN ANALYZE` (≈ 1 мс).
При 100 VU p50 зростає до 101 мс, і різниця складається з черги на CPU реплік (CPU-bound, див. §4).

| # | Крок | Типова затримка | Failure Mode | Захисний механізм (Fallback) |
|---|---|---|---|---|
| 1 | Клієнт → HAProxy | < 1 мс | Відмова балансувальника | **немає** (SPOF, див. §6). Бекенд повільний: `timeout server 30s` |
| 2 | HAProxy → репліка `user-service` | ≈ 1 мс | Репліка впала або завислa | Health check `GET /health` раз на 1 с, `fall 2`: репліка виводиться за ≈ 2 с; `retries 2`, `option redispatch` повторюють запит на іншій |
| 3 | Перевірка JWT (Spring Security) | ≈ 0.7 мс CPU (10 % профілю) | Keycloak недоступний | Ключі JWK кешуються в застосунку: уже виданий токен перевіряється без Keycloak; закінчився токен → 401 |
| 4 | `@CurrentUserId`: профіль з Redis | 0.5–1 мс (HIT) | Redis недоступний або повільний | Circuit breaker: після 5 збоїв поспіль 5 с читання напряму з PostgreSQL Primary (≈ 1 мс); промах кешу під навантаженням: single-flight (Lab 8) |
| 5 | `getColleagues`: запит у БД | ≈ 1 мс виконання, ≈ 14 % CPU (Hibernate) | Replica недоступна / відстає | Читання з Replica (eventual); Replica впала → Primary (перший такий запит ≈ 1.3 с, далі breaker); після запису клієнт 5 с читає Primary (read-your-writes) |
| 6 | Мапінг + JSON | ≈ 0.5 мс (6 % профілю) | Помилка серіалізації | Глобальний обробник помилок (500 з тілом) |
| 7 | Відповідь → HAProxy → клієнт | ≈ 1 мс | | |

Збій на кроці 4 чи 5 не зупиняє запит: він **деградує** (повільніше й з навантаженням на Primary), а не падає. Кроки 1 (LB) і 3 (Keycloak для нових
токенів) відмову переживають гірше, див. §5 і §6.

## 3. Baseline vs Final Verification

**Методика.** Порівнюється не з числами чотириденної давнини, а з **тим самим кодом Lab 5/6 (коміт `793ae01`), зібраним в образ `labs-baseline`**, і фінальним образом, **в одній сесії**, з тією самою конфігурацією: 2 репліки `user-service` × 1 CPU, PostgreSQL 2 CPU, один Primary без реплік, Redis-кеш увімкнено, k6 `cpus: 4`, ті самі сценарії A/B/C і профіль навантаження Lab 5 (розігрів 60 с @ 20 VU, потім 10 → 25 → 50 → 100 → 200 VU по 30 с). Варіанти чергуються (A-baseline, A-final, B-baseline, ...), щоб дрейф стану хоста не накопичувався на одному з них. Скрипт: [run-lab10.ps1](../src/scripts/run-lab10.ps1).

Визначення: **Stable Throughput** це найбільший RPS на сходинці з часткою помилок ≤ 1 %; **Saturation Threshold** це перша кількість VU, після якої подвоєння навантаження дає менше +10 % throughput; затримки наведено на сходинці 100 VU (спільній для обох варіантів); **Error Rate at Saturation** це частка помилок на сходинці 200 VU. Числа Lab 5, записані 4 дні тому (≈ 320 RPS для A при 200 VU), у таблицю не беруться: хост тоді працював в іншому стані (інші контейнери, інший RabbitMQ), тож порівнювати можна тільки в одній сесії.

### Сценарій A: Read-Intensive

| Метрика продуктивності | Початковий стан (Lab 5/6 build) | Фінальний стан (Final) | Приріст / Оптимізація (%) |
|---|---:|---:|---:|
| Stable Throughput (RPS) | 701.8 (50 VU) | 874.9 (200 VU) | +25 % |
| p50 Latency, мс (100 VU) | 17 | 101 | +484 % |
| p95 Latency, мс (100 VU) | 501 | 293 | -42 % |
| p99 Tail Latency, мс (100 VU) | 889 | 395 | -56 % |
| Error Rate at Saturation, % (200 VU) | 0.02 | 0.00 | -0.02 п.п. |
| Saturation Threshold (Target VUs) | 50 | 100 | |

| VU | Baseline RPS | Baseline p95 / p99, мс | Baseline err % | Final RPS | Final p95 / p99, мс | Final err % |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 357.3 | 90 / 96 | 0.00 | 327.4 | 89 / 94 | 0.00 |
| 25 | 482.9 | 112 / 197 | 0.00 | 455.3 | 102 / 189 | 0.00 |
| 50 | 701.8 | 196 / 293 | 0.00 | 620.2 | 193 / 213 | 0.00 |
| 100 | 701.6 | 501 / 889 | 0.00 | 811.5 | 293 / 395 | 0.00 |
| 200 | 674.4 | 1208 / 2489 | 0.02 | 874.9 | 597 / 802 | 0.00 |

### Сценарій B: Write-Intensive

| Метрика продуктивності | Початковий стан (Lab 5/6 build) | Фінальний стан (Final) | Приріст / Оптимізація (%) |
|---|---:|---:|---:|
| Stable Throughput (RPS) | 105.0 (100 VU) | 126.7 (100 VU) | +21 % |
| p50 Latency, мс (100 VU) | 809 | 691 | -15 % |
| p95 Latency, мс (100 VU) | 2381 | 1911 | -20 % |
| p99 Tail Latency, мс (100 VU) | 3101 | 2505 | -19 % |
| Error Rate at Saturation, % (200 VU) | 7.21 | 4.86 | -2.36 п.п. |
| Saturation Threshold (Target VUs) | 10 | 50 | |

| VU | Baseline RPS | Baseline p95 / p99, мс | Baseline err % | Final RPS | Final p95 / p99, мс | Final err % |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 91.7 | 396 / 615 | 68.25 | 51.5 | 298 / 392 | 0.00 |
| 25 | 55.0 | 700 / 4590 | 0.12 | 91.0 | 500 / 976 | 0.00 |
| 50 | 70.3 | 1492 / 2026 | 0.00 | 121.7 | 925 / 1234 | 0.00 |
| 100 | 105.0 | 2381 / 3101 | 0.03 | 126.7 | 1911 / 2505 | 0.00 |
| 200 | 99.3 | 6497 / 8805 | 7.21 | 94.7 | 11275 / 17994 | 4.86 |

### Сценарій C: Complex Workflow

| Метрика продуктивності | Початковий стан (Lab 5/6 build) | Фінальний стан (Final) | Приріст / Оптимізація (%) |
|---|---:|---:|---:|
| Stable Throughput (RPS) | 215.9 (25 VU) | 238.1 (50 VU) | +10 % |
| p50 Latency, мс (100 VU) | 184 | 185 | +1 % |
| p95 Latency, мс (100 VU) | 1402 | 1300 | -7 % |
| p99 Tail Latency, мс (100 VU) | 2380 | 2198 | -8 % |
| Error Rate at Saturation, % (200 VU) | 21.04 | 20.15 | -0.90 п.п. |
| Saturation Threshold (Target VUs) | 100 | 100 | |

| VU | Baseline RPS | Baseline p95 / p99, мс | Baseline err % | Final RPS | Final p95 / p99, мс | Final err % |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 182.8 | 179 / 204 | 0.00 | 141.9 | 204 / 297 | 0.00 |
| 25 | 215.9 | 375 / 517 | 0.00 | 194.4 | 388 / 498 | 0.00 |
| 50 | 250.9 | 686 / 1000 | 1.63 | 238.1 | 649 / 904 | 0.56 |
| 100 | 288.1 | 1402 / 2380 | 11.37 | 293.7 | 1300 / 2198 | 12.16 |
| 200 | 312.4 | 2587 / 8889 | 21.04 | 279.5 | 2961 / 9404 | 20.15 |

![Baseline vs Final](img/lab10/baseline-vs-final.png)

**Читання результатів.**
- **Сценарій A (читання)** покращився найпомітніше: при 200 VU throughput 674 → 875 RPS (+30 %), p95 1208 → 597 мс (-51 %), p99 2489 → 802 мс. Це прямий наслідок виправлення Lab 9 (кеш більше не обходиться під навантаженням).
- **Сценарії B і C (запис, змішаний)** в межах шуму вимірювань (±10–20 %): їх обмежують **Keycloak Admin API** і єдиний запис у PostgreSQL, а не кеш читання. Оптимізації Lab 8–9 їх не торкаються, і чесно це не слід видавати за покращення. Перший ступінь сценарію B baseline-варіанта (10 VU) містить холодний старт Keycloak після перестворення контейнера (68 % помилок), тому його не слід порівнювати.
- Насичення сценарію A у фінальному варіанті настає пізніше (50 → 100 VU), а на 200 VU помилок немає. Для B і C поріг насичення нестабільний через шум і Keycloak (визначення порогу чутливе до одного ступеня).
- Рядок «p50 при 100 VU: 17 → 101 мс (+484 %)» у сценарії A **не є погіршенням**: p50 baseline-варіанта при 100 VU бімодальний (частина запитів обслуговується миттєво, а решта в черзі на CPU; p95 при цьому 501 мс), а фінальний варіант дає рівномірнішу картину. Показники, що характеризують користувача, це p95/p99: −42 % і −56 %.
- Для B і C під навантаженням 200 VU CPU Keycloak сягає ≈ 340 % (більше, ніж у `user-service`), див. §4.2.

## 4. Атрибуція покращень і межі масштабування

### 4.1 Attribution of Improvements

Кожне покращення прив'язане до компонента й до вимірювання, де воно підтверджене. Абляційні прогони (кеш, інстанси, реплікація) зроблено з фінальним кодом, коротшими ступенями (50/100/200 VU по 20 с), тому їх абсолютні RPS не порівнюються з §3; важлива різниця всередині кожної групи.

| Метрика, що покращилась | Конкретна оптимізація (компонент) | Підтвердження | Ефект |
|---|---|---|---|
| p95 читання, навантаження на БД | **Redis Cache-Aside** (Lab 4) | абляція, 200 VU | 424 → 391 RPS (-8 %), p95 1764 → 1696 мс |
| Throughput читання | **Горизонтальне масштабування** `user-service` (Lab 3) | абляція, 200 VU | 1 → 2 → 3 інстанси: 271 → 298 → 495 RPS, p95 2200 → 1309 → 1744 мс |
| Throughput читання при DB-bound (БД 0.3 CPU) | **Read Replica** (Lab 6) | абляція, 200 VU | Primary → +1 → +2 Replica: 844 → 919 → 1902 RPS |
| Throughput і p95 читання під насиченням CPU | **Усунення обходу кешу** (breaker + таймаут Redis, Lab 9) | §3, сценарій A, одна сесія | див. §3: p95 −50 %, throughput +30 % при 200 VU; A/B Lab 9: +47 % |
| Сплески p99 і навантаження на БД при промаху ключа | **Stampede protection**: single-flight / lock (Lab 8) | `CacheStampedeIT`, експеримент 1 | запитів до БД на холодний ключ 135 → 1–2; p95 стампіду −38 % |
| Пікове навантаження на БД при масовому спливанні TTL | **TTL jitter** (Lab 8) | експеримент 2 | пік 50 → 16 завантажень/с |
| Throughput запису `site-service` | **Шардинг** (Lab 7) | single vs sharded | 323 → 555 RPS (+72 %) |
| Навантаження БД при запитах до неіснуючих ключів | **Negative caching** (Lab 8) | експеримент 3 | запитів до БД 8989 → 472 |

![Абляція](img/lab10/ablation.png)

**Застереження щодо шуму.** Абляція виконана на ноутбуці зі сторонніми контейнерами, по одному прогону. Різниця «1 → 2 → 3 інстанси» **не монотонна** (298 → 495 RPS при 200 VU), бо сумарне CPU для 3 × 1 ядро + k6 (4 ядра) конкурує з рештою хоста; Lab 3 і Lab 5 давали чистіше масштабування в спокійнішому стані. Кеш у цій конфігурації (дешеве читання профілю ≈ 1 мс, БД не обмежена) **майже не змінив throughput** (в межах шуму), тобто в цій топології його користь це розвантаження БД, а не швидкість; реальний виграш дає лише при DB-bound навантаженні (див. репліки нижче). Репліки читання дали чіткий результат: 844 → 919 → 1902 RPS.

Поради щодо інтерпретації: оптимізації не адитивні. Кеш і репліки допомагають, коли вузьким місцем є БД; коли вузьке місце це CPU застосунку (наш випадок для A), ефект дає лише додавання реплік або зменшення роботи на запит.

### 4.2 Межі масштабування (Scaling Limits)

Який компонент першим досягає насичення при зростанні навантаження в 2–5 разів від поточного максимуму. Завантаження контейнерів (p90 CPU, 100 % = одне ядро) під сходинками до 200 VU у фінальних прогонах:

| Компонент | Сценарій A (читання) | Сценарій B (запис) | Сценарій C (змішаний) | Ліміт |
|---|---:|---:|---:|---|
| user-service (2 репліки) | 213 | 214 | 214 | 2 × 100 % |
| PostgreSQL Primary | 27 | 37 | 37 | 200 % (ліміт 2 CPU) |
| PostgreSQL Replica | 2 | 8 | 5 | без ліміту |
| Keycloak | 2 | 343 | 217 | без ліміту |
| notification-service | 16 | 192 | 79 | без ліміту |
| Redis | 4 | 3 | 2 | без ліміту |
| HAProxy | 27 | 9 | 18 | без ліміту |

**Висновок.** Першим насичується **CPU `user-service`** (≈ 100 % на кожну репліку вже при 100 VU у сценарії A): це CPU-bound сервіс (JWT, Spring, Hibernate, JSON; ≈ 7 мс CPU на запит). Збільшення в 2–5× вирішується додаванням реплік (лінійно, поки не наступить наступний ліміт). Наступним у черзі для **записів** (B, C) є **Keycloak Admin API** і **єдиний PostgreSQL Primary** (одна точка запису): throughput запису виходить на плато ≈ 100–130 RPS незалежно від кількості VU. Redis і HAProxy далекі від насичення (кілька % CPU). Тому перші два кроки при зростанні: (1) більше реплік `user-service` для читання, (2) винести запис із Keycloak Admin API в асинхронний канал або кластеризувати Keycloak, і лише потім (3) шардувати `users_db` за `company_id`, як це вже зроблено для `site-service`.

## 5. Failure Scenarios Review (під навантаженням)

Навантаження: сценарій A, 50 VU (≈ 60 % від насичення), паралельно проба `GET /api/v1/me` п'ять разів на секунду з міткою часу. Відмова вводиться на 25 с, потім усе відновлюється ([run-lab10-failures.ps1](../src/scripts/run-lab10-failures.ps1)). Показники проби: частка помилок, p50 / p95 / max затримки. 

| Відмова | Фаза | Запитів проби | Помилок, % | p50, мс | p95, мс | max, мс |
|---|---|---:|---:|---:|---:|---:|
| Зупинено 1 з 2 `user-service` | до | 65 | 0.0 | 17 | 44 | 61 |
|  | **під час** | 114 | 0.0 | 10 | 22 | 2024 |
|  | після | 203 | 0.0 | 9 | 22 | 747 |
| Redis зупинено | до | 68 | 0.0 | 11 | 27 | 35 |
|  | **під час** | 76 | 0.0 | 13 | 1009 | 1022 |
|  | після | 86 | 0.0 | 10 | 25 | 1028 |
| Read Replica зупинено | до | 69 | 0.0 | 8 | 16 | 25 |
|  | **під час** | 119 | 0.0 | 9 | 21 | 36 |
|  | після | 111 | 0.0 | 8 | 17 | 21 |

**Що показує проба (graceful degradation):**

- **Падіння одного з двох `user-service`:** помилок **0 %**. Health check HAProxy виводить репліку за ≈ 2 с, `retries 2` + `option redispatch` повторюють запити, що потрапили на мертву репліку; найгірша затримка в момент відмови ≈ 2 с (max), далі p50 ≈ 10 мс. Після повернення інстанса розподіл відновлюється без помилок.
- **Redis зупинено:** помилок **0 %**, система переходить на читання з PostgreSQL. Ціна відмови видна в p95 ≈ 1 с у фазі «під час»: перші запити чекають **таймаут Redis 1 с**, поки breaker не відкриється після 5 збоїв поспіль. Це свідомий компроміс Lab 9 (таймаут 200 мс → 1 с, поріг 1 → 5): ми обміняли швидкість першої реакції на відсутність хибного обходу кешу під навантаженням. Далі p50 повертається до ≈ 13 мс. Sticky-ключі read-your-writes і pub/sub чату в цей час недоступні.
- **Read Replica зупинено:** помилок **0 %**, затримки практично не змінюються: читання автоматично йдуть на Primary (`primary-fallback`, Lab 6); система позначає себе `DEGRADED`, запис не зачеплено.

Примітка щодо точності: підсумки k6 у цих прогонах не використано (скрипт знімав лише пробу `/api/v1/me`, 5 запитів/с, тож 50 VU створюють фонове навантаження, а числа k6 для вікна відмови не розділено на фази); висновки про деградацію спираються на пробу з мітками часу. Кількість запитів у вікнах 65–200.
## 6. SPOF Analysis

| Єдина точка відмови | Що станеться | Чому не усунено (Engineering Trade-off) | Що зробити далі |
|---|---|---|---|
| **HAProxy** (один екземпляр) | Усі клієнти втрачають доступ | Навчальний стенд на одному хості: другий балансувальник без VIP/keepalived та DNS нічого б не дав; `HAProxy` сам стабільний (≈ 1–7 % CPU) | 2 екземпляри + keepalived/VRRP або керований L4 балансувальник хмари |
| **PostgreSQL Primary** `users_db` | Запис недоступний, читання лишається з Replica (режим `READ_ONLY`, Lab 6), строгі читання дають 503 | Автоматичний failover потребує Patroni/repmgr і fencing, що суттєво ускладнює стенд; async-реплікація може втратити останні транзакції | Patroni + синхронна реплікація для критичних таблиць |
| **Shard A / Shard B** (без реплік) | Недоступні всі тенанти цього шарда (≈ половина даних `site-service`) | Лаба 7 розглядала розподіл даних, а не їхню доступність; Primary+Replica на кожен шард подвоїть вузли | Replica на кожен шард (топологія Lab 6) |
| **Redis** (один вузол) | Кеш недоступний: система **деградує**, а не падає (§5), sticky-ключі read-your-writes втрачаються, події чату йдуть лише на свою репліку | Redis тут кеш і координація, дані не єдине джерело істини; Sentinel/Cluster додав би складність | Redis Sentinel для pub/sub чату та sticky |
| **Keycloak** (dev-режим, вбудована БД) | Не можна логінитись, видавати й оновлювати токени, синхронізація профілів | Це інфраструктура ідентичності, винесена в окремий продукт; кластер Keycloak потребує окремої БД та налаштування Infinispan | Keycloak у `start` режимі з PostgreSQL, 2+ вузли |
| **RabbitMQ** (один вузол) | Події не публікуються, але **не втрачаються**: лежать у transactional outbox до повернення брокера | Outbox вже знімає ризик втрати | Кластер із quorum-чергами |
| `site-service`, Mailpit, `notifications_db` | Часткова недоступність функції | Не на критичному шляху | Реплікація за потреби |
| MongoDB Atlas | Переклад відповідальності на провайдера (replica set) | Керований сервіс | |

Єдиний «внутрішній» компонент застосунку, що **не** є SPOF, це самі сервіси: усі stateless, мінімум 2 репліки (крім `site-service`), стан у
Redis/PostgreSQL/Mongo.

## 7. Consistency Trade-offs

| Дані / операція | Рівень консистентності | Механізм | Припустима «застарілість» |
|---|---|---|---|
| Запис користувача, зміна ролі | **Strong** (одна транзакція на Primary) | `@Transactional`, Liquibase, аудит у тій самій транзакції | 0 |
| Читання після власного запису | **Read-Your-Own-Writes** | Sticky-маршрут на Primary на `READ_YOUR_WRITES_TTL` = 5 с (ключ у Redis) | 0 для автора |
| Строгі читання (`@ReadFromPrimary`, ресурси безпеки) | **Strong** | Явний маршрут на Primary | 0 |
| Довідник колег, списки | **Eventual** (stale read) | Читання з Replica, async-реплікація | лаг реплікації (мс; демо Lab 6 штучно 3 с) |
| Профіль у Redis | **Eventual, обмежений** | TTL 300 с + jitter, інвалідація після commit, SWR-вікно 30 с (опційно), negative cache 15 с | до TTL при збої інвалідації; зазвичай 0 |
| Об'єкт будівництва в межах шарда | **Strong** (ACID шарда) | Одна транзакція: об'єкт + outbox-подія | 0 |
| Запит по всіх шардах (`/sites/stats`, список) | **Eventual, без знімка** | Scatter-Gather: кожен шард читається в свій момент | секунди |
| Події об'єктів → листи | **Eventual, at-least-once** | Outbox → RabbitMQ → ідемпотентний консюмер | секунди; дублі безпечні |
| Профілі з Keycloak | **Eventual** | Синхронізація раз на 60 с | до 60 с |
| Повідомлення чату | Порядок у межах чату | MongoDB, pub/sub Redis між репліками | мс |

**PACELC.** За мережевого розділення система віддає перевагу доступності для читань (**PA**: Replica, кеш, `READ_ONLY` режим) і узгодженості для
записів (**PC**: запис або на Primary, або 503). Без розділення (**EL**) читання обирають низьку затримку, а не свіжість; записи (**EC**) обирають
узгодженість. Ціна виду «PA/EL для читань» це описані вище вікна застарівання, які клієнт не помічає завдяки read-your-writes.

## 8. Cost of Complexity: що можна вилучити, якби навантаження впало у 10 разів

Принцип: шар виправданий, лише якщо його користь (виміряна) перевищує вартість супроводу. За навантаження ≈ 87 RPS замість ≈ 875 RPS
(один середній вузол з запасом) частина шарів перестає окупатися:

| Шар | Користь (виміряна, див. §4) | Вартість складності | Рішення при −10× |
|---|---|---|---|
| Шардинг `site-service` (Lab 7) | +≈70 % throughput запису і читання при DB-bound навантаженні; захист від росту обсягу | Router, бакети в `id`, fan-out запити, неможливі глобальні unique/JOIN, міграції решардингу | **Вилучити**: один PostgreSQL вистачає (≈ 800 RPS запису на 0.5 CPU), лишити `bucket` у схемі як задел |
| Read Replica і read/write separation (Lab 6) | Розвантажує Primary на читання; без нього Primary тримає все | `ReadWriteRoutingDataSource`, sticky read-your-writes, stale reads, лаг | **Вилучити**: Primary тримає читання; зникають stale-читання й sticky-логіка |
| Захист кешу: lock/SWR (Lab 8) | Прибирає stampede (135 → 1–2 читань БД) | Додаткові режими, Redis-lock, тести | **Лишити лише single-flight** (дешевий, in-process); lock/SWR вилучити |
| Redis-кеш профілів (Lab 4) | Менше звернень до БД, але профіль (індексне читання ≈ 1 мс) і сам дешевий | Інвалідація, TTL, breaker, jitter, negative cache, ризик застарівання | **Спірно**: при −10× БД впорається без кешу; лишити, якщо Redis потрібен чату |
| Брокер RabbitMQ + outbox (Extra) | Надійна доставка подій, розв'язка `site-service` / `notification-service` | Окремий вузол, DLQ, ідемпотентність | **Замінити** на outbox + Quartz-опитування в одному сервісі, якщо споживач один |
| gRPC / Feign / HTTP-клієнти (Extra) | Порівняння технологій | Три адаптери | **Лишити один** (HTTP interface client) |
| Реплікація `user-service` ×2 | Відмовостійкість і запас CPU | Балансувальник, stateless-вимоги (Lab 2) | **Лишити 2 для відмовостійкості**; 3-тя репліка не потрібна |
| HAProxy | Вхід, health checks | Один компонент | Лишити |
| Keycloak, PostgreSQL Primary, HAProxy | Основа | | **Лишити (ядро)** |

Висновок: ядро (Keycloak, PostgreSQL, 2 stateless-репліки, балансувальник, простий кеш) лишається. Шардинг, репліка читання та
режими lock/SWR це шари для **росту**, що їх варто вмикати за вимірюваною потребою, а не заздалегідь.

## 9. FINAL SYSTEM ENGINEERING SUMMARY

```
=== FINAL SYSTEM ENGINEERING SUMMARY ===
Architecture Style:    Stateless Microservices (Spring Boot) behind HAProxy; transactional outbox + RabbitMQ for events;
                       shared-nothing sharding in site-service (bucket-based, consistent hashing)
Primary Workload Type: Read-heavy with a write-heavy admin path (profile/directory reads dominate; writes go through Keycloak Admin API)
Stable Throughput:     875 RPS (scenario A, 2 x user-service on 1 CPU each), 127 RPS (scenario B, write), 238 RPS (scenario C, workflow)
p95 / p99 Latencies:   A at 100 VU: 293 / 395 ms; B at 100 VU: 1911 / 2505 ms; C at 100 VU: 1300 / 2198 ms
Saturation Point:      A: 100 VU; B: 50 VU; C: 100 VU
Main Bottleneck:       user-service CPU (1 CPU per replica) for reads; Keycloak Admin API and PostgreSQL Primary for writes
Resilience Strategy:   Circuit breaker for Redis (5 consecutive failures), single-flight / lock / SWR against stampede, TTL jitter,
                       negative caching, read replica fallback to Primary, outbox for events, health checks + redispatch in HAProxy
Consistency Model:     Eventual for reads (Replica, Redis cache), Strong for transactional writes, Read-Your-Own-Writes via sticky Primary routing
Identified SPOFs:      HAProxy, PostgreSQL Primary (manual failover), each sites_db shard, Redis, Keycloak, RabbitMQ
Next Scaling Step:     More user-service replicas (CPU-bound), Patroni for Primary failover, second HAProxy with keepalived,
                       Replica per shard, Keycloak cluster on PostgreSQL
```

## 10. Захист: Live Load Test і Live Failure Scenario

```powershell
cd src
docker compose up -d --wait
# 1. Live load test: сценарій A, ступені 10-200 VU, ≈ 4 хв, виводить таблицю Throughput / p95 / p99
.\scripts\run-load-baseline.ps1 -Experiment single -Scenario a -OutDir lab10-live
# 2. Live failure scenario під навантаженням: падає один інстанс, потім Redis, потім Replica
.\scripts\run-lab10-failures.ps1 -Scenario backend-instance
```

Порядок виступу (≈ 10 хв): архітектура (§1) → шлях запиту (§2) → порівняння baseline/final (§3) → що дало ефект (§4) →
відмова вузла наживо (§5) → SPOF, консистентність, вартість складності (§6–§8) → паспорт (§9).

Типові запитання: чому B/C не покращились (вузьке місце Keycloak і єдиний запис, §3, §4.2); чому baseline перезібрано, а не взято з Lab 5
(одна сесія, §3); що станеться при падінні Redis / Replica / інстансу (§5); чому шардинг не потрібен при −10× (§8).

## 11. Як відтворити

```powershell
cd src
docker compose up -d --build --wait
.\scripts\run-lab10.ps1                              # baseline vs final, сценарії A/B/C, ≈ 50 хв
.\scripts\run-load-baseline.ps1 -Experiment all -OutDir lab10-ablation -Stages 50,100,200 -StageSeconds 20 -WarmupSeconds 30
.\scripts\run-lab10-failures.ps1                     # відмови під навантаженням, ≈ 15 хв
python scripts\lab10_charts.py results ..\docs\img\lab10
```

Образ baseline збирається з коміту `793ae01` (`git worktree add <тека> 793ae01`, `docker build -f user-service/Dockerfile -t bricklayers/user-service:labs-baseline .`
у `src/web-api` цієї теки). Результати: `src/results/lab10-baseline`, `lab10-final`, `lab10-ablation`, `lab10`.
Усі виміри виконано на одному ноутбуці в Docker, сторонні контейнери на хості дають шум, а повтор на конфігурацію один (крім Lab 8, 9).

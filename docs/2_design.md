# Розділ 2. Обґрунтування архітектурних рішень та проєктування системи

Розділ формалізує архітектуру системи Bricklayers на основі контракту вимог [srs.md](./srs.md). Макро- і мікрорівень архітектурних рішень обґрунтовано в [2.1](#architecture-rationale) з реєстром [ADR](./adr/README.md); структуру описано за методологією C4 Model у форматі Diagrams-as-Code (Mermaid.js); контур безпеки — в [2.4](#appsec); API-контракт ([openapi.yaml](./api/openapi.yaml)) і топологію маршрутів — у [2.5](#api-contracts); поведінку — діаграмою прецедентів UML (StarUML) і специфікаціями прецедентів у [2.6](#use-cases); моделі даних — у [2.7](#data-model). Узгодженість артефактів верифіковано інтеграційним аудитом ([2.8](#integration-audit)).

| Підрозділ | Зміст |
| --- | --- |
| [2.1](#architecture-rationale) | Архітектурні драйвери, стиль, Clean Architecture, патерни мікрорівня, ризики, реєстр ADR |
| [2.2](#diagram-level1) | C4 Level 1–2: System Context, Container |
| [2.3](#diagram-level3) | C4 Level 3: attendance-service; взаємодія рівнів серверного ядра |
| [2.4](#appsec) | Application Security: автентифікація, авторизація, валідація, ін'єкції, rate limiting, аудит, секрети, OWASP API Top 10 |
| [2.5](#api-contracts) | OpenAPI 3.0.3, карта маршрутів API-REQ-01 – API-REQ-13, потоки даних, мережеві інваріанти |
| [2.6](#use-cases) | Діаграма прецедентів, UC-01 – UC-03, алгоритми критичних вузлів |
| [2.7](#data-model) | ERD PostgreSQL/PostGIS, схема ключів Redis, план індексування |
| [2.8](#integration-audit) | Інтеграційний аудит, Production Readiness Report |
| [Висновки](#chapter2-conclusions) | Підсумки розділу |

**Нотація діаграм.** Діаграми C4 побудовано засобами Mermaid `flowchart` з кольоровою нотацією C4: темно-синій — [Person], синій — [Software System] / [Container], блакитний — [Component], жовтий — доменне ядро, помаранчевий — компоненти захисту, сірий — [External System]. Кожен зв'язок підписано технологією або протоколом у квадратних дужках. Експериментальний синтаксис `C4Context`/`C4Container` у Mermaid не застосовано, оскільки він не має автоматичного розміщення елементів і накладає підписи зв'язків. Діаграму прецедентів побудовано в CASE-інструменті StarUML за UML 2.5.

<a id="architecture-rationale"></a>

## 2.1. Обґрунтування архітектурного стилю та патернів проєктування

### 2.1.1. Архітектурні драйвери

Вибір архітектурної структури виведено з нефункціональних вимог [srs.md](./srs.md), а не з популярності стилю. Вимоги, що безпосередньо впливають на структуру системи, наведено в таблиці.

| Вимога | Цільове значення | Архітектурний наслідок |
| --- | --- | --- |
| [SRS-NFR-PERF-04](./srs.md#srs-nfr-perf-04) | ≥ 100 запитів/с пакетів геокоординат, p95 ≤ 150 мс | Безперервний потік геоданих обробляється окремим процесом, що масштабується незалежно від сценаріїв заявок і LLM-оцінки |
| [SRS-NFR-SCAL-02](./srs.md#srs-nfr-scal-02) | HPA 2–10 реплік attendance-service та API Gateway | Одиниця розгортання attendance-service не повинна містити код інших доменів |
| [SRS-NFR-REL-01](./srs.md#srs-nfr-rel-01) | SLO 99,5 % за місяць | Сценарій check-in не повинен залежати від синхронної доступності інших доменних сервісів |
| [SRS-NFR-REL-06](./srs.md#srs-nfr-rel-06) | Timeout 15 с, Circuit Breaker для LLM API | Відмова Google Gemini API локалізується в ai-service і не впливає на облік робочого часу |
| [SRS-NFR-PRIV-02](./srs.md#srs-nfr-priv-02), [SRS-NFR-SEC-08](./srs.md#srs-nfr-sec-08) | Геодані ≤ 90 діб; NetworkPolicy default deny | Сирі координати зберігаються лише в `attendance_db` з окремими обліковими даними |
| [SRS-NFR-INFRA-02](./srs.md#srs-nfr-infra-02) | Кластер dev ≤ 8 vCPU / 16 GiB | Кількість процесів обмежено сімома доменними сервісами; service mesh не застосовується |

Пікове навантаження check-in ([SRS-NFR-PERF-03](./srs.md#srs-nfr-perf-03): 300 операцій за 5 хв, у середньому 1 запит/с) саме по собі не потребує розподіленої архітектури. Визначальним драйвером є потік геокоординат: 5000 активних сесій × 1 пакет за 60 с ≈ 84 запити/с ([SRS-NFR-SCAL-01](./srs.md#srs-nfr-scal-01)).

### 2.1.2. Глобальний стиль: подієво-керована мікросервісна архітектура

Система складається із семи доменних сервісів, межі яких збігаються з обмеженими контекстами предметної області: project, attendance, order, task, report, ai, notification ([C4 Level 2](#diagram-level2)). Кожен сервіс є власником своєї логічної бази даних (database-per-service); зовнішні ключі між доменами відсутні.

Взаємодію впорядковано двома правилами:

1. **Синхронний виклик — лише на межі системи.** PWA Client → Ingress Controller → API Gateway → один доменний сервіс. Запит користувача обробляється одним сервісом без подальших синхронних викликів.
2. **Між доменними сервісами — лише асинхронні події** Apache Kafka через Transactional Outbox ([ADR-001](./adr/0001-choice-of-technology.md)). Дані інших доменів (геозони, призначення, блокування) зберігаються в локальних проєкціях споживача.

Друге правило має кількісне обґрунтування. Якби check-in синхронно запитував призначення користувача в project-service, доступність сценарію дорівнювала б добутку доступностей ланцюга: 0,995 × 0,995 ≈ 0,990, що нижче [SRS-NFR-REL-01](./srs.md#srs-nfr-rel-01). Локальна проєкція призначень залишає в критичному шляху check-in лише API Gateway, attendance-service і PostgreSQL.

#### Порівняння з альтернативами

| Критерій | Модульний моноліт | Мікросервіси із синхронним REST | Подієво-керовані мікросервіси (обрано) |
| --- | --- | --- | --- |
| Масштабування потоку геоданих | Масштабується весь процес: 10 реплік × ≈ 1,5 GiB heap = 15 GiB, що перевищує [SRS-NFR-INFRA-02](./srs.md#srs-nfr-infra-02) | Окремо, ≈ 512 MiB на репліку | Окремо, ≈ 512 MiB на репліку |
| Ізоляція відмови LLM API | Спільні heap, пул потоків і GC; OOM ai-модуля зупиняє check-in | Ізольовано процесом | Ізольовано процесом |
| Узгодженість даних | ACID-транзакція в одній БД | Розподілені виклики без атомарності | Eventual consistency з явними механізмами (2.1.5) |
| Каскадні відмови | Відсутні мережеві виклики | Ланцюги викликів множать затримки й відмови | Синхронні ланцюги між сервісами відсутні |
| Експлуатаційні витрати | Мінімальні | Високі | Високі: Kafka, 7 конвеєрів CI, трасування |

Модульний моноліт виграє за узгодженістю та вартістю експлуатації. Його відхилено з двох причин: (1) незалежне масштабування потоку геоданих у межах бюджету ресурсів dev-кластера неможливе; (2) відмова ai-модуля через спільний процес JVM поширюється на облік робочого часу. Додатково враховано предмет дослідження кваліфікаційної роботи: механізми узгодженості розподілених транзакцій (Saga, Outbox, ідемпотентні споживачі) неможливо дослідити й верифікувати в межах однієї транзакційної БД. Ціна рішення — eventual consistency та експлуатаційна складність — компенсується механізмами з підрозділу 2.1.5.

Логічні БД сервісів розміщено в одному кластері PostgreSQL 16 (primary + streaming replica). Незалежним є масштабування обчислювальних ресурсів, але не сховища; це свідомий компроміс для обсягу кваліфікаційної роботи, наслідки якого наведено в 2.1.5.

### 2.1.3. Внутрішня структура сервісів: Clean Architecture

Сервіси зі складними інваріантами — attendance-service, order-service, ai-service — побудовано за Clean Architecture (Ports and Adapters, [C4 Level 3](#diagram-level3)):

- доменне ядро (`domain`) містить сутності, доменні сервіси та інтерфейси вихідних портів і не залежить від Spring, JPA, Redis чи Kafka;
- прикладний шар (`application`) реалізує use cases і керує транзакціями;
- адаптери (`adapter.in.web`, `adapter.in.kafka`, `adapter.out.persistence`, `adapter.out.redis`) реалізують вхідні та вихідні порти.

Правило залежностей перевіряється автоматично тестом ArchUnit у CI: класи пакета `..domain..` не можуть імпортувати `org.springframework..`, `jakarta.persistence..`, `org.apache.kafka..`.

Сервіси task-service, report-service та notification-service містять переважно CRUD-логіку і реакції на події. Для них застосовано спрощену тришарову структуру (controller → service → repository) з портами лише для Kafka та S3 API. Повна структура Ports and Adapters для цих сервісів подвоїла б кількість класів без захисту жодного доменного інваріанта.

### 2.1.4. Патерни мікрорівня

| Патерн | Компонент (C4 Level 3) | Проблема зв'язності, яку усуває | Межа застосування |
| --- | --- | --- | --- |
| Dependency Injection (через конструктор) | Усі компоненти; Spring IoC | Use case не створює адаптерів: реалізацію `GeofenceQuery` замінено тестовою без зміни коду, unit-тести ядра виконуються без контексту Spring | Без впровадження через поля та Service Locator |
| Repository | Порти `AttendanceRepository`, `MaterialRequestRepository`; `JpaAttendanceAdapter` | Ядро не залежить від JPA і SQL; агрегат завантажується та зберігається цілком | Один репозиторій на корінь агрегату; узагальнені DAO не створюються |
| Unit of Work | `CheckInUseCase`, `@Transactional`, persistence context JPA | Сесія і запис outbox фіксуються атомарно | Транзакція не охоплює мережевих викликів: запис у Redis виконується після commit |
| Transactional Outbox | `OutboxEventAdapter`, `OutboxRelay` | Проблема подвійного запису: commit у БД без публікації події або публікація без commit | Гарантія at-least-once, тому кожен споживач ідемпотентний |
| Idempotent Consumer | `DomainEventConsumer`, таблиця `processed_event` | Повторна доставка події Kafka не змінює стан ([SRS-NFR-REL-05](./srs.md#srs-nfr-rel-05)) | TTL записів 7 діб |
| Saga (оркестрація) | `SagaOrchestrator` в order-service, таблиця `saga_instance` | Розподілена транзакція «заявка → замовлення постачальнику → поставка» без 2PC; стан процесу зберігається в одному агрегаті, а не розподілений між обробниками подій | Компенсації — переходи в `CANCELLED`; кроки обмежено тайм-аутом 72 год і трьома нагадуваннями ([алгоритм](#algorithm-saga)) |
| Circuit Breaker, Timeout, Retry, Bulkhead | `GeminiAssessmentAdapter` в ai-service (Resilience4j) | Каскадна відмова: зависання Gemini API блокує потоки Tomcat (200 за замовчуванням) і зупиняє прийом звітів про дефекти | Bulkhead 10 одночасних викликів; Timeout 15 с; Circuit Breaker відкривається при ≥ 50 % помилок у вікні 20 викликів на 30 с ([SRS-NFR-REL-06](./srs.md#srs-nfr-rel-06)) |
| Strategy | `AnomalyRule` (`OutOfZoneRule`, `ImmobilityRule`); `DefectAssessmentProvider` (`GeminiProvider`) | Нове правило аномалій або інший LLM-провайдер додаються без зміни `AnomalyDetectionJob` і use case оцінки (принцип відкритості/закритості) | Перелік правил формується контейнером Spring зі списку бінів |
| Optimistic Locking | `material_request.version`, `ETag` / `If-Match` | Втрачене оновлення при одночасному рішенні та прийманні заявки | 412 `VERSION_CONFLICT`, клієнт перечитує ресурс |
| Cache-aside | `RedisSessionCacheAdapter` | p99 пошуку активної сесії ≤ 10 мс ([SRS-NFR-PERF-05](./srs.md#srs-nfr-perf-05)) без навантаження на PostgreSQL | Redis не є джерелом істини; у разі промаху — читання PostgreSQL |

**Відхилені патерни.** CQRS з окремим сховищем читання не застосовано: жоден сценарій SRS не має співвідношення читання/запис, яке не забезпечують індекси PostgreSQL і read replica; локальні проєкції є перенесенням стану через події (event-carried state transfer), а не CQRS. Event Sourcing відхилено: аудит змін забезпечує append-only audit trail ([SRS-NFR-SEC-09](./srs.md#srs-nfr-sec-09)), а відновлення агрегатів з журналу подій ускладнило б міграції схеми. Singleton не розглядається як окреме рішення: усі біни Spring за замовчуванням мають область видимості singleton і не містять змінного стану.

### 2.1.5. Ризики архітектурного стилю та механізми їх компенсації

| Ризик | Прояв у системі | Механізм компенсації | Залишковий ризик |
| --- | --- | --- | --- |
| Eventual consistency проєкцій | Користувача заблоковано в project-service, але проєкції інших сервісів ще не оновлені, а виданий access-токен чинний до 15 хв | Keycloak негайно відкликає refresh-токени; кожен доменний сервіс споживає `UserBlocked`, після чого `SiteAccessGuard` відхиляє запити з чинним access-токеном (403 `USER_BLOCKED`); `SiteProjectionUpdater` закриває активну сесію; алерт на consumer lag > 30 с | Вікно між блокуванням і оновленням проєкції ≤ 60 с, що відповідає [SRS-FUN-04](./srs.md#srs-fun-04) |
| Eventual consistency у Saga | Заявка в стані `APPROVED`, а замовлення постачальнику ще не створене | Стан Saga в `saga_instance`; клієнт відображає статус агрегату, а не очікуваний результат; тайм-аути кроків і компенсація | Затримка відображення ≤ p95 доставки події (2 с, [SRS-NFR-PERF-06](./srs.md#srs-nfr-perf-06)) |
| Single Point of Failure: PostgreSQL primary | Один primary для всіх логічних БД | Streaming replica, WAL-архівація; RPO ≤ 15 хв, RTO ≤ 60 хв ([SRS-NFR-REL-02](./srs.md#srs-nfr-rel-02)) | У dev перемикання ручне; автоматичний failover — на етапі розгортання staging |
| Відмова Apache Kafka | Недоступність брокерів | 3 брокери, replication factor 3, `min.insync.replicas` 2 — витримується відмова одного брокера; за повної недоступності записи накопичуються в `outbox`, транзакції доменних сервісів не зупиняються | Зростання затримки сповіщень до відновлення брокерів |
| Відмова Redis | Недоступний кеш і лічильники rate limiting | Читання активної сесії з PostgreSQL; API Gateway переходить на локальний обмежувач у пам'яті кожної репліки | Деградація p99 до значень PostgreSQL |
| Відмова Keycloak | Неможливо отримати новий токен | 2 репліки; API Gateway кешує JWKS на 10 хв, тому чинні токени валідуються | Нові входи неможливі до відновлення |
| Каскадні відмови | Повільна БД або зовнішній API блокує потоки | Тайм-аути на кожній межі: API Gateway → сервіс 5 с; HikariCP `connectionTimeout` 2 с, `statement_timeout` 3 с → 503 з `Retry-After`; Bulkhead і Circuit Breaker для Gemini API | — |
| FinOps: обчислювальні ресурси | Сумарний запит контейнерів dev | Бюджет `requests`: 7 сервісів × 250m / 512 MiB; API Gateway 250m / 512 MiB; Keycloak 500m / 1 GiB; Kafka 3 × 500m / 1 GiB; PostgreSQL 2 × 500m / 1 GiB; Redis, MinIO, Ingress, OTel Collector 650m / 1,1 GiB; спостережуваність 1000m / 2 GiB; разом ≈ 6,65 vCPU / 13,1 GiB з 8 vCPU / 16 GiB | Резерв 17 % CPU для HPA у dev обмежений; навантажувальні тести — у staging |
| FinOps: зовнішній LLM API | Неконтрольована кількість платних викликів | Rate limit 10 запитів/хв на користувача ([SRS-NFR-SEC-03](./srs.md#srs-nfr-sec-03)); денна квота кластера `ai.gemini.daily-quota` (за замовчуванням 500); Circuit Breaker припиняє виклики при масових помилках | Перевищення квоти переводить оцінку в стан «відкладено» |

### 2.1.6. Реєстр архітектурних рішень

| ID | Рішення | Статус | Дата |
| --- | --- | --- | --- |
| [ADR-001](./adr/0001-choice-of-technology.md) | Вибір брокера повідомлень для доменних подій: Apache Kafka | Approved | 10.11.2026 |

Заплановані рішення (Saga: оркестрація чи хореографія; Keycloak чи Spring Authorization Server; polling outbox чи Debezium CDC) та повний реєстр: [adr/README.md](./adr/README.md).

## 2.2. Контекстне та контейнерне моделювання системи (C4 Model: Levels 1–2)

<a id="diagram-level1"></a>

### 2.2.1. System Context Diagram (C4 Level 1)

```mermaid
flowchart TB
    subgraph actors[" "]
        direction LR
        admin["<b>Суперадміністратор</b><br/>[Person]<br/>Акаунти, ролі, об'єкти, геозони"]
        customer["<b>Замовник</b><br/>[Person]<br/>Погодження заявок, перегляд прогресу"]
        foreman["<b>Прораб</b><br/>[Person]<br/>QR-сесії, заявки, завдання, звіти"]
        worker["<b>Будівельник</b><br/>[Person]<br/>Check-in/check-out, дефекти"]
        supplier["<b>Постачальник</b><br/>[Person]<br/>Підтвердження замовлення і ціни"]
    end

    bricklayers["<b>Bricklayers</b><br/>[Software System]<br/>Розподілена платформа управління будівельним проєктом:<br/>PWA-клієнт, API Gateway, мікросервіси, Apache Kafka"]

    subgraph externals[" "]
        direction LR
        gemini["<b>Google Gemini API</b><br/>[External System]<br/>LLM-оцінка дефектів"]
        osm["<b>OpenStreetMap Tiles</b><br/>[External System]<br/>Картографічна підкладка"]
        push["<b>Web Push Service</b><br/>[External System]<br/>FCM, Mozilla Autopush"]
        smtp["<b>SMTP Relay</b><br/>[External System]<br/>Запрошення, скидання пароля"]
    end

    admin -->|"Адміністрування<br/>[HTTPS / REST, JWT]"| bricklayers
    customer -->|"Погодження, стрічка<br/>[HTTPS / REST, JWT]"| bricklayers
    foreman -->|"QR-сесії, заявки, звіти<br/>[HTTPS / REST, JWT]"| bricklayers
    worker -->|"Check-in, координати<br/>[HTTPS / REST, JWT]"| bricklayers
    supplier -->|"Підтвердження ціни<br/>[HTTPS / REST, JWT]"| bricklayers

    bricklayers -->|"Оцінка дефекту без ПДн<br/>[HTTPS / REST, API key]"| gemini
    bricklayers -->|"Тайли з браузера<br/>[HTTPS / XYZ tiles]"| osm
    bricklayers -->|"Сповіщення<br/>[HTTPS / Web Push, VAPID]"| push
    bricklayers -->|"Листи<br/>[SMTP / STARTTLS :587]"| smtp

    classDef person fill:#08427b,stroke:#052e56,color:#ffffff
    classDef system fill:#1168bd,stroke:#0b4884,color:#ffffff
    classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#ffffff
    classDef frame fill:none,stroke:none
    class admin,customer,foreman,worker,supplier person
    class bricklayers system
    class gemini,osm,push,smtp ext
    class actors,externals frame
```

**Актори.** Суперадміністратор, замовник, прораб, будівельник і постачальник взаємодіють із системою через PWA-клієнт за протоколом HTTPS / REST з access-токеном JWT ([SRS-FUN-01](./srs.md#srs-fun-01), [SRS-FUN-02](./srs.md#srs-fun-02)). Повноваження ролей наведено в [SRS, розділ 2.3](./srs.md#22-користувачі).

#### Зовнішні системи

| Система | Протокол | Призначення | Вимоги |
| --- | --- | --- | --- |
| Google Gemini API | HTTPS / REST, API key | Консультативна оцінка знеособленого опису дефекту | [SRS-FUN-24](./srs.md#srs-fun-24) – [SRS-FUN-26](./srs.md#srs-fun-26), [SRS-NFR-REL-06](./srs.md#srs-nfr-rel-06) |
| OpenStreetMap Tiles | HTTPS / XYZ tiles | Картографічна підкладка; запити надходять безпосередньо з браузера | [SRS-FUN-12](./srs.md#srs-fun-12), [SRS-CON-03](./srs.md#srs-con-03) |
| Web Push Service | HTTPS / Web Push (RFC 8030), VAPID (RFC 8292) | Доставка push-сповіщень у браузер | [SRS-FUN-29](./srs.md#srs-fun-29) |
| SMTP Relay | SMTP / STARTTLS, порт 587 | Листи-запрошення та скидання пароля від Identity Provider | [SRS-FUN-01](./srs.md#srs-fun-01) |

<a id="diagram-level2"></a>

### 2.2.2. Container Diagram (C4 Level 2)

```mermaid
flowchart TB
    users["<b>Користувачі платформи</b><br/>[Person × 5 ролей]<br/>Суперадміністратор, замовник,<br/>прораб, будівельник, постачальник"]

    subgraph bricklayers["Bricklayers [Software System] — Kubernetes cluster"]
        pwa["<b>PWA Client</b><br/>[Container: React 18, TypeScript,<br/>Service Worker, Leaflet]<br/>UI, офлайн-кеш, Background Sync"]
        ingress["<b>Ingress Controller</b><br/>[Container: NGINX Ingress]<br/>TLS-термінація, роздача статики PWA"]
        gateway["<b>API Gateway</b><br/>[Container: Spring Cloud Gateway]<br/>Валідація JWT, маршрутизація,<br/>rate limiting, CORS"]
        idp["<b>Identity Provider</b><br/>[Container: Keycloak 26]<br/>OAuth 2.0 / OIDC, JWT RS256"]

        project["<b>project-service</b><br/>[Container: Spring Boot]<br/>Об'єкти, геозони,<br/>призначення, ownership"]
        attendance["<b>attendance-service</b><br/>[Container: Spring Boot]<br/>QR-сесії, check-in/out,<br/>геопотік, аномалії"]
        order["<b>order-service</b><br/>[Container: Spring Boot]<br/>Заявки, Saga-оркестратор,<br/>снапшот ціни"]
        task["<b>task-service</b><br/>[Container: Spring Boot]<br/>Завдання, статуси"]
        report["<b>report-service</b><br/>[Container: Spring Boot]<br/>Записи прогресу, стрічка"]
        ai["<b>ai-service</b><br/>[Container: Spring Boot,<br/>Resilience4j]<br/>Дефекти, LLM-оцінка"]
        notify["<b>notification-service</b><br/>[Container: Spring Boot]<br/>Web Push, підписки"]

        kafka[["<b>Apache Kafka 3.8</b><br/>[Container: KRaft, 3 брокери]<br/>Доменні події, retry/DLQ"]]
        pg[("<b>PostgreSQL 16 + PostGIS</b><br/>[Container: primary + replica]<br/>Окрема БД на сервіс")]
        redis[("<b>Redis 7</b><br/>[Container]<br/>Сесії, GEO, rate limit")]
        minio[("<b>Object Storage</b><br/>[Container: MinIO, S3 API]<br/>Фото прогресу і дефектів")]

        otel["<b>OTel Collector</b><br/>[Container]<br/>Траси, метрики, логи"]
        obsb["<b>Observability Backend</b><br/>[Container: Prometheus,<br/>Loki, Jaeger, Grafana]"]
    end

    gemini["<b>Google Gemini API</b><br/>[External System]"]
    osm["<b>OpenStreetMap Tiles</b><br/>[External System]"]
    push["<b>Web Push Service</b><br/>[External System]"]
    smtp["<b>SMTP Relay</b><br/>[External System]"]

    users -->|"UI у браузері [HTTPS]"| pwa
    pwa -->|"API, OIDC login<br/>[HTTPS / REST, TLS 1.3]"| ingress
    pwa -->|"Тайли [HTTPS]"| osm
    ingress -->|"/api/** [HTTP/1.1]"| gateway
    ingress -->|"/auth/** [HTTP/1.1, OIDC]"| idp
    gateway -->|"JWKS [HTTP, RFC 7517]"| idp
    gateway -->|"Token bucket<br/>[RESP / TCP 6379]"| redis

    gateway -->|"[REST / HTTP/1.1, JSON]"| attendance
    gateway --> project & order & task & report & ai & notify

    project -->|"Admin REST API [HTTP]"| idp
    attendance -->|"Сесії, GEO<br/>[RESP / TCP 6379]"| redis

    attendance -->|"[SQL / JDBC, TCP 5432]"| pg
    project & order & task & report & ai & notify --> pg
    idp -->|"[SQL / JDBC]"| pg

    order <-->|"Outbox → події<br/>[Kafka protocol / TCP 9092]"| kafka
    project & attendance & task & report & ai & notify <--> kafka

    report -->|"Presigned URL<br/>[S3 API / HTTPS]"| minio
    ai -->|"generateContent<br/>[HTTPS / REST]"| gemini
    notify -->|"[HTTPS / Web Push, VAPID]"| push
    idp -->|"[SMTP / STARTTLS :587]"| smtp

    gateway -.->|"усі контейнери<br/>[OTLP / gRPC :4317]"| otel
    otel -.->|"[Remote write, OTLP/HTTP]"| obsb

    classDef person fill:#08427b,stroke:#052e56,color:#ffffff
    classDef container fill:#438dd5,stroke:#2e6295,color:#ffffff
    classDef store fill:#2f6fad,stroke:#1f4f7f,color:#ffffff
    classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#ffffff
    class users person
    class pwa,ingress,gateway,idp,project,attendance,order,task,report,ai,notify,otel,obsb container
    class kafka,pg,redis,minio store
    class gemini,osm,push,smtp ext
    style bricklayers fill:#f4f8fc,stroke:#1168bd,stroke-dasharray:6 4
```

#### Контейнери

| Контейнер | Технологія | Відповідальність | Вимоги / рішення |
| --- | --- | --- | --- |
| PWA Client | React 18, TypeScript, Service Worker, Leaflet | UI, кешування app shell, офлайн-буфер (Background Sync), Web Geolocation API | [SRS-FUN-30](./srs.md#srs-fun-30), [SRS-NFR-PERF-07](./srs.md#srs-nfr-perf-07) |
| Ingress Controller | NGINX Ingress | TLS-термінація, HSTS, роздача статичних ресурсів PWA, маршрутизація `/api/**` і `/auth/**` | [SRS-NFR-SEC-02](./srs.md#srs-nfr-sec-02) |
| API Gateway | Spring Cloud Gateway | Валідація JWT за JWKS, грубозерниста RBAC-перевірка, rate limiting (Redis token bucket), CORS, проброс `traceparent` | [SRS-FUN-02](./srs.md#srs-fun-02), [SRS-NFR-SEC-03](./srs.md#srs-nfr-sec-03) |
| Identity Provider | Keycloak 26 | OAuth 2.0 / OIDC, видача JWT RS256, ролі, ротація refresh-токенів, Argon2id | [SRS-FUN-01](./srs.md#srs-fun-01), [SRS-NFR-SEC-01](./srs.md#srs-nfr-sec-01) |
| project-service | Spring Boot 3.4, Java 21 | Об'єкти, геозони, призначення користувачів, перевірка ownership, блокування акаунтів через Keycloak Admin REST API, audit trail | [SRS-FUN-03](./srs.md#srs-fun-03) – [SRS-FUN-05](./srs.md#srs-fun-05) |
| attendance-service | Spring Boot 3.4, Java 21 | QR-сесії, check-in/check-out, геопотік, детекція аномалій | [SRS-FUN-06](./srs.md#srs-fun-06) – [SRS-FUN-14](./srs.md#srs-fun-14); [C4 Level 3](#diagram-level3) |
| order-service | Spring Boot 3.4, Java 21 | Заявки, Saga-оркестратор як внутрішній компонент, снапшот ціни, компенсуючі транзакції | [SRS-FUN-15](./srs.md#srs-fun-15) – [SRS-FUN-21](./srs.md#srs-fun-21) |
| task-service | Spring Boot 3.4, Java 21 | Завдання, призначення, підтвердження закриття | [SRS-FUN-22](./srs.md#srs-fun-22), [SRS-FUN-23](./srs.md#srs-fun-23) |
| report-service | Spring Boot 3.4, Java 21 | Записи прогресу, хронологічна стрічка, факт перегляду, presigned URL для фото | [SRS-FUN-27](./srs.md#srs-fun-27), [SRS-FUN-28](./srs.md#srs-fun-28) |
| ai-service | Spring Boot 3.4, Resilience4j | Звіти про дефекти, знеособлення тексту, виклик Gemini API, історія рекомендацій | [SRS-FUN-24](./srs.md#srs-fun-24) – [SRS-FUN-26](./srs.md#srs-fun-26) |
| notification-service | Spring Boot 3.4 | Споживання доменних подій, підписки Web Push, надсилання сповіщень | [SRS-FUN-29](./srs.md#srs-fun-29), [SRS-NFR-PERF-06](./srs.md#srs-nfr-perf-06) |
| Apache Kafka | Kafka 3.8, KRaft, 3 брокери | Доменні події, retry- і DLQ-топіки | [SRS-NFR-REL-03](./srs.md#srs-nfr-rel-03), [SRS-NFR-REL-04](./srs.md#srs-nfr-rel-04); [ADR-001](./adr/0001-choice-of-technology.md) |
| PostgreSQL + PostGIS | PostgreSQL 16, PostGIS 3.4, primary + streaming replica | Окрема логічна БД на кожен сервіс і Keycloak; геопросторові запити | [SRS-FUN-07](./srs.md#srs-fun-07), [SRS-NFR-REL-02](./srs.md#srs-nfr-rel-02) |
| Redis | Redis 7 | Кеш активних сесій, GEO-позиції, rate-limit buckets | [SRS-FUN-11](./srs.md#srs-fun-11), [SRS-NFR-PERF-05](./srs.md#srs-nfr-perf-05) |
| Object Storage | MinIO (S3 API) | Зображення записів прогресу та дефектів | [SRS-FUN-27](./srs.md#srs-fun-27) |
| OTel Collector | OpenTelemetry Collector | Прийом трас, метрик і логів від усіх контейнерів | [SRS-NFR-OBS-01](./srs.md#srs-nfr-obs-01) – [SRS-NFR-OBS-03](./srs.md#srs-nfr-obs-03) |
| Observability Backend | Prometheus, Loki, Jaeger, Grafana | Зберігання телеметрії, дашборди, алерти | [SRS-NFR-OBS-04](./srs.md#srs-nfr-obs-04) |

#### Зв'язки та протоколи

| Від → До | Протокол | Призначення |
| --- | --- | --- |
| PWA → Ingress | HTTPS / REST, TLS 1.3 | API-виклики та OIDC-логін (Authorization Code + PKCE) |
| PWA → OpenStreetMap Tiles | HTTPS | Завантаження тайлів карти |
| Ingress → API Gateway | HTTP/1.1 | Маршрут `/api/**` усередині кластера |
| Ingress → Identity Provider | HTTP/1.1, OIDC | Маршрут `/auth/**` |
| API Gateway → Identity Provider | HTTP, JWKS (RFC 7517) | Отримання та кешування публічних ключів підпису JWT |
| API Gateway → Redis | RESP / TCP 6379 | Лічильники token bucket для rate limiting |
| API Gateway → доменні сервіси | REST / HTTP/1.1, JSON | Проксування запитів із заголовками `Authorization` і `traceparent` |
| project-service → Identity Provider | HTTP / REST (Keycloak Admin API) | Блокування користувача, завершення сесій |
| attendance-service → Redis | RESP / TCP 6379 | Кеш активних сесій, `GEOADD`/`GEOSEARCH` |
| Доменні сервіси, Keycloak → PostgreSQL | SQL / JDBC, TCP 5432 | Транзакційні дані; таблиці outbox та оброблених подій |
| Доменні сервіси ↔ Apache Kafka | Kafka protocol / TCP 9092 | Публікація подій з outbox, споживання подій інших сервісів |
| report-service → Object Storage | S3 API / HTTPS | Генерація presigned URL; PWA завантажує файли напряму |
| ai-service → Google Gemini API | HTTPS / REST | Виклик `generateContent` під Circuit Breaker, Retry, Bulkhead |
| notification-service → Web Push Service | HTTPS / Web Push, VAPID | Надсилання зашифрованих push-повідомлень |
| Identity Provider → SMTP Relay | SMTP / STARTTLS, 587 | Листи-запрошення та скидання пароля |
| Усі контейнери → OTel Collector | OTLP / gRPC, 4317 | Траси, метрики, логи |
| OTel Collector → Observability Backend | Prometheus remote write, OTLP / HTTP | Експорт телеметрії |

Синхронні виклики між доменними сервісами відсутні: дані інших доменів (геозони, призначення, блокування користувачів) надходять через події Apache Kafka та зберігаються в локальних проєкціях, що відповідає вибору брокера в [ADR-001](./adr/0001-choice-of-technology.md). Мережеві зв'язки, не наведені в таблиці, забороняються політиками NetworkPolicy ([SRS-NFR-SEC-08](./srs.md#srs-nfr-sec-08)).

## 2.3. Компонентне моделювання та опис серверного ядра

### 2.3.1. Обґрунтування вибору сервісу

Для декомпозиції обрано **attendance-service**, оскільки він:

- несе найвище навантаження системи: піковий check-in ([SRS-NFR-PERF-03](./srs.md#srs-nfr-perf-03)) та безперервний потік геокоординат ≥ 100 запитів/с ([SRS-NFR-PERF-04](./srs.md#srs-nfr-perf-04));
- містить ключові інваріанти домену: геопросторова верифікація ([SRS-FUN-07](./srs.md#srs-fun-07)) та єдина активна сесія ([SRS-FUN-08](./srs.md#srs-fun-08));
- обробляє персональні геодані з вимогами комплаєнсу ([SRS-NFR-PRIV-01](./srs.md#srs-nfr-priv-01) – [SRS-NFR-PRIV-05](./srs.md#srs-nfr-priv-05));
- одночасно використовує PostgreSQL/PostGIS, Redis та Apache Kafka.

<a id="diagram-level3"></a>

### 2.3.2. Діаграма компонентів attendance-service (C4 Level 3)

```mermaid
flowchart TB
    gw["<b>API Gateway</b><br/>[Container: Spring Cloud Gateway]"]
    kin[["<b>Apache Kafka</b><br/>[Container]<br/>site.events, identity.events"]]

    subgraph svc["attendance-service [Container: Spring Boot 3.4, Java 21]"]
        subgraph inbound["Inbound layer (adapters)"]
            sec["<b>SecurityFilterChain</b><br/>[Spring Security<br/>OAuth2 Resource Server]<br/>Валідація JWT RS256"]
            guard["<b>SiteAccessGuard</b><br/>[@PreAuthorize +<br/>PermissionEvaluator]<br/>RBAC + ownership"]
            val["<b>RequestValidator</b><br/>[Jakarta Bean Validation]<br/>DTO, WGS 84, accuracy"]
            qrc["<b>QrSessionController</b><br/>[@RestController]"]
            cic["<b>AttendanceController</b><br/>[@RestController]<br/>check-in / check-out"]
            loc["<b>LocationController</b><br/>[@RestController]<br/>пакет координат"]
            cons["<b>DomainEventConsumer</b><br/>[@KafkaListener]<br/>ідемпотентний"]
            err["<b>GlobalExceptionHandler</b><br/>[@RestControllerAdvice]<br/>RFC 9457 Problem Details"]
        end

        subgraph app["Application layer (use cases)"]
            qrs["<b>QrSessionUseCase</b><br/>[Service]<br/>Видача токена з TTL"]
            cis["<b>CheckInUseCase</b><br/>[Service, @Transactional]<br/>Інваріант 1 активної сесії"]
            los["<b>LocationIngestionUseCase</b><br/>[Service]"]
            ano["<b>AnomalyDetectionJob</b><br/>[@Scheduled, ShedLock]<br/>Правила аномалій"]
            prj["<b>SiteProjectionUpdater</b><br/>[Service]<br/>Локальна копія геозон"]
        end

        subgraph domain["Domain core (без залежностей від фреймворку)"]
            geo["<b>GeofencePolicy</b><br/>[Domain Service]<br/>Допуск точності GPS"]
            wtc["<b>WorkTimeCalculator</b><br/>[Domain Service]"]
            rules["<b>AnomalyRules</b><br/>[Domain Service]<br/>out-of-zone, immobility"]
            ports["<b>Outbound Ports</b><br/>[Interfaces]<br/>AttendanceRepository, GeofenceQuery,<br/>ActiveSessionCache, LocationStore,<br/>DomainEventPublisher, ProcessedEventStore"]
        end

        subgraph outbound["Outbound layer (adapters)"]
            jpa["<b>JpaAttendanceAdapter</b><br/>[Spring Data JPA]"]
            pgis["<b>PostGisGeofenceAdapter</b><br/>[JdbcTemplate, ST_Covers]"]
            rcache["<b>RedisSessionCacheAdapter</b><br/>[Spring Data Redis]"]
            rgeo["<b>RedisGeoAdapter</b><br/>[GEOADD / GEOSEARCH]"]
            outw["<b>OutboxEventAdapter</b><br/>[JPA, та сама транзакція]"]
            relay["<b>OutboxRelay</b><br/>[@Scheduled + KafkaTemplate]<br/>idempotent producer"]
        end

        tel["<b>Telemetry</b><br/>[Micrometer, OTel Java agent]<br/>метрики, trace-id у логах"]
    end

    pg[("<b>PostgreSQL + PostGIS</b><br/>[Container]<br/>attendance_db")]
    redis[("<b>Redis 7</b><br/>[Container]")]
    kout[["<b>Apache Kafka</b><br/>[Container]<br/>attendance.events"]]
    otel["<b>OTel Collector</b><br/>[Container]"]

    gw -->|"[REST / HTTP/1.1, Bearer JWT]"| sec
    sec -->|"SecurityContext"| guard
    guard -->|"Авторизований запит"| val
    val --> qrc & cic & loc
    qrc -->|"Виклик інтерфейсу (DI)"| qrs
    cic -->|"Виклик інтерфейсу (DI)"| cis
    loc -->|"Виклик інтерфейсу (DI)"| los
    kin -->|"[Kafka protocol / TCP 9092]"| cons
    cons -->|"Виклик інтерфейсу (DI)"| prj

    qrs & cis & los & ano & prj -->|"Використовує"| ports
    cis -->|"Виклик"| geo & wtc
    ano -->|"Виклик"| rules
    qrc & cic & loc -.->|"Виключення"| err

    ports -.->|"Реалізується адаптерами (DIP)"| jpa & pgis & rcache & rgeo & outw

    jpa -->|"[SQL / JDBC]"| pg
    pgis -->|"[SQL / JDBC]"| pg
    outw -->|"INSERT outbox [SQL / JDBC]"| pg
    outw -->|"Polling, FOR UPDATE SKIP LOCKED"| relay
    relay -->|"[Kafka protocol / TCP 9092]"| kout
    rcache -->|"[RESP / TCP 6379]"| redis
    rgeo -->|"[RESP / TCP 6379]"| redis
    tel -.->|"[OTLP / gRPC :4317]"| otel

    classDef ext fill:#438dd5,stroke:#2e6295,color:#ffffff
    classDef comp fill:#85bbf0,stroke:#5d82a8,color:#000000
    classDef core fill:#f5d76e,stroke:#b39b3c,color:#000000
    classDef guardc fill:#e9967a,stroke:#a0634f,color:#000000
    class gw,kin,pg,redis,kout,otel ext
    class qrc,cic,loc,cons,qrs,cis,los,ano,prj,jpa,pgis,rcache,rgeo,outw,relay,tel comp
    class geo,wtc,rules,ports core
    class sec,guard,val,err guardc
    style svc fill:#f4f8fc,stroke:#1168bd,stroke-dasharray:6 4
```

### 2.3.3. Опис компонентів

Сервіс побудовано за принципами Clean Architecture (Ports and Adapters): залежності спрямовані до доменного ядра, доменне ядро не залежить від Spring, JPA, Redis чи Kafka. Зв'язування реалізацій з інтерфейсами виконує Spring IoC-контейнер (Dependency Injection через конструктор).

#### Вхідний шар (Inbound adapters)

| Компонент | Технологія | Роль | Взаємодія |
| --- | --- | --- | --- |
| SecurityFilterChain | Spring Security OAuth2 Resource Server | Повторна валідація підпису та строку дії JWT за JWKS (zero trust після API Gateway) | Servlet Filter, формує `SecurityContext` |
| SiteAccessGuard | `@PreAuthorize`, `PermissionEvaluator` | Перевірка ролі та належності користувача до об'єкта за локальною проєкцією призначень ([SRS-FUN-02](./srs.md#srs-fun-02), [SRS-FUN-03](./srs.md#srs-fun-03)) | Spring AOP-проксі перед методом контролера |
| RequestValidator | Jakarta Bean Validation | Валідація DTO: діапазони WGS 84, точність ≤ 50 м, розмір пакета координат ≤ 10 точок | `@Valid` на параметрах контролера |
| QrSessionController | `@RestController` | `POST /sites/{id}/qr-sessions` ([SRS-FUN-06](./srs.md#srs-fun-06)) | Викликає `QrSessionUseCase` через інтерфейс |
| AttendanceController | `@RestController` | `POST /work-sessions` (check-in), `POST /work-sessions/{sessionId}/check-out`, `GET /me/work-sessions/active`, `POST /me/geo-consents` ([SRS-FUN-07](./srs.md#srs-fun-07) – [SRS-FUN-09](./srs.md#srs-fun-09)) | Викликає `CheckInUseCase` через інтерфейс |
| LocationController | `@RestController` | `POST /work-sessions/{sessionId}/locations` — пакет координат ([SRS-FUN-11](./srs.md#srs-fun-11)) | Викликає `LocationIngestionUseCase` |
| DomainEventConsumer | `@KafkaListener` | Споживання `SiteGeofenceUpdated`, `UserAssigned`, `UserBlocked`; дедуплікація за `eventId` ([SRS-NFR-REL-05](./srs.md#srs-nfr-rel-05)) | Викликає `SiteProjectionUpdater` |
| GlobalExceptionHandler | `@RestControllerAdvice` | Перетворення доменних виключень на RFC 9457 Problem Details (400, 403, 409, 422), без витоку стек-трейсів | Spring MVC exception resolution |

#### Прикладний шар (Use cases)

| Компонент | Роль |
| --- | --- |
| QrSessionUseCase | Видача підписаного токена QR-сесії з TTL 5–60 хв. |
| CheckInUseCase | Транзакційний сценарій check-in/check-out: перевірка токена, виклик `GeofencePolicy`, створення сесії, запис події в outbox в одній транзакції. |
| LocationIngestionUseCase | Запис поточної позиції в Redis GEO та сирих координат у PostgreSQL зі строком зберігання 90 діб ([SRS-NFR-PRIV-02](./srs.md#srs-nfr-priv-02)). |
| AnomalyDetectionJob | Періодичне (60 с) застосування `AnomalyRules` до активних сесій; ShedLock гарантує виконання на одній репліці; результат — подія `AnomalyDetected` ([SRS-FUN-13](./srs.md#srs-fun-13)). |
| SiteProjectionUpdater | Оновлення локальної копії геозон, призначень і блокувань; при `UserBlocked` закриває активну сесію ([SRS-FUN-04](./srs.md#srs-fun-04)). |

#### Доменне ядро

| Компонент | Роль |
| --- | --- |
| GeofencePolicy | Правило належності точки геозоні з урахуванням точності GPS; делегує геометричну перевірку порту `GeofenceQuery`. |
| WorkTimeCalculator | Обчислення тривалості сесії та автозакриття через 12 год ([SRS-FUN-10](./srs.md#srs-fun-10)). |
| AnomalyRules | Правила «вихід за геозону» та «нерухомість понад поріг» з порогами об'єкта. |
| Outbound Ports | Інтерфейси `AttendanceRepository`, `GeofenceQuery`, `ActiveSessionCache`, `LocationStore`, `DomainEventPublisher`, `ProcessedEventStore`, визначені в ядрі (Dependency Inversion Principle). |

#### Вихідний шар (Outbound adapters)

| Компонент | Технологія | Роль |
| --- | --- | --- |
| JpaAttendanceAdapter | Spring Data JPA | Реалізація `AttendanceRepository`; частковий унікальний індекс `UNIQUE (user_id) WHERE status = 'ACTIVE'` забезпечує [SRS-FUN-08](./srs.md#srs-fun-08). |
| PostGisGeofenceAdapter | JdbcTemplate, PostGIS | Реалізація `GeofenceQuery` через `ST_Covers(geofence, ST_Buffer(point::geography, accuracy))`. |
| RedisSessionCacheAdapter | Spring Data Redis | Реалізація `ActiveSessionCache` (TTL = залишок сесії), [SRS-NFR-PERF-05](./srs.md#srs-nfr-perf-05). |
| RedisGeoAdapter | Redis `GEOADD`/`GEOSEARCH` | Реалізація `LocationStore` для поточних позицій ([SRS-FUN-12](./srs.md#srs-fun-12)). |
| OutboxEventAdapter | JPA | Реалізація `DomainEventPublisher`: запис події в таблицю `outbox` у транзакції use case. |
| OutboxRelay | `@Scheduled`, KafkaTemplate | Вибірка записів outbox (`FOR UPDATE SKIP LOCKED`), публікація в `attendance.events` ідемпотентним producer з `acks=all` ([ADR-001](./adr/0001-choice-of-technology.md)). |
| Telemetry | Micrometer, OpenTelemetry Java agent | RED-метрики, `trace_id` у логах, експорт OTLP ([SRS-NFR-OBS-01](./srs.md#srs-nfr-obs-01) – [SRS-NFR-OBS-03](./srs.md#srs-nfr-obs-03)). |

<a id="server-core"></a>

### 2.3.4. Взаємодія рівнів серверного ядра

Запит проходить три рівні в одному напрямку: Inbound Layer → Core Layer → Outbound Layer. Кожен рівень має власну модель даних, а перетворення між моделями виконується на межі рівня. Доменне ядро не отримує HTTP-запитів, JPA-сутностей чи повідомлень Kafka і не знає про їх існування.

**Inbound Layer (вхідні адаптери).** Завдання рівня — перетворити зовнішній запит на перевірену команду або відхилити його до виконання бізнес-логіки.

1. Ланцюг фільтрів Spring Security виконується в порядку: `CorrelationIdFilter` (читає `traceparent`, записує `trace_id` у MDC) → `BearerTokenAuthenticationFilter` (валідація JWT, формування `JwtAuthenticationToken` з ролями з `realm_access.roles`) → `AuthorizationFilter` (правила шляхів; невідомий шлях — `denyAll`).
2. Jackson десеріалізує тіло в незмінний DTO-record, згенерований з `openapi.yaml`; невідоме поле (`FAIL_ON_UNKNOWN_PROPERTIES`) або перевищення `StreamReadConstraints` завершується 400 до виклику контролера.
3. `@Valid` запускає Jakarta Bean Validation: діапазони WGS 84, `accuracyM` ≤ 50, `points` 1..10, шаблони `Money`, `Quantity`.
4. `SiteAccessGuard` (`@PreAuthorize("@siteAccess.canCheckIn(authentication, #request)")`) перевіряє роль, призначення на об'єкт і незаблокованість користувача за локальною проєкцією.
5. Контролер перетворює DTO на команду ядра (`CheckInCommand(userId := sub, qrToken, GeoPoint)`) інтерфейсом відображення MapStruct з `unmappedTargetPolicy = ERROR` і викликає інтерфейс use case. Контролер не містить умов бізнес-логіки й не звертається до репозиторіїв.

**Core Layer (прикладний шар і доменне ядро).** Завдання рівня — виконати бізнес-правила й зберегти інваріанти незалежно від транспорту і сховища.

| Інтерфейс use case | Сигнатура | Інваріанти | Межа транзакції |
| --- | --- | --- | --- |
| `CheckInUseCase` | `WorkSessionView checkIn(CheckInCommand)` | Чинний QR-токен; точка з радіусом точності в межах геозони; одна активна сесія на користувача | Одна транзакція PostgreSQL: читання QR-сесії, `GeofenceQuery`, INSERT `work_session`, INSERT `outbox` |
| `CheckOutUseCase` | `WorkSessionView checkOut(CheckOutCommand)` | Сесія належить користувачу і має статус `ACTIVE` | Одна транзакція; оновлення з `version` (оптимістичне блокування) |
| `LocationIngestionUseCase` | `BatchResult ingest(LocationBatchCommand)` | Точки лише в інтервалі сесії; дублікати `recordedAt` не змінюють стан | Одна транзакція для пакета; запис Redis GEO після commit |
| `QrSessionUseCase` | `QrSessionView issue(IssueQrCommand)` | TTL 5–60 хв; об'єкт активний; прораб призначений на об'єкт | Одна транзакція; у БД зберігається лише SHA-256 токена |

Доменні сервіси (`GeofencePolicy`, `WorkTimeCalculator`, `AnomalyRules`) є чистими функціями над доменними об'єктами без вводу-виводу; їх покрито unit-тестами без контексту Spring. Порушення правила ядро сигналізує доменним виключенням (`OutsideGeofenceException`, `ActiveSessionExistsException`), а не HTTP-статусом: відображення на коди RFC 9457 виконує `GlobalExceptionHandler` вхідного рівня.

**Outbound Layer (вихідні адаптери).** Завдання рівня — реалізувати порти ядра конкретною технологією і перетворити технологічні помилки на доменні або технічні виключення.

| Порт ядра | Адаптер | Технологічні рішення | Перетворення помилок |
| --- | --- | --- | --- |
| `AttendanceRepository` | `JpaAttendanceAdapter` | Spring Data JPA; JPA-сутності є приватними класами адаптера, назовні повертаються доменні об'єкти | `DataIntegrityViolationException` з обмеженням `uq_work_session_active` → `ActiveSessionExistsException` (409) |
| `GeofenceQuery` | `PostGisGeofenceAdapter` | `NamedParameterJdbcTemplate`, запит `ST_Covers(geofence, ST_Buffer(ST_MakePoint(:lon, :lat)::geography, :accuracy))` | `QueryTimeoutException` (`statement_timeout` 3 с) → `ServiceUnavailableException` (503, `Retry-After`) |
| `ActiveSessionCache` | `RedisSessionCacheAdapter` | `HSET` з TTL; тайм-аут команди 200 мс | Помилка Redis не перериває сценарій: читання з PostgreSQL, метрика `cache_fallback_total` |
| `LocationStore` | `RedisGeoAdapter` | `GEOADD`, `ZADD` свіжості | Помилка Redis — пропуск оновлення позиції; наступний пакет через ≤ 60 с |
| `DomainEventPublisher` | `OutboxEventAdapter` | INSERT `outbox` у транзакції use case | Помилка INSERT відкочує всю транзакцію use case |
| — (планове завдання) | `OutboxRelay` | `SELECT … FOR UPDATE SKIP LOCKED LIMIT 100`, KafkaTemplate з `acks=all`, `enable.idempotence=true` | Помилка публікації — запис залишається неопублікованим, повтор через 1 с; алерт, якщо найстаріший запис старший 60 с |

Ізоляцію доменної логіки від інфраструктури забезпечують три механізми: інтерфейси портів оголошено в пакеті `domain`, реалізації — в пакеті `adapter.out`; Spring IoC зв'язує їх через конструктор; тест ArchUnit забороняє залежності `domain` → `adapter` і `domain` → фреймворки (2.1.3). Наслідок для тестування: use case перевіряється з in-memory реалізаціями портів, адаптери — інтеграційними тестами Testcontainers (PostgreSQL + PostGIS, Redis, Kafka).

### 2.3.5. Проходження запиту check-in крізь компоненти

1. API Gateway проксує `POST /work-sessions` ([операція `checkIn`](./api/openapi.yaml)) з JWT; `SecurityFilterChain` валідує токен.
2. `SiteAccessGuard` перевіряє роль «Будівельник» і призначення на об'єкт; `RequestValidator` валідує координати й точність.
3. `AttendanceController` викликає `CheckInUseCase` через інтерфейс.
4. `CheckInUseCase` у межах однієї транзакції PostgreSQL: перевіряє токен QR-сесії, викликає `GeofencePolicy` (→ `GeofenceQuery` → PostGIS), створює запис сесії (→ `AttendanceRepository`) і записує подію `CheckedIn` (→ `DomainEventPublisher` → таблиця outbox).
5. Порушення унікального індексу перетворюється на `ActiveSessionExistsException`, яке `GlobalExceptionHandler` повертає як HTTP 409.
6. Після commit сесія кешується в Redis; `OutboxRelay` публікує подію в Apache Kafka, звідки її споживає notification-service.

<a id="appsec"></a>

## 2.4. Контур безпеки програмного рішення (Application Security)

Контур безпеки спроєктовано за вимогами [SRS-NFR-SEC-01](./srs.md#srs-nfr-sec-01) – [SRS-NFR-SEC-09](./srs.md#srs-nfr-sec-09) і [SRS-NFR-PRIV-05](./srs.md#srs-nfr-priv-05) та верифікується за OWASP ASVS 4.0 рівня 2 (розділи V2, V3, V4) і OWASP API Security Top 10 (2023). Кожен механізм прив'язано до компонента [C4 Level 3](#diagram-level3) або контейнера [C4 Level 2](#diagram-level2).

### 2.4.1. Межі довіри

| Межа | Сторони | Загроза | Контроль |
| --- | --- | --- | --- |
| TB-1 | Інтернет → Ingress Controller | Перехоплення трафіку, flood | TLS 1.3 (мінімум 1.2), HSTS; 20 з'єднань і 50 запитів/с з однієї IP-адреси до автентифікації |
| TB-2 | Ingress → API Gateway | Запит без токена або з підробленим токеном | Валідація JWT RS256, RBAC маршруту, rate limiting на користувача |
| TB-3 | API Gateway → доменний сервіс | Обхід Gateway зсередини кластера | Повторна валідація JWT у `SecurityFilterChain`; NetworkPolicy дозволяє вхід лише від Gateway |
| TB-4 | Сервіс → PostgreSQL / Redis / Kafka | Компрометація облікових даних, доступ до чужих даних | Окремий обліковий запис на сервіс з мінімальними правами; NetworkPolicy |
| TB-5 | ai-service → Google Gemini API | Витік ПДн, prompt injection, неконтрольовані витрати | Знеособлення тексту, валідація відповіді за JSON Schema, квота викликів, egress лише до домену API |
| TB-6 | PWA → Object Storage | Завантаження шкідливого або завеликого файлу | Presigned URL з фіксованими типом, розміром і SHA-256; перевірка magic bytes |

### 2.4.2. Автентифікація та керування сесіями

| Механізм | Параметри | Компонент |
| --- | --- | --- |
| Протокол | OAuth 2.0 Authorization Code + PKCE (S256), OpenID Connect; публічний клієнт `bricklayers-pwa` без client secret | Identity Provider (Keycloak 26) |
| Хешування паролів | Argon2id: пам'ять 19 MiB (`19456` KiB), 2 ітерації, паралелізм 1, довжина хешу 32 байти, сіль 16 байт (рекомендований профіль OWASP Password Storage Cheat Sheet); параметри SPI `password-hashing-argon2` | Keycloak |
| Політика паролів | Довжина ≥ 12, заборона збігу з логіном і email, історія 5 паролів, перевірка за переліком скомпрометованих паролів | Keycloak Password Policy |
| Захист від підбору | Brute Force Detection: після 5 невдалих спроб — блокування з кроком 60 с, максимум 15 хв; скидання лічильника через 12 год | Keycloak |
| Багатофакторна автентифікація | TOTP (RFC 6238) обов'язковий для ролі SUPERADMIN | Keycloak Required Action |
| Access-токен | JWT RS256, 15 хв; `iss`, `aud = bricklayers-api`, `exp`, `nbf`, `sub`, `realm_access.roles`; допустимий алгоритм лише RS256 (`none`, HS256 відхиляються); допуск розбіжності годинників 30 с | API Gateway, `SecurityFilterChain` |
| Refresh-токен | 7 діб, ротація при кожному використанні, повторне використання відкликає всю сесію (Revoke Refresh Token, max reuse 0) | Keycloak ([SRS-NFR-SEC-01](./srs.md#srs-nfr-sec-01)) |
| Зберігання токенів на клієнті | Access- і refresh-токени — лише в пам'яті застосунку (не в `localStorage`, `sessionStorage` чи IndexedDB); після перезавантаження сторінки — тихе оновлення через SSO-cookie Keycloak (`HttpOnly`, `Secure`, `SameSite=Lax`, шлях `/auth`) з `prompt=none` | PWA Client |
| Ключі підпису | RSA 2048, ротація кожні 90 діб з періодом співіснування двох ключів у JWKS; кеш JWKS у Gateway 10 хв | Keycloak, API Gateway |
| Блокування акаунта | Вимкнення користувача і відкликання refresh-токенів у Keycloak; подія `UserBlocked`; кожен сервіс відхиляє чинний access-токен заблокованого користувача після оновлення проєкції (≤ 60 с) | project-service, `SiteAccessGuard` ([SRS-FUN-04](./srs.md#srs-fun-04)) |

### 2.4.3. Авторизація: RBAC, ABAC і захист від BOLA/IDOR

Авторизація виконується на трьох рівнях за принципом deny by default:

1. **API Gateway (грубозерниста RBAC).** Маршрут дозволено лише ролям з `x-roles` контракту; невідомий маршрут — 404.
2. **Метод контролера (RBAC).** `@PreAuthorize("hasRole('WORKER')")` дублює правило Gateway: сервіс не покладається на те, що запит пройшов через Gateway (TB-3).
3. **Об'єкт (ABAC).** `SiteAccessGuard` реалізує `PermissionEvaluator` з атрибутами: `sub` токена, роль, `site_id` ресурсу, локальні проєкції `assignment_projection` (активні призначення) і `user_status_projection` (блокування). Репозиторії обмежують кожен запит атрибутом власника: `WHERE id = :id AND user_id = :sub` для робочих сесій, `WHERE id = :id AND site_id IN (:assignedSites)` для заявок, `material_request.supplier_id = :sub` для заявок і замовлень постачальника.

Ресурс, що не належить користувачу, повертає 404 `NOT_FOUND` з тим самим тілом і часом обробки, що й неіснуючий (OWASP API1:2023). Ідентифікатор користувача ніколи не приймається від клієнта. Ідентифікатори UUIDv7 частково впорядковані в часі, тому їх непередбачуваність не розглядається як захист — захистом є лише перевірка атрибутів. Перевірку покрито інтеграційними тестами для кожного маршруту з параметром шляху: запит користувача іншого об'єкта повинен отримати 404 ([SRS-NFR-SEC-07](./srs.md#srs-nfr-sec-07)).

### 2.4.4. Валідація вхідних даних і захист від Mass Assignment

| Загроза | Механізм |
| --- | --- |
| Mass Assignment (OWASP API3:2023) | Тіло запиту десеріалізується лише в DTO-record, згенерований з `openapi.yaml`; JPA-сутності ніколи не є параметром `@RequestBody`. Поля, що контролює сервер (`id`, `status`, `foremanId`, `userId`, `version`, `createdAt`), відсутні у DTO створення. Схеми контракту мають `additionalProperties: false`, Jackson — `FAIL_ON_UNKNOWN_PROPERTIES = true`: невідоме поле повертає 400 |
| Некоректні значення | Jakarta Bean Validation (Hibernate Validator 8) на DTO: діапазони, шаблони, розміри масивів; помилки повертаються масивом `errors` RFC 9457 без відлуння введеного значення |
| Відображення DTO → команда | MapStruct з `unmappedTargetPolicy = ERROR`: нове поле DTO без явного правила відображення ламає збірку, а не потрапляє в сутність |
| Ресурсне виснаження парсера | Тіло ≤ 64 KiB (Ingress, фільтр `RequestSize` Gateway); Jackson `StreamReadConstraints`: вкладеність ≤ 50, рядок ≤ 100 000 символів, число ≤ 100 цифр |
| Збережений XSS | Вільний текст (коментарі, описи) зберігається без змін і виводиться React як текстовий вузол; `dangerouslySetInnerHTML` заборонено правилом ESLint; Content-Security-Policy: `default-src 'self'; script-src 'self'; img-src 'self' blob: https://*.tile.openstreetmap.org <origin Object Storage>; connect-src 'self' <origin Object Storage>; frame-ancestors 'none'` |
| Шкідливі файли | Перелік MIME (`image/jpeg`, `image/png`, `image/webp`), перевірка magic bytes після завантаження, видалення EXIF; об'єкти віддаються з `Content-Disposition: attachment` і `X-Content-Type-Options: nosniff` |

### 2.4.5. Захист від ін'єкцій

| Вектор | Механізм | Контроль у CI |
| --- | --- | --- |
| SQL injection | JPA/JPQL з іменованими параметрами; PostGIS-запити — `NamedParameterJdbcTemplate` (координати, точність — параметри `:lat`, `:lon`, `:accuracy`); конкатенація рядків у SQL заборонена; сортування — лише значення enum, відображені на фіксовані вирази | SonarQube (правило S3649), Semgrep `java.lang.security.audit.sqli` |
| Log injection | Структуровані JSON-логи (Logback + logstash-encoder): значення екрануються, символи CR/LF не створюють нових записів | Перевірка конфігурації логера в тесті |
| Prompt injection (LLM) | Інструкція моделі фіксована в системному повідомленні; текст дефекту передається окремою частиною як дані; відповідь приймається лише за JSON Schema (`severity` enum, `recommendation` ≤ 2000 символів), інакше — статус `FAILED`; рекомендація має позначку «Консультативна» і не змінює стан дефекту автоматично ([SRS-FUN-26](./srs.md#srs-fun-26)) | Unit-тести з ворожими промптами |
| SSRF | Сервіси не завантажують URL, отримані від користувача; адреса Gemini API — конфігурація; egress NetworkPolicy дозволяє ai-service лише вихід до `generativelanguage.googleapis.com:443` | — |

### 2.4.6. Обмеження частоти запитів і захист від DoS

| Рівень | Правило | Реакція |
| --- | --- | --- |
| Ingress Controller | 20 одночасних з'єднань і 50 запитів/с з однієї IP-адреси; тіло ≤ 64 KiB; тайм-аут читання тіла 10 с | 503 / 413 |
| API Gateway | Token bucket у Redis: 20 запитів/с на користувача (burst 40); check-in — 5 спроб/хв; LLM-оцінка — 10 запитів/хв ([SRS-NFR-SEC-03](./srs.md#srs-nfr-sec-03)); при недоступності Redis — локальний обмежувач у пам'яті репліки | 429 `RATE_LIMITED`, `Retry-After` |
| Keycloak | Brute Force Detection (2.4.2) | Тимчасове блокування входу |
| Сервіс | HikariCP: пул 20 з'єднань, `connectionTimeout` 2 с; `statement_timeout` 3 с; Bulkhead 10 викликів Gemini API | 503 `SERVICE_UNAVAILABLE` |
| QR-токен | 256 біт випадковості, TTL 5–60 хв, у БД лише SHA-256: перебір неможливий за ліміту 5 спроб/хв | 422 `QR_TOKEN_INVALID` |

### 2.4.7. Журнал аудиту та подій безпеки

| Журнал | Події | Зберігання | Захист |
| --- | --- | --- | --- |
| Audit trail (`audit_log`, project_db) | Зміна ролі, призначення, блокування акаунта, ручна корекція робочого часу ([SRS-FUN-05](./srs.md#srs-fun-05)): хто (`sub`), що, коли, значення до і після, `trace_id` | ≥ 1 рік | Append-only: обліковий запис сервісу має лише `INSERT`, `SELECT`; `UPDATE`/`DELETE` відкликано ([SRS-NFR-SEC-09](./srs.md#srs-nfr-sec-09)) |
| Події безпеки (Loki, мітка `security=true`) | 401 і 403 з кодом, 404 на ресурси з параметром шляху, 429, `IDEMPOTENCY_KEY_REUSED`, невдалі входи Keycloak (Event Listener), відкриття Circuit Breaker | 90 діб | Без токенів, координат і ПДн: маскування в Logback ([SRS-NFR-PRIV-05](./srs.md#srs-nfr-priv-05)) |
| Алерти (Grafana) | > 20 відповідей 403/404 від одного `sub` за 5 хв (ознака перебору ідентифікаторів); > 50 невдалих входів за 5 хв; повторне використання refresh-токена | — | Сповіщення адміністратору |

### 2.4.8. Секрети та облікові дані

- Секрети не зберігаються в Git, образах і файлах `.env` репозиторію: `.env*` внесено до `.gitignore`; Gitleaks виконується в pre-commit і в CI, знахідка блокує злиття ([SRS-NFR-SEC-06](./srs.md#srs-nfr-sec-06)).
- Секрети кластера — Kubernetes Secrets, зашифровані Sealed Secrets; монтуються як файли, а не змінні середовища, щоб не потрапляти в дампи процесу та логи.
- Облікові записи PostgreSQL розділено: `<service>_app` — DML лише на власні таблиці; `<service>_migrator` — DDL для Flyway, використовується лише Job міграції; автентифікація `scram-sha-256` через `hostssl`.
- Redis — ACL-користувач на сервіс з дозволеними префіксами ключів (`att:*`, `request_rate_limiter.*`); Kafka — SASL/SCRAM-SHA-512 і ACL: сервіс публікує лише у власний топік і читає лише підписані топіки.
- Ключ Gemini API доступний лише ai-service; клієнт Keycloak Admin API для project-service має лише роль `manage-users`. Ротація облікових даних — 90 діб.

### 2.4.9. Безпека ланцюга постачання і середовища виконання

| Контроль | Інструмент | Критерій блокування |
| --- | --- | --- |
| Вразливості залежностей | Trivy (`fs`, Maven і npm), Renovate для оновлень | 0 Critical/High ([SRS-NFR-SEC-04](./srs.md#srs-nfr-sec-04)) |
| Статичний аналіз | SonarQube Quality Gate, Semgrep | Quality Gate: Passed ([SRS-NFR-QUAL-02](./srs.md#srs-nfr-qual-02)) |
| Образи контейнерів | Trivy `image`; базові образи distroless JRE 21 | 0 HIGH/CRITICAL з наявним виправленням ([SRS-NFR-SEC-05](./srs.md#srs-nfr-sec-05)) |
| SBOM | CycloneDX (Maven plugin, `@cyclonedx/cyclonedx-npm`) | Артефакт кожної збірки |
| DAST | OWASP ZAP baseline scan на staging | 0 знахідок рівня High ([SRS-NFR-SEC-07](./srs.md#srs-nfr-sec-07)) |
| Pod Security | `runAsNonRoot`, `readOnlyRootFilesystem`, `capabilities.drop: [ALL]`, `allowPrivilegeEscalation: false`; Pod Security Standard `restricted` | Відмова admission controller |
| Службові ендпоінти | Spring Boot Actuator на окремому порту 8081, не опублікованому Service та Ingress; відкрито лише `health`, `prometheus` | — |

### 2.4.10. Відповідність OWASP API Security Top 10 (2023)

| Ризик | Механізм Bricklayers | Підрозділ |
| --- | --- | --- |
| API1 Broken Object Level Authorization | `SiteAccessGuard`, умови `WHERE` за власником, 404 для чужих ресурсів | 2.4.3 |
| API2 Broken Authentication | Keycloak, PKCE, RS256, Argon2id, Brute Force Detection, TOTP для SUPERADMIN | 2.4.2 |
| API3 Broken Object Property Level Authorization | DTO без серверних полів, `additionalProperties: false`, MapStruct `ERROR` | 2.4.4 |
| API4 Unrestricted Resource Consumption | Ліміти тіла, пагінація ≤ 50, rate limiting, presigned URL з розміром | 2.4.6, [2.5.7](#data-flows) |
| API5 Broken Function Level Authorization | RBAC на Gateway і `@PreAuthorize` в сервісі, deny by default | 2.4.3 |
| API6 Unrestricted Access to Sensitive Business Flows | Check-in 5/хв, `Idempotency-Key`, квота LLM | 2.4.6 |
| API7 Server Side Request Forgery | Відсутність завантаження URL користувача, egress NetworkPolicy | 2.4.5 |
| API8 Security Misconfiguration | Same-origin CORS, CSP, HSTS, Actuator на внутрішньому порту, Pod Security | 2.4.4, 2.4.9 |
| API9 Improper Inventory Management | Єдиний контракт `openapi.yaml` з `redocly lint` у CI, префікс `/api/v1` | [2.5.1](#api-contracts) |
| API10 Unsafe Consumption of APIs | Тайм-аут і Circuit Breaker для Gemini API, валідація відповіді за JSON Schema | 2.4.5 |

### 2.4.11. Залишкові ризики

| Ризик | Обґрунтування прийняття | Умова перегляду |
| --- | --- | --- |
| Трафік між подами без mTLS | Синхронних викликів між доменними сервісами немає; NetworkPolicy default deny; service mesh перевищує бюджет ресурсів dev-кластера (2.1.5) | Розгортання в спільному кластері з іншими системами |
| Вікно ≤ 60 с після блокування акаунта | Визначається затримкою споживача `UserBlocked`; відповідає [SRS-FUN-04](./srs.md#srs-fun-04) | Consumer lag > 30 с (алерт) |
| Якість знеособлення тексту регулярними виразами | Пропуск нестандартного запису ПДн можливий; у Gemini API надсилається лише опис дефекту без вкладень | Результати тестового набору з 50 описів ([SRS-FUN-25](./srs.md#srs-fun-25)) |

<a id="api-contracts"></a>

## 2.5. Специфікація міжсервісних контрактів та топологія API-маршрутів

### 2.5.1. Межа контракту

Контракт зафіксовано за підходом API-First у форматі **OpenAPI 3.0.3 (YAML)**, версія 1.2.0. Деталізовану специфікацію ендпоінтів зафіксовано у файлі [openapi.yaml](./api/openapi.yaml).

| Параметр | Значення |
| --- | --- |
| Споживач | PWA Client (React 18, TypeScript); клієнтський SDK генерується `openapi-generator` (`typescript-fetch`) |
| Шлях запиту | PWA Client → Ingress Controller (TLS 1.3) → API Gateway (валідація JWT, rate limiting) → attendance-service / order-service / report-service ([C4 Level 2](#diagram-level2)) |
| Постачальники | attendance-service (тег `Attendance`), order-service (тег `Material Requests`), report-service (тег `Progress Reports`); серверні стаби — `openapi-generator` (`spring`, `interfaceOnly=true`) |
| Протокол | REST / HTTP/1.1, JSON; помилки — `application/problem+json` (RFC 9457) |
| Автентифікація | `bearerAuth` (JWT RS256 від Keycloak), `oidc` (Authorization Code + PKCE) — [SRS-FUN-01](./srs.md#srs-fun-01), [SRS-NFR-SEC-01](./srs.md#srs-nfr-sec-01) |
| Версіонування | Префікс шляху `/api/v1`; несумісні зміни — `/api/v2` з підтримкою v1 ≥ 1 семестр |
| Валідація | `redocly lint` (recommended ruleset): 0 помилок, 0 попереджень; запуск у CI ([SRS-NFR-QUAL-04](./srs.md#srs-nfr-qual-04)) |

Міжсервісна взаємодія доменних сервісів виконується лише через Apache Kafka ([ADR-001](./adr/0001-choice-of-technology.md)); синхронних REST-контрактів між доменними сервісами не існує. Контракти подій описуються AsyncAPI 3.0 на етапі 5 календарного плану за правилами: кожна подія містить `eventId`, `eventType`, `eventVersion`, `occurredAt`; допускаються лише адитивні зміни схеми (нове необов'язкове поле); споживачі ігнорують невідомі поля (tolerant reader); перейменування чи видалення поля створює нову версію події, яку виробник публікує паралельно зі старою до переходу всіх споживачів.

### 2.5.2. Операції

| operationId | Метод і шлях | Роль | Успіх | Помилки | Вимоги |
| --- | --- | --- | --- | --- | --- |
| `grantGeoConsent` | `POST /me/geo-consents` | WORKER, FOREMAN | 201 / 200 | 400, 401, 403, 413, 429, 500 | [SRS-FUN-14](./srs.md#srs-fun-14) |
| `createQrSession` | `POST /sites/{siteId}/qr-sessions` | FOREMAN | 201 + `Location` | 400, 401, 403, 404, 413, 422, 429, 500 | [SRS-FUN-06](./srs.md#srs-fun-06) |
| `listSiteMaterialRequests` | `GET /sites/{siteId}/material-requests` | FOREMAN, CUSTOMER, SUPERADMIN | 200 | 400, 401, 403, 404, 429, 500 | [SRS-FUN-15](./srs.md#srs-fun-15), [SRS-FUN-18](./srs.md#srs-fun-18) |
| `checkIn` | `POST /work-sessions` | WORKER | 201 + `Location` | 400, 401, 403, 409, 413, 422, 429, 500, 503 | [SRS-FUN-07](./srs.md#srs-fun-07), [SRS-FUN-08](./srs.md#srs-fun-08) |
| `getActiveWorkSession` | `GET /me/work-sessions/active` | WORKER | 200 | 401, 403, 404, 429, 500 | [SRS-NFR-PERF-05](./srs.md#srs-nfr-perf-05) |
| `checkOut` | `POST /work-sessions/{sessionId}/check-out` | WORKER | 200 | 400, 401, 403, 404, 409, 413, 429, 500 | [SRS-FUN-09](./srs.md#srs-fun-09) |
| `submitLocationBatch` | `POST /work-sessions/{sessionId}/locations` | WORKER | 202 | 400, 401, 403, 404, 409, 413, 429, 500 | [SRS-FUN-11](./srs.md#srs-fun-11), [SRS-NFR-PRIV-01](./srs.md#srs-nfr-priv-01) |
| `createMaterialRequest` | `POST /material-requests` + `Idempotency-Key` | FOREMAN | 201 / 200 replay | 400, 401, 403, 409, 413, 422, 429, 500 | [SRS-FUN-15](./srs.md#srs-fun-15), [SRS-FUN-16](./srs.md#srs-fun-16) |
| `getMaterialRequest` | `GET /material-requests/{requestId}` | FOREMAN, CUSTOMER, SUPPLIER, SUPERADMIN | 200 + `ETag` / 304 | 401, 403, 404, 429, 500 | [SRS-FUN-18](./srs.md#srs-fun-18) |
| `decideMaterialRequest` | `POST /material-requests/{requestId}/decision` + `If-Match` | CUSTOMER | 200 + `ETag` | 400, 401, 403, 404, 409, 412, 413, 428, 429, 500 | [SRS-FUN-17](./srs.md#srs-fun-17), [SRS-FUN-20](./srs.md#srs-fun-20) |
| `confirmSupplierOrder` | `POST /supplier-orders/{orderId}/confirmation` | SUPPLIER | 200 | 400, 401, 403, 404, 409, 413, 422, 429, 500 | [SRS-FUN-19](./srs.md#srs-fun-19), [SRS-FUN-20](./srs.md#srs-fun-20) |
| `acceptDelivery` | `POST /material-requests/{requestId}/acceptance` + `If-Match` | FOREMAN | 200 + `ETag` | 400, 401, 403, 404, 409, 412, 413, 422, 428, 429, 500 | [SRS-FUN-21](./srs.md#srs-fun-21) |
| `createProgressMediaUploadUrls` | `POST /progress-media/upload-urls` | FOREMAN | 201 | 400, 401, 403, 404, 413, 429, 500 | [SRS-FUN-27](./srs.md#srs-fun-27) |

Операції-дії (`check-out`, `decision`, `confirmation`, `acceptance`) оформлено як `POST` на підресурс: кожна запускає доменний сценарій з інваріантами та подіями, а не довільну зміну поля, тому `PATCH` з полем `status` приховав би бізнес-правила від контракту.

### 2.5.3. Модель помилок

Кожна відповідь 4xx/5xx містить тіло `Problem` (RFC 9457) з полями `type`, `title`, `status`, `code`, `detail`, `instance`, `traceId` та масивом `errors` для помилок валідації. Поле `code` (enum `ProblemCode`, 23 значення) є стабільним контрактом для клієнта; текст `title`/`detail` може змінюватися.

| HTTP | `code` | Джерело |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | `RequestValidator` (Jakarta Bean Validation) — порушення схеми: діапазони WGS 84, `accuracyM` > 50, формат `Money`/`Quantity`, невідоме поле тіла |
| 401 | `UNAUTHENTICATED` | `SecurityFilterChain`: токен відсутній, прострочений, `alg: none`, невірний підпис; заголовок `WWW-Authenticate` |
| 403 | `FORBIDDEN`, `SITE_ACCESS_DENIED`, `USER_BLOCKED`, `GEO_CONSENT_REQUIRED` | `SiteAccessGuard`, перевірки алгоритму check-in |
| 404 | `NOT_FOUND` | Ресурс відсутній або не належить об'єктам користувача (захист від BOLA: факт існування чужого ресурсу не розкривається) |
| 409 | `ACTIVE_SESSION_EXISTS`, `SESSION_NOT_ACTIVE`, `INVALID_STATE_TRANSITION`, `IDEMPOTENCY_REQUEST_IN_PROGRESS` | Інваріанти домену, частковий унікальний індекс `work_session` |
| 412 / 428 | `VERSION_CONFLICT` / `PRECONDITION_REQUIRED` | Оптимістичне блокування `material_request.version` |
| 413 | `PAYLOAD_TOO_LARGE` | Тіло запиту > 64 KiB: Ingress Controller, фільтр `RequestSize` API Gateway |
| 422 | `QR_TOKEN_INVALID`, `QR_TOKEN_EXPIRED`, `OUTSIDE_GEOFENCE`, `SITE_NOT_ACTIVE`, `IDEMPOTENCY_KEY_REUSED`, `ITEMS_MISMATCH` | Бізнес-правила при синтаксично валідному запиті |
| 429 | `RATE_LIMITED` | API Gateway, `Retry-After` ([SRS-NFR-SEC-03](./srs.md#srs-nfr-sec-03)) |
| 500 | `INTERNAL_ERROR` | `GlobalExceptionHandler`; стек-трейс і SQL не повертаються |
| 503 | `SERVICE_UNAVAILABLE` | Вичерпано пул з'єднань або тайм-аут PostgreSQL; `Retry-After` |

### 2.5.4. Відповідність типів API та схеми даних

| Поле API | Тип API | Колонка БД | Тип БД |
| --- | --- | --- | --- |
| `*Id`, `userId` | `string`, `format: uuid` | `id`, `*_id` | `uuid` |
| `checkInAt`, `recordedAt`, `expiresAt` | `string`, `format: date-time` (UTC) | `*_at` | `timestamptz` |
| `latitude`, `longitude` | `number`, `double`, діапазони WGS 84 | `check_in_point`, `point` | `geography(Point,4326)` (`ST_MakePoint(lon, lat)`) |
| `accuracyM` | `number`, 0..50 | `*_accuracy_m` | `numeric(5,1)` (округлення до 0,1 м) |
| `unitPrice`, `requestedUnitPrice` | `Money`: рядок `^(0\|[1-9]\d{0,11})\.\d{2}$` | `unit_price_*`, `reference_price` | `numeric(14,2)` |
| `quantity`, `quantityAccepted` | `Quantity`: рядок, ≤ 9 цілих і 3 дробові знаки | `quantity_*` | `numeric(12,3)` |
| `priceTolerancePct`, `deviationPct` | `Percent` / рядок з 2 знаками | `price_tolerance_pct`, `deviation_pct` | `numeric(5,2)`, `numeric(7,2)` |
| `status` (WorkSession) | `enum WorkSessionStatus` (4) | `work_session.status` | `varchar(24)` + `CHECK` (ті самі 4) |
| `status` (MaterialRequest) | `enum MaterialRequestStatus` (9) | `material_request.status` | `varchar(32)` + `CHECK` (ті самі 9) |
| `version`, `ETag` | `integer int64` / `"N"` | `version` | `bigint` |
| `Idempotency-Key` | заголовок, `uuid` | `idempotency_record.idempotency_key` | `uuid` |
| `qrToken` | base64url, 43 символи | `qr_session.token_hash` | `char(64)` (SHA-256 hex) |
| `itemCount` (MaterialRequestSummary) | `integer` 1..100 | `count(material_request_item.id)` | обчислюється запитом |
| `contentLength`, `contentType` (MediaFile) | `int64` ≤ 10 485 760; enum (3) | `progress_media.size_bytes`, `content_type` | `integer` + `CHECK ≤ 10485760`; `varchar(32)` + `CHECK` (ті самі 3) |
| `sha256` (MediaFile) | base64, 44 символи (формат `x-amz-checksum-sha256`) | `progress_media.sha256` | `char(64)`, hex; перетворення в report-service |

Результати перехресної перевірки типів — у [розділі 2.8](#integration-audit).

<a id="api-topology"></a>

### 2.5.5. Карта інтерфейсних маршрутів системи

Усі шляхи наведено відносно бази `https://{host}/api/v1`. Кожен маршрут вимагає заголовка `Authorization: Bearer <JWT RS256>`; публічних маршрутів API не існує. Ідентифікатор користувача в параметрах і тілі не передається — сервіс визначає його з claim `sub` токена.

| ID | Метод | URI | Вхідні параметри / Payload | Призначення | Контейнер-обробник |
| --- | --- | --- | --- | --- | --- |
| API-REQ-01 | `POST` | `/me/geo-consents` | body `GeoConsentRequest`: `policyVersion` string `^\d{1,3}\.\d{1,3}$` | Згода на обробку геоданих (`grantGeoConsent`) | attendance-service |
| API-REQ-02 | `POST` | `/sites/{siteId}/qr-sessions` | path `siteId` uuid; body `QrSessionCreateRequest`: `ttlMinutes` integer 5..60, необов'язковий | Видача QR-сесії об'єкта (`createQrSession`) | attendance-service |
| API-REQ-03 | `GET` | `/sites/{siteId}/material-requests` | path `siteId` uuid; query `limit` integer 1..50 (20), `cursor` string `^[A-Za-z0-9_-]{16,256}$`, `status` enum `MaterialRequestStatus` | Сторінка заявок об'єкта (`listSiteMaterialRequests`) | order-service |
| API-REQ-04 | `POST` | `/work-sessions` | body `CheckInRequest`: `qrToken` string (43, base64url), `location` `GeoPoint` (`latitude` −90..90, `longitude` −180..180, `accuracyM` 0..50, `recordedAt` date-time) | Check-in з геоверифікацією (`checkIn`) | attendance-service |
| API-REQ-05 | `GET` | `/me/work-sessions/active` | — | Активна сесія поточного користувача (`getActiveWorkSession`) | attendance-service |
| API-REQ-06 | `POST` | `/work-sessions/{sessionId}/check-out` | path `sessionId` uuid; body `CheckOutRequest`: `location` `GeoPoint` | Check-out (`checkOut`) | attendance-service |
| API-REQ-07 | `POST` | `/work-sessions/{sessionId}/locations` | path `sessionId` uuid; body `LocationBatchRequest`: `points` `GeoPoint[1..10]` | Пакет геокоординат (`submitLocationBatch`) | attendance-service |
| API-REQ-08 | `POST` | `/material-requests` | header `Idempotency-Key` uuid; body `MaterialRequestCreate`: `siteId`, `supplierId` uuid, `desiredDeliveryDate` date, `currency` ISO 4217, `items[1..100]` (`catalogItemId` uuid, `quantity` `Quantity`, `unitPrice` `Money`) | Створення заявки (`createMaterialRequest`) | order-service |
| API-REQ-09 | `GET` | `/material-requests/{requestId}` | path `requestId` uuid; header `If-None-Match` `"N"`, необов'язковий | Заявка з позиціями та `ETag` (`getMaterialRequest`) | order-service |
| API-REQ-10 | `POST` | `/material-requests/{requestId}/decision` | path `requestId` uuid; header `If-Match` `"N"`; body `MaterialRequestDecision` oneOf: `{decision: APPROVE, comment?}` / `{decision: REJECT, comment 1..1000}` | Погодження або відхилення (`decideMaterialRequest`) | order-service |
| API-REQ-11 | `POST` | `/supplier-orders/{orderId}/confirmation` | path `orderId` uuid; body `SupplierOrderConfirmation`: `items[1..100]` (`requestItemId` uuid, `unitPrice` `Money`) | Підтвердження цін, крок Saga (`confirmSupplierOrder`) | order-service |
| API-REQ-12 | `POST` | `/material-requests/{requestId}/acceptance` | path `requestId` uuid; header `If-Match` `"N"`; body `DeliveryAcceptance`: `items[1..100]` (`requestItemId` uuid, `quantityAccepted` `Quantity`) | Приймання поставки (`acceptDelivery`) | order-service |
| API-REQ-13 | `POST` | `/progress-media/upload-urls` | body `MediaUploadRequest`: `siteId` uuid, `files[1..10]` (`contentType` `image/jpeg` / `image/png` / `image/webp`, `contentLength` 1..10 485 760, `sha256` base64) | Presigned URL для зображень запису прогресу (`createProgressMediaUploadUrls`) | report-service, Object Storage |

#### Авторизація та обмеження маршрутів

| ID | Ролі (RBAC) | Перевірка належності об'єкта (ABAC) | Ліміт запитів | Тіло, max |
| --- | --- | --- | --- | --- |
| API-REQ-01 | WORKER, FOREMAN | Лише власний запис (`sub`) | 20 запитів/с | 64 KiB |
| API-REQ-02 | FOREMAN | `siteId` ∈ призначення прораба | 20 запитів/с | 64 KiB |
| API-REQ-03 | FOREMAN, CUSTOMER, SUPERADMIN | `siteId` ∈ призначення; інакше 404; курсор підписано HMAC і прив'язано до `siteId` | 20 запитів/с | — |
| API-REQ-04 | WORKER | Об'єкт QR-сесії ∈ призначення працівника | 5 спроб/хв | 64 KiB |
| API-REQ-05 | WORKER | Лише власна сесія (`sub`) | 20 запитів/с | — |
| API-REQ-06 | WORKER | `work_session.user_id = sub`; інакше 404 | 20 запитів/с | 64 KiB |
| API-REQ-07 | WORKER | `work_session.user_id = sub`; інакше 404 | 20 запитів/с | 64 KiB |
| API-REQ-08 | FOREMAN | `siteId` з тіла ∈ призначення; інакше 403 `SITE_ACCESS_DENIED` | 20 запитів/с | 64 KiB |
| API-REQ-09 | FOREMAN, CUSTOMER, SUPPLIER, SUPERADMIN | `site_id` ∈ призначення або `material_request.supplier_id = sub`; інакше 404 | 20 запитів/с | — |
| API-REQ-10 | CUSTOMER | `site_id` ∈ об'єкти замовника; інакше 404 | 20 запитів/с | 64 KiB |
| API-REQ-11 | SUPPLIER | `material_request.supplier_id = sub` для заявки замовлення; інакше 404 | 20 запитів/с | 64 KiB |
| API-REQ-12 | FOREMAN | `site_id` ∈ призначення прораба; інакше 404 | 20 запитів/с | 64 KiB |
| API-REQ-13 | FOREMAN | `siteId` ∈ призначення прораба | 20 запитів/с | 64 KiB; файл ≤ 10 МБ поза API |

Матрицю звірено з [openapi.yaml](./api/openapi.yaml) 1.2.0 скриптом, що порівнює `operationId`, метод, шлях, параметри, схему тіла та `x-roles`: 13 операцій контракту — 13 рядків матриці, розбіжностей 0.

<a id="data-flows"></a>

### 2.5.6. Наскрізні потоки даних (Data Flows)

#### DF-01. Check-in з геоверифікацією (API-REQ-04)

```mermaid
sequenceDiagram
    autonumber
    participant P as PWA Client
    participant I as Ingress Controller
    participant G as API Gateway
    participant A as attendance-service
    participant DB as PostgreSQL (attendance_db)
    participant R as Redis 7
    participant K as Apache Kafka
    P->>I: POST /api/v1/work-sessions (TLS 1.3, Bearer JWT, JSON ≤ 64 KiB)
    I->>G: HTTP/1.1, X-Request-ID, traceparent
    G->>G: JWT RS256 (JWKS), роль WORKER, rate limit 5/хв
    G->>A: REST, Authorization, traceparent
    A->>A: Повторна валідація JWT, Bean Validation, SiteAccessGuard
    A->>DB: BEGIN, qr_session за SHA-256, ST_Covers, INSERT work_session і outbox, COMMIT
    A->>R: HSET att:session:active:USER_ID (після commit)
    A-->>P: 201 Created, Location, WorkSession
    A--)K: OutboxRelay: CheckedIn (attendance.events, acks=all)
```

1. **PWA Client** сканує QR-код, отримує точку з Web Geolocation API (`enableHighAccuracy: true`) і надсилає `POST /api/v1/work-sessions` з тілом `CheckInRequest` (≈ 200 байт) та заголовком `Authorization: Bearer`. Токен зберігається в пам'яті застосунку, а не в `localStorage`.
2. **Ingress Controller** термінує TLS 1.3, додає HSTS, відхиляє тіло > 64 KiB (`proxy-body-size`) з 413, обмежує 20 одночасних з'єднань з однієї IP-адреси та генерує `X-Request-ID`.
3. **API Gateway** перевіряє підпис JWT за кешованим JWKS (10 хв), `iss`, `aud = bricklayers-api`, `exp`, допустимий алгоритм лише RS256; перевіряє роль WORKER для маршруту; застосовує лічильник Redis `request_rate_limiter` (5 спроб/хв для check-in); проставляє `traceparent`. Перевищення ліміту — 429 з `Retry-After`.
4. **attendance-service**: `SecurityFilterChain` повторно валідує токен (zero trust); `RequestValidator` відхиляє невідомі поля та значення поза діапазонами (400); `SiteAccessGuard` перевіряє незаблокованість користувача та згоду на обробку геоданих.
5. `CheckInUseCase` в одній транзакції PostgreSQL шукає QR-сесію за `token_hash = SHA-256(qrToken)` параметризованим запитом, перевіряє призначення на об'єкт QR-сесії, виконує `ST_Covers(geofence, ST_Buffer(point, accuracyM))`, вставляє `work_session` і запис `outbox`. Порушення часткового унікального індексу активної сесії → 409 `ACTIVE_SESSION_EXISTS`; транзакція відкочується повністю.
6. Після commit сесія записується в Redis з TTL до автозакриття; відповідь 201 з `Location: /api/v1/work-sessions/{id}`.
7. `OutboxRelay` публікує `CheckedIn` у `attendance.events` з ключем партиції `sessionId`; notification-service надсилає push прорабу.

#### DF-02. Створення заявки та перегляд списку (API-REQ-08, API-REQ-03)

1. PWA Client генерує `Idempotency-Key` (UUIDv4) один раз для форми заявки і зберігає його до отримання відповіді; тіло `MaterialRequestCreate` зі 100 позицій займає ≈ 15 KiB, що менше ліміту 64 KiB.
2. Ingress Controller і API Gateway виконують кроки 2–3 DF-01 з лімітом 20 запитів/с і роллю FOREMAN.
3. order-service перевіряє, що `siteId` з тіла належить призначенням прораба (403 `SITE_ACCESS_DENIED`); у транзакції вставляє `idempotency_record (key, user_id, request_hash, status = IN_PROGRESS)`. Повтор із тим самим ключем і хешем тіла повертає збережену відповідь 200 з `Idempotent-Replayed: true`; з іншим хешем — 422 `IDEMPOTENCY_KEY_REUSED`; під час виконання першого — 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS`.
4. Заявка, позиції та подія `MaterialRequestCreated` фіксуються в одній транзакції; відповідь 201 з `Location` і `ETag: "1"`.
5. Список заявок об'єкта: `GET /api/v1/sites/{siteId}/material-requests?limit=20`. Сервіс виконує keyset-запит `WHERE site_id = :siteId AND (created_at, id) < (:c_created_at, :c_id) ORDER BY created_at DESC, id DESC LIMIT :limit + 1` по індексу `(site_id, created_at DESC, id DESC)`. `nextCursor` містить `created_at`, `id`, `siteId` і підпис HMAC-SHA256; курсор іншого об'єкта або змінений курсор відхиляється з 400. Значення `limit` > 50 відхиляється з 400, а не обрізається мовчки.

#### DF-03. Завантаження зображень запису прогресу (API-REQ-13)

```mermaid
sequenceDiagram
    autonumber
    participant P as PWA Client
    participant G as API Gateway
    participant RS as report-service
    participant S as Object Storage (MinIO)
    P->>G: POST /api/v1/progress-media/upload-urls (JSON: тип, розмір, SHA-256 до 10 файлів)
    G->>RS: REST, Bearer JWT
    RS->>RS: Роль, siteId ∈ призначення, contentLength ≤ 10 МБ, MIME з переліку
    RS-->>P: 201, uploads[]: presigned PUT, TTL 5 хв
    P->>S: PUT presigned URL (Content-Type, Content-Length, x-amz-checksum-sha256)
    S->>S: Перевірка підпису, розміру, контрольної суми
    S-->>P: 200 OK
    S--)RS: Bucket notification (s3:ObjectCreated)
    RS->>RS: Перевірка сигнатури файлу (magic bytes), видалення EXIF GPS
```

1. PWA Client стискає зображення до ≤ 10 МБ, обчислює SHA-256 і надсилає метадані до 10 файлів у JSON. Бінарний вміст через API Gateway не передається, тому ліміт 64 KiB залишається чинним для всіх маршрутів API, а multipart-запити до API відсутні.
2. report-service перевіряє роль FOREMAN і призначення на `siteId`, `contentType` з переліку `image/jpeg`, `image/png`, `image/webp`, `contentLength` ≤ 10 485 760; резервує записи `progress_media` зі статусом `PENDING_UPLOAD` і генерує presigned URL методу `PUT` з TTL 5 хв, у підпис якого включено `Content-Type`, `Content-Length` і `x-amz-checksum-sha256`.
3. PWA Client завантажує файли безпосередньо в Object Storage. CORS-політика бакета дозволяє лише метод `PUT` з origin PWA-клієнта і заголовки з підпису; невідповідність розміру чи контрольної суми відхиляється Object Storage з 403 / 400.
4. Сповіщення бакета `s3:ObjectCreated` надходить у report-service; сервіс перевіряє сигнатуру файлу (magic bytes), видаляє EXIF-метадані з координатами (мінімізація геоданих, [SRS-NFR-PRIV-01](./srs.md#srs-nfr-priv-01)) і переводить запис у `STORED`. Під час публікації запису прогресу зображення отримують `entry_id` і `position` (статус `LINKED`); зображення, не прив'язані протягом 24 год, видаляються разом з об'єктами MinIO плановим завданням.
5. URL завантаження не логується (маскування в логері, [SRS-NFR-PRIV-05](./srs.md#srs-nfr-priv-05)); для перегляду видаються окремі presigned URL методу `GET` з TTL 10 хв.

### 2.5.7. Мережеві інваріанти

| Інваріант | Значення | Точка контролю |
| --- | --- | --- |
| Max Body Size, JSON | 64 KiB | Ingress Controller `proxy-body-size`; фільтр `RequestSize` API Gateway; Jackson `StreamReadConstraints` (вкладеність ≤ 50, рядок ≤ 100 000 символів) |
| Max Body Size, файли | 10 МБ на файл, ≤ 10 файлів | Підпис presigned URL (`Content-Length`), report-service |
| Пагінація | Курсорна, `limit` 1..50, за замовчуванням 20; курсор підписано HMAC-SHA256 | order-service; операції-списки без `limit` відсутні |
| CORS | API — лише same-origin (dev: `http://localhost:5173`); Object Storage — `PUT` з origin PWA-клієнта | API Gateway `globalcors`; CORS-політика бакета MinIO |
| Rate limiting | 20 запитів/с на користувача (burst 40); check-in 5/хв; LLM-оцінка 10/хв; 20 одночасних з'єднань з IP | API Gateway (Redis token bucket); Ingress Controller `limit-connections` |
| IDOR / BOLA | Чужий ресурс → 404; `userId` ніколи не приймається від клієнта; запити до БД обмежено `site_id` / `user_id` / `supplier_id` | `SiteAccessGuard`, умови `WHERE` репозиторіїв |
| Конфіденційні дані в URL | Токени, `qrToken`, координати передаються лише в тілі або заголовках; у query — лише `limit`, `cursor`, `status` | Контракт; маскування логів Ingress Controller |
| Транспорт | TLS 1.3 (мінімум 1.2), HSTS `max-age=31536000` | Ingress Controller |

<a id="use-cases"></a>

## 2.6. Моделювання користувацького досвіду та транзакційних сценаріїв (Use Cases)

### 2.6.1. Діаграма прецедентів

Діаграму побудовано в CASE-інструменті StarUML за нотацією UML 2.5 (модель — [use-case-model.mdj](./uml/use-case-model.mdj)). Межа системи (Subject) — «Bricklayers»; первинні актори розміщено ліворуч, вторинні — праворуч; асоціації спрямовано від ініціатора взаємодії.

![Діаграма прецедентів системи Bricklayers](./img/use-case-diagram.png)

#### Актори

| Актор | Тип | Розміщення | Роль у системі |
| --- | --- | --- | --- |
| Користувач | Первинний, абстрактний | Ліворуч | Узагальнення п'яти ролей; асоціація з прецедентом «Увійти в систему» |
| Будівельник | Первинний | Ліворуч | Спеціалізація актора «Користувач» (роль WORKER) |
| Прораб | Первинний | Ліворуч | Спеціалізація актора «Користувач» (роль FOREMAN) |
| Замовник | Первинний | Ліворуч | Спеціалізація актора «Користувач» (роль CUSTOMER) |
| Постачальник | Первинний | Ліворуч | Спеціалізація актора «Користувач» (роль SUPPLIER) |
| Суперадміністратор | Первинний | Ліворуч | Спеціалізація актора «Користувач» (роль SUPERADMIN) |
| Google Gemini API | Вторинний | Праворуч | Консультативна LLM-оцінка дефекту |
| Web Push Service | Вторинний | Праворуч | Доставка push-сповіщень (FCM, Mozilla Autopush) |
| SMTP Relay | Вторинний | Праворуч | Листи-запрошення і скидання пароля |

Identity Provider (Keycloak) не є актором: це контейнер усередині межі системи ([C4 Level 2](#diagram-level2)).

#### Прецеденти та зв'язки

| Прецедент | Актори (асоціація) | Зв'язки з іншими прецедентами |
| --- | --- | --- |
| Увійти в систему | Користувач | — |
| Надати згоду на обробку геоданих | Будівельник | «extend» → Відкрити робочу сесію (точка розширення «Згода відсутня») |
| **UC-01. Відкрити робочу сесію** | Будівельник | «include» → Перевірити токен QR-сесії; «include» → Перевірити належність точки геозоні; «include» → Надіслати push-сповіщення |
| Закрити робочу сесію | Будівельник | — |
| Передати геокоординати | Будівельник | — |
| Зареєструвати дефект | Будівельник, Прораб | «extend» ← Отримати LLM-оцінку дефекту (Gemini API доступний); «extend» ← Відкласти LLM-оцінку (Circuit Breaker відкритий) |
| Створити QR-сесію | Прораб | — |
| Створити заявку на матеріали | Прораб | — |
| Прийняти поставку | Прораб | «extend» ← Зафіксувати розбіжність кількості (факт ≠ заявлено) |
| Опублікувати запис прогресу | Прораб | «include» → Завантажити зображення |
| Переглянути позиції на карті | Прораб, Замовник | — |
| Переглянути стрічку прогресу | Замовник | — |
| **UC-02. Ухвалити рішення щодо заявки** | Замовник | Узагальнення: Погодити заявку, Відхилити заявку; «extend» ← Перечитати заявку після конфлікту версії (412); «include» → Надіслати push-сповіщення |
| **UC-03. Підтвердити замовлення та ціни** | Постачальник | «extend» ← Ініціювати повторне погодження (відхилення ціни > допуску); «include» → Надіслати push-сповіщення |
| Заблокувати акаунт | Суперадміністратор | — |
| Керувати об'єктами та геозонами | Суперадміністратор | — |
| Запросити користувача | Суперадміністратор; SMTP Relay | — |
| Перевірити токен QR-сесії, Перевірити належність точки геозоні, Завантажити зображення | — (включені прецеденти) | — |
| Отримати LLM-оцінку дефекту | Google Gemini API | — |
| Надіслати push-сповіщення | Web Push Service | — |

Прецеденти названо дієсловами в інфінітиві. «include» позначає обов'язкову поведінку, винесену в окремий прецедент для повторного використання; «extend» — умовну поведінку, що виконується лише в точці розширення за вказаної умови. Специфікації наведено для трьох прецедентів з найсуворішими транзакційними вимогами.

<a id="uc-01"></a>

### 2.6.2. UC-01. Відкрити робочу сесію (check-in з геоверифікацією)

| Атрибут | Значення |
| --- | --- |
| ID та назва | UC-01. Відкрити робочу сесію |
| Первинний актор | Будівельник (роль WORKER) |
| Вторинні актори | Web Push Service (сповіщення прораба) |
| Короткий опис | Фіксація початку робочого часу лише за фізичної присутності працівника на об'єкті: чинний QR-код прораба і координати пристрою в межах геозони. Замінює паперовий табель і усуває фіктивні відмітки ([SRS-FUN-07](./srs.md#srs-fun-07), [SRS-FUN-08](./srs.md#srs-fun-08)) |
| Тригер | Працівник прибув на об'єкт і сканує QR-код на пристрої прораба |
| Операція API | `checkIn` — `POST /api/v1/work-sessions` ([API-REQ-04](#api-topology)) |
| Алгоритм | [Алгоритм 1 (2.6.7)](#algorithm-checkin) |

#### Preconditions

| ID | Тип | Передумова |
| --- | --- | --- |
| PRE-01-P1 | Продуктова | Користувач автентифікований у PWA, роль WORKER; access-токен чинний (≤ 15 хв від видачі) |
| PRE-01-P2 | Продуктова | Акаунт не заблоковано: `user_status_projection.status = 'ACTIVE'` або запис відсутній |
| PRE-01-P3 | Продуктова | Користувач має активне призначення на об'єкт: `assignment_projection.active = true` |
| PRE-01-P4 | Продуктова | Згода на обробку геоданих чинної версії політики надана: `geo_consent (user_id, policy_version = V_pol, revoked_at IS NULL)` |
| PRE-01-P5 | Продуктова | У користувача немає активної робочої сесії |
| PRE-01-P6 | Продуктова | Прораб створив QR-сесію для об'єкта, QR-код відображено на його пристрої, `now < qr_session.expires_at` |
| PRE-01-P7 | Продуктова | Об'єкт має статус `ACTIVE` і чинну геозону в `site_projection` |
| PRE-01-P8 | Продуктова | На пристрої відкрито екран «Check-in»; браузер надав дозвіл Geolocation і доступ до камери |
| PRE-01-I1 | Інфраструктурна | attendance-service: readiness probe `UP` (з'єднання з PostgreSQL, міграції Flyway застосовано, включно з частковим унікальним індексом `uq_work_session_active`) |
| PRE-01-I2 | Інфраструктурна | Проєкції актуальні: consumer lag топіків `site.events`, `identity.events` ≤ 30 с |
| PRE-01-I3 | Інфраструктурна | Ліміт check-in не вичерпано: < 5 спроб користувача за останні 60 с (token bucket у Redis) |
| PRE-01-I4 | Інфраструктурна | JWKS Keycloak закешовано в API Gateway і attendance-service; `kid` токена присутній у наборі ключів |
| PRE-01-I5 | Інфраструктурна | Годинник сервера синхронізовано NTP (розбіжність ≤ 1 с), оскільки сервер відхиляє координати, старші 300 с |

#### Main Success Scenario (Happy Path)

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | Сканує QR-код камерою пристрою | PWA декодує токен (43 символи base64url) і викликає `navigator.geolocation.getCurrentPosition({enableHighAccuracy: true, timeout: 15000, maximumAge: 0})` |
| 2 | Підтверджує check-in | PWA надсилає `POST /api/v1/work-sessions` з тілом `{qrToken, location: {latitude, longitude, accuracyM, recordedAt}}` і заголовком `Authorization: Bearer`. Ingress Controller: TLS 1.3, тіло ≤ 64 KiB. API Gateway: перевірка підпису RS256, `iss`, `aud`, `exp`; роль WORKER; лічильник check-in у Redis (5/хв) |
| 3 | — | attendance-service: `SecurityFilterChain` повторно валідує JWT; Bean Validation перевіряє діапазони WGS 84, `accuracyM` ≤ 50, `abs(now − recordedAt)` ≤ 300 с |
| 4 | — | `CheckInUseCase` відкриває транзакцію; `SELECT id, site_id, expires_at, revoked_at FROM qr_session WHERE token_hash = :sha256` (SHA-256 токена, параметризований запит); перевіряє `revoked_at IS NULL` і `now < expires_at` |
| 5 | — | Перевіряє `user_status_projection` (не `BLOCKED`), `geo_consent` чинної версії, `assignment_projection (site_id, user_id).active = true`, `site_projection.site_status = 'ACTIVE'` |
| 6 | — | Виконує `SELECT ST_Covers(boundary, ST_Buffer(ST_MakePoint(:lon, :lat)::geography, :accuracy)) FROM site_projection WHERE site_id = :siteId` → `true` |
| 7 | — | `INSERT INTO work_session (id, user_id, site_id, qr_session_id, geofence_id, status, check_in_at, check_in_point, check_in_accuracy_m, version) VALUES (uuidv7, :sub, …, 'ACTIVE', now(), …, 0)`; `INSERT INTO outbox (aggregate_id, event_type, payload) VALUES (:sessionId, 'CheckedIn', …)`; `COMMIT` |
| 8 | — | Після commit: `HSET att:session:active:{userId} sessionId siteId checkInAt` з `EXPIRE` 43 200 с; відповідь `201 Created`, `Location: /api/v1/work-sessions/{id}`, тіло `WorkSession` зі статусом `ACTIVE` |
| 9 | Бачить екран активної сесії з серверним часом початку | PWA зберігає `sessionId` у пам'яті, запускає `watchPosition` і пакетну відправку координат кожні 60 с (прецедент «Передати геокоординати») |
| 10 | — | `OutboxRelay` (інтервал 1 с) публікує `CheckedIn` у топік `attendance.events` (ключ — `sessionId`, `acks=all`) і встановлює `outbox.published_at`; notification-service перевіряє `processed_event`, надсилає Web Push прорабу (VAPID), записує `notification_delivery` |

#### Postconditions

| ID | Постумова |
| --- | --- |
| POST-01-1 | У `attendance_db.work_session` існує запис зі статусом `ACTIVE`, `check_in_at` = серверний час UTC, точкою `geography(Point,4326)` і точністю |
| POST-01-2 | Частковий унікальний індекс `uq_work_session_active` унеможливлює другу активну сесію користувача до check-out |
| POST-01-3 | Запис `outbox` з `event_type = 'CheckedIn'` опубліковано (`published_at IS NOT NULL`); подія в `attendance.events` |
| POST-01-4 | У Redis існує ключ `att:session:active:{userId}` з TTL до автозакриття через 12 год ([SRS-FUN-10](./srs.md#srs-fun-10)) |
| POST-01-5 | Прораб отримав push-сповіщення; запис `notification_delivery (event_id, subscription_id)` унікальний |
| POST-01-6 | QR-сесія не змінюється і залишається чинною для інших працівників до `expires_at` |
| POST-01-7 | Метрика `attendance_checkin_total{result="success"}` збільшена; траса запиту з `trace_id` збережена в Jaeger |

#### Alternative Flows

##### AF-01A. Точка поза геозоною

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 6 |
| Умова-тригер | `ST_Covers(...) = false`: коло точності не покривається полігоном геозони |
| Повернення на крок | 1 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 422 `OUTSIDE_GEOFENCE` з `detail`, що містить точність; метрика `attendance_checkin_total{result="outside_geofence"}` |
| 2 | Бачить повідомлення «Координати поза межами об'єкта (точність 38 м). Перейдіть на територію об'єкта або на відкрите місце і повторіть» | PWA зберігає токен QR у пам'яті до `expires_at` і пропонує повторну спробу |
| 3 | Переходить на територію об'єкта й натискає «Повторити» | Перехід до кроку 1 основного сценарію; ліміт 5 спроб/хв діє |

##### AF-01B. QR-токен прострочено

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 4 |
| Умова-тригер | `now ≥ qr_session.expires_at` |
| Повернення на крок | 1 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 422 `QR_TOKEN_EXPIRED` |
| 2 | Бачить повідомлення «QR-код прострочено. Попросіть прораба показати новий код» | PWA очищає збережений токен |
| 3 | Прораб створює нову QR-сесію (прецедент «Створити QR-сесію»); будівельник сканує новий код | Перехід до кроку 1 основного сценарію |

##### AF-01C. Відсутня згода на обробку геоданих (точка розширення «Згода відсутня»)

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 5 |
| Умова-тригер | Немає запису `geo_consent` чинної версії політики або `revoked_at IS NOT NULL` |
| Повернення на крок | 2 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 403 `GEO_CONSENT_REQUIRED` |
| 2 | Читає текст політики обробки геоданих (версія `V_pol`) і надає згоду | PWA надсилає `POST /api/v1/me/geo-consents {policyVersion}`; сервіс виконує `INSERT INTO geo_consent … ON CONFLICT (user_id, policy_version) DO NOTHING`, відповідь 201 (або 200 для наявної згоди) |
| 3 | — | PWA повторно надсилає check-in з тим самим токеном: перехід до кроку 2 основного сценарію |

##### AF-01D. Активна сесія вже існує

| Атрибут | Значення |
| --- | --- |
| Тип | 1 — вибір користувача після відмови сервера |
| Старт із кроку | 7 |
| Умова-тригер | `INSERT` порушує `uq_work_session_active` (відкрита сесія на іншому пристрої або попередня зміна не закрита) |
| Повернення на крок | 2 або завершення сценарію |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `DataIntegrityViolationException` → `ActiveSessionExistsException`; `ROLLBACK`; відповідь 409 `ACTIVE_SESSION_EXISTS` |
| 2 | — | PWA виконує `GET /api/v1/me/work-sessions/active` і показує об'єкт та час початку наявної сесії |
| 3a | Обирає «Продовжити наявну сесію» (той самий об'єкт) | Сценарій завершується; мета досягнута наявною сесією |
| 3b | Обирає «Закрити попередню і відкрити нову» | Виконується прецедент «Закрити робочу сесію» (`POST …/check-out`), далі перехід до кроку 2 основного сценарію |

#### Exception Flows

##### EF-01A. Обрив з'єднання після відправки запиту

| Атрибут | Значення |
| --- | --- |
| Назва збою | Відповідь на check-in не отримано: стан сесії невідомий клієнту |
| Умова тригеру | Втрата мобільної мережі після кроку 2, тайм-аут клієнта 15 с, або відповідь 502 / 504 API Gateway через перезапуск репліки attendance-service під час транзакції |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Індикатор «Немає відповіді від сервера. Перевіряємо стан сесії…»; кнопка check-in заблокована | Транзакція атомарна: або виконано `COMMIT` з усіма записами (сесія + outbox), або PostgreSQL відкотив транзакцію при розриві з'єднання; часткового стану немає |
| 2 | — | Після відновлення мережі PWA не повторює `POST` наосліп, а виконує `GET /api/v1/me/work-sessions/active` |
| 3 | Якщо сесію знайдено — показується екран активної сесії | 200: сесія створена в кроці 7; PWA продовжує з кроку 9 |
| 4 | Якщо сесію не знайдено і QR-токен чинний — повідомлення «Check-in не зафіксовано, повторюємо» | 404: PWA повторює `POST` один раз; повторне створення дубліката неможливе завдяки `uq_work_session_active` (409 обробляється як AF-01D) |
| 5 | Якщо QR-токен прострочився під час збою — повідомлення «Попросіть прораба показати новий QR-код» | Перехід до AF-01B |

##### EF-01B. Недоступність PostgreSQL

| Атрибут | Значення |
| --- | --- |
| Назва збою | Відмова або перевантаження `attendance_db` |
| Умова тригеру | HikariCP не видає з'єднання за 2 с (`connectionTimeout`) або запит перевищує `statement_timeout` 3 с |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Повідомлення «Сервіс обліку тимчасово недоступний. Повтор через 5 с» з таймером | Транзакція відкочена; записи `work_session`, `outbox`, ключ Redis не створюються; відповідь 503 `SERVICE_UNAVAILABLE`, `Retry-After: 5`; подія безпеки не формується, метрика `db_unavailable_total`, алерт при > 1 % відповідей 5xx за 5 хв |
| 2 | Автоматичні повтори через 5, 10 і 20 с з тим самим QR-токеном | Кожен повтор — нова транзакція; після 3 невдалих перевірок readiness probe под виводиться з балансування Service, запити обробляють інші репліки |
| 3 | Після третьої невдачі: «Check-in не виконано. Час прибуття зафіксує прораб вручну» | Прораб вносить ручну корекцію (`attendance_correction`) після відновлення; дія записується в `audit_log` ([SRS-FUN-05](./srs.md#srs-fun-05)) |

##### EF-01C. Неможливо отримати координати пристрою

| Атрибут | Значення |
| --- | --- |
| Назва збою | Відмова підсистеми геолокації пристрою |
| Умова тригеру | `getCurrentPosition` завершився `TIMEOUT` (15 с) або `PERMISSION_DENIED`; GNSS недоступний у приміщенні |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Повідомлення «Не вдалося визначити місцезнаходження. Увімкніть геолокацію або вийдіть на відкрите місце» з інструкцією для браузера | Запит до сервера не надсилається; стан БД не змінюється; PWA реєструє клієнтську метрику `geolocation_error{code}` і надсилає її з наступним успішним запитом |
| 2 | Повторна спроба після зміни налаштувань | Перехід до кроку 1 основного сценарію |
| 3 | Якщо дозвіл відкликано остаточно — повідомлення про необхідність ручної фіксації прорабом | Check-in без координат не допускається ([SRS-FUN-07](./srs.md#srs-fun-07)); ручна корекція з записом в `audit_log` |

<a id="uc-02"></a>

### 2.6.3. UC-02. Ухвалити рішення щодо заявки на матеріали

| Атрибут | Значення |
| --- | --- |
| ID та назва | UC-02. Ухвалити рішення щодо заявки (спеціалізації: «Погодити заявку», «Відхилити заявку») |
| Первинний актор | Замовник (роль CUSTOMER) |
| Вторинні актори | Web Push Service (сповіщення прораба і постачальника) |
| Короткий опис | Замовник контролює витрати: жодне замовлення постачальнику не формується без його погодження; погодження запускає Saga постачання ([SRS-FUN-17](./srs.md#srs-fun-17), [SRS-FUN-18](./srs.md#srs-fun-18)) |
| Тригер | Push-сповіщення «Нова заявка на погодження» або «Заявка потребує повторного погодження» |
| Операції API | `getMaterialRequest` ([API-REQ-09](#api-topology)), `decideMaterialRequest` ([API-REQ-10](#api-topology)) |

#### Preconditions

| ID | Тип | Передумова |
| --- | --- | --- |
| PRE-02-P1 | Продуктова | Користувач автентифікований, роль CUSTOMER, призначений замовником об'єкта заявки |
| PRE-02-P2 | Продуктова | Заявка має статус `CREATED` або `REAPPROVAL_REQUIRED`; містить 1–100 позицій з ціною і кількістю |
| PRE-02-P3 | Продуктова | Для `REAPPROVAL_REQUIRED` наявні снапшоти цін останнього замовлення (`price_snapshot`) з відхиленнями |
| PRE-02-P4 | Продуктова | Відкрито картку заявки; клієнт має `ETag` поточної версії `"N"` |
| PRE-02-I1 | Інфраструктурна | order-service: readiness probe `UP`; таблиці `material_request`, `saga_instance`, `supplier_order`, `outbox` доступні для запису |
| PRE-02-I2 | Інфраструктурна | `SagaTimeoutJob` активний на одній репліці (запис `shedlock` оновлюється не рідше ніж раз на 60 с) |
| PRE-02-I3 | Інфраструктурна | Проєкція призначень order-service актуальна (consumer lag `identity.events` ≤ 30 с) |

#### Main Success Scenario (Happy Path, спеціалізація «Погодити заявку»)

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | Відкриває заявку зі сповіщення | `GET /api/v1/material-requests/{id}`; order-service: `SELECT … FROM material_request WHERE id = :id AND site_id IN (:assignedSites)` з позиціями; відповідь 200, `ETag: "N"`; для `REAPPROVAL_REQUIRED` — поля `items[].deviationPct`, `withinTolerance`, `priceTolerancePct` |
| 2 | Переглядає позиції, суму і допуск ціни; обирає «Погодити», за потреби додає коментар | PWA формує тіло `{decision: "APPROVE", comment}` |
| 3 | Підтверджує рішення | `POST /api/v1/material-requests/{id}/decision` з `If-Match: "N"`; API Gateway: JWT, роль CUSTOMER, 20 запитів/с |
| 4 | — | order-service: `SiteAccessGuard` перевіряє `site_id` ∈ об'єкти замовника; Bean Validation перевіряє `oneOf` |
| 5 | — | `BEGIN`; `SELECT … FROM material_request WHERE id = :id FOR UPDATE`; перевіряє `version = N` і `status ∈ {CREATED, REAPPROVAL_REQUIRED}` |
| 6 | — | `UPDATE material_request SET status = 'APPROVED', decided_by = :sub, decided_at = now(), decision_comment = :comment, version = version + 1`; `INSERT INTO request_status_history`; для `CREATED` — `INSERT INTO saga_instance (request_id, current_step = 'AWAIT_SUPPLIER', status = 'RUNNING', step_attempt = 0, step_deadline_at = now() + 72 год)`, для `REAPPROVAL_REQUIRED` — оновлення наявного екземпляра з `AWAIT_REAPPROVAL` на `AWAIT_SUPPLIER` |
| 7 | — | `INSERT INTO supplier_order (request_id, attempt = max + 1, status = 'PENDING', sent_at = now())`; `UPDATE material_request SET status = 'SENT_TO_SUPPLIER', version = version + 1`; `INSERT INTO outbox` подій `MaterialRequestApproved`, `SupplierOrderRequested`; `COMMIT` |
| 8 | Бачить статус «Надіслано постачальнику» | Відповідь 200, `ETag: "N+2"`, тіло `MaterialRequest` з `activeSupplierOrderId` |
| 9 | — | `OutboxRelay` публікує події в `order.events`; notification-service надсилає push постачальнику і прорабу |

#### Postconditions

| ID | Постумова |
| --- | --- |
| POST-02-1 | `material_request.status = 'SENT_TO_SUPPLIER'`, `version` збільшено на 2, `decided_by`, `decided_at` заповнено |
| POST-02-2 | Існує `saga_instance` зі статусом `RUNNING`, кроком `AWAIT_SUPPLIER` і дедлайном `now + 72 год` |
| POST-02-3 | Існує рівно одне `supplier_order` зі статусом `PENDING` для заявки (частковий унікальний індекс) |
| POST-02-4 | `request_status_history` містить переходи `→ APPROVED` і `→ SENT_TO_SUPPLIER` з автором і часом |
| POST-02-5 | Події `MaterialRequestApproved`, `SupplierOrderRequested` опубліковано; постачальник і прораб отримали push |

#### Alternative Flows

##### AF-02A. Відхилення заявки (спеціалізація «Відхилити заявку»)

| Атрибут | Значення |
| --- | --- |
| Тип | 1 — бізнес-вибір користувача |
| Старт із кроку | 2 |
| Умова-тригер | Замовник обирає «Відхилити» |
| Повернення на крок | 8 (відображення результату) |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | Вводить обов'язковий коментар (1–1000 символів) і підтверджує | `POST …/decision {decision: "REJECT", comment}` з `If-Match: "N"` |
| 2 | — | Кроки 4–5 основного сценарію; `UPDATE material_request SET status = 'REJECTED'` (з `CREATED`) або `'CANCELLED'` (з `REAPPROVAL_REQUIRED`), `decision_comment = :comment`; для `REAPPROVAL_REQUIRED` — `saga_instance.status = 'COMPENSATED'`, `current_step = 'DONE'`; `INSERT outbox ('MaterialRequestRejected' / 'MaterialRequestCancelled')`; `COMMIT` |
| 3 | Бачить статус «Відхилено» | Відповідь 200; прораб отримує push з коментарем; перехід до кроку 8 |

##### AF-02B. Конфлікт версії заявки

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 5 |
| Умова-тригер | `version ≠ N`: заявку змінено після читання (інший замовник ухвалив рішення або Saga перевела заявку в інший стан) |
| Повернення на крок | 1 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 412 `VERSION_CONFLICT` |
| 2 | Бачить повідомлення «Заявку змінено. Перегляньте актуальну версію» | PWA автоматично виконує крок 1 основного сценарію і показує різницю статусів |
| 3 | Ухвалює рішення щодо актуальної версії | Перехід до кроку 2 основного сценарію |

##### AF-02C. Заявка вже не потребує рішення

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 5 |
| Умова-тригер | `version = N`, але `status ∉ {CREATED, REAPPROVAL_REQUIRED}` (заявку скасовано тайм-аутом Saga між читанням і рішенням за умови застарілого `ETag` з кешу) |
| Повернення на крок | 8 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 409 `INVALID_STATE_TRANSITION` |
| 2 | Бачить поточний статус заявки і причину («Скасовано: тайм-аут повторного погодження») | PWA перечитує заявку; перехід до кроку 8 з поточним станом |

#### Exception Flows

##### EF-02A. Відмова order-service після commit, до відповіді клієнту

| Атрибут | Значення |
| --- | --- |
| Назва збою | Рішення збережено, але відповідь не доставлена |
| Умова тригеру | Репліка order-service завершилася (OOM, перезапуск вузла) після `COMMIT` кроку 7; API Gateway повертає 502 |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Повідомлення «Не вдалося підтвердити результат. Перевіряємо стан заявки…» | Транзакція зафіксована; записи `outbox` залишаються з `published_at IS NULL` |
| 2 | — | PWA виконує `GET …/{id}`: статус `SENT_TO_SUPPLIER` і `ETag "N+2"` підтверджують рішення; повторний `POST` з `If-Match: "N"` неможливий (412), тому подвійне погодження виключено |
| 3 | Відображається актуальний статус | `OutboxRelay` іншої репліки публікує події протягом 1 с; Saga продовжується без втрат |

##### EF-02B. Недоступність Apache Kafka

| Атрибут | Значення |
| --- | --- |
| Назва збою | Події Saga не публікуються |
| Умова тригеру | Менше двох брокерів у ISR (`NotEnoughReplicasException`) або повна недоступність кластера Kafka |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Замовник бачить статус «Надіслано постачальнику»; постачальник не отримує push | Рішення зафіксовано в PostgreSQL незалежно від Kafka (Transactional Outbox); `OutboxRelay` повторює публікацію щосекунди |
| 2 | — | Алерт, якщо найстаріший неопублікований запис `outbox` старший 60 с; метрика `outbox_lag_seconds` |
| 3 | Після відновлення постачальник отримує сповіщення | Події публікуються в порядку `created_at` з ключем `requestId`. `SagaTimeoutJob` не залежить від Kafka: дедлайн кроку відраховується від `step_deadline_at`, нагадування записуються в той самий `outbox` і доставляються після відновлення ([алгоритм 2.6.8.2](#algorithm-saga)) |

<a id="uc-03"></a>

### 2.6.4. UC-03. Підтвердити замовлення та ціни

| Атрибут | Значення |
| --- | --- |
| ID та назва | UC-03. Підтвердити замовлення та ціни |
| Первинний актор | Постачальник (роль SUPPLIER) |
| Вторинні актори | Web Push Service (сповіщення замовника і прораба) |
| Короткий опис | Фіксація фактичних цін постачальника як незмінного снапшота; автоматичний захист бюджету замовника: перевищення допуску скасовує замовлення компенсуючою транзакцією і повертає заявку на повторне погодження ([SRS-FUN-19](./srs.md#srs-fun-19), [SRS-FUN-20](./srs.md#srs-fun-20)) |
| Тригер | Push-сповіщення «Нове замовлення» (подія `SupplierOrderRequested`) |
| Операція API | `confirmSupplierOrder` — `POST /api/v1/supplier-orders/{orderId}/confirmation` ([API-REQ-11](#api-topology)) |
| Алгоритм | [Алгоритм 2 (2.6.8)](#algorithm-saga) |

#### Preconditions

| ID | Тип | Передумова |
| --- | --- | --- |
| PRE-03-P1 | Продуктова | Користувач автентифікований, роль SUPPLIER; `material_request.supplier_id = sub` |
| PRE-03-P2 | Продуктова | Заявка має статус `SENT_TO_SUPPLIER`; замовлення — `PENDING`; крок Saga `AWAIT_SUPPLIER`, `now < step_deadline_at` |
| PRE-03-P3 | Продуктова | Відкрито картку замовлення з переліком позицій і запитуваними цінами (`getMaterialRequest`) |
| PRE-03-I1 | Інфраструктурна | order-service `UP`; таблиці `supplier_order`, `price_snapshot`, `saga_instance`, `outbox` доступні для запису |
| PRE-03-I2 | Інфраструктурна | Частковий унікальний індекс `supplier_order (request_id) WHERE status = 'PENDING'` існує |
| PRE-03-I3 | Інфраструктурна | `SagaTimeoutJob` активний (ShedLock), щоб тайм-аут кроку не залежав від дій постачальника |

#### Main Success Scenario (Happy Path)

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | Відкриває замовлення зі сповіщення | `GET /api/v1/material-requests/{requestId}` з перевіркою `supplier_id = sub`; відповідь 200 з позиціями і `activeSupplierOrderId` |
| 2 | Вводить підтверджену ціну кожної позиції | PWA перевіряє формат `Money` і повноту набору позицій |
| 3 | Підтверджує замовлення | `POST /api/v1/supplier-orders/{orderId}/confirmation` з `{items: [{requestItemId, unitPrice}]}`; API Gateway: JWT, роль SUPPLIER |
| 4 | — | `BEGIN`; `SELECT … FROM supplier_order WHERE id = :orderId FOR UPDATE`; `SELECT … FROM material_request WHERE id = :requestId FOR UPDATE`; перевірка `supplier_id = sub`, `supplier_order.status = 'PENDING'`, `material_request.status = 'SENT_TO_SUPPLIER'` |
| 5 | — | Перевірка збігу множин `requestItemId` і позицій заявки |
| 6 | — | Для кожної позиції `i`: `Δ[i] := min(round(abs(p_conf − p_req) / p_req × 100, 2), Δ_max)`; `INSERT INTO price_snapshot (supplier_order_id, request_item_id, unit_price_confirmed, deviation_pct, captured_at)` |
| 7 | — | Усі `Δ[i] ≤ price_tolerance_pct`: `UPDATE supplier_order SET status = 'CONFIRMED', confirmed_at = now()`; `UPDATE material_request SET status = 'CONFIRMED', version = version + 1`; `UPDATE saga_instance SET current_step = 'AWAIT_DELIVERY', step_deadline_at = NULL`; `INSERT INTO outbox ('SupplierOrderConfirmed')`; `COMMIT` |
| 8 | Бачить статус «Підтверджено» і таблицю відхилень | Відповідь 200 `SupplierOrderConfirmationResult` (`requestStatus = CONFIRMED`, `items[].deviationPct`, `withinTolerance = true`) |
| 9 | — | Подія публікується в `order.events`; прораб і замовник отримують push «Замовлення підтверджено» |

#### Postconditions

| ID | Постумова |
| --- | --- |
| POST-03-1 | `price_snapshot` містить незмінні ціни та відхилення кожної позиції на момент підтвердження |
| POST-03-2 | `supplier_order.status = 'CONFIRMED'`, `material_request.status = 'CONFIRMED'` |
| POST-03-3 | `saga_instance.current_step = 'AWAIT_DELIVERY'`; наступний крок — прецедент «Прийняти поставку» |
| POST-03-4 | Подію `SupplierOrderConfirmed` опубліковано; сповіщення доставлено |

#### Alternative Flows

##### AF-03A. Відхилення ціни перевищує допуск (точка розширення «Ініціювати повторне погодження»)

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — серверне бізнес-правило відхиляє результат |
| Старт із кроку | 7 |
| Умова-тригер | `∃ i: Δ[i] > price_tolerance_pct` (за замовчуванням 5 %) |
| Повернення на крок | 8 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | Компенсуюча транзакція в межах тієї самої транзакції БД: `UPDATE supplier_order SET status = 'CANCELLED', cancel_reason = 'PRICE_DEVIATION', cancelled_at = now()`; `UPDATE material_request SET status = 'REAPPROVAL_REQUIRED'`; `UPDATE saga_instance SET current_step = 'AWAIT_REAPPROVAL', step_deadline_at = now() + 72 год`; `INSERT outbox ('SupplierOrderCancelled', 'MaterialRequestReapprovalRequested')`; `COMMIT`. Снапшоти цін зберігаються |
| 2 | Бачить статус «Потребує повторного погодження замовником» і позиції з перевищенням | Відповідь 200 з `requestStatus = REAPPROVAL_REQUIRED`, `withinTolerance = false` для відповідних позицій; перехід до кроку 8 |
| 3 | — | Замовник отримує push; подальше рішення — UC-02 зі статусу `REAPPROVAL_REQUIRED` |

##### AF-03B. Невідповідність набору позицій

| Атрибут | Значення |
| --- | --- |
| Тип | 2 — помилка бізнес-валідації на сервері |
| Старт із кроку | 5 |
| Умова-тригер | Кількість або ідентифікатори `requestItemId` не збігаються з позиціями заявки (застарілий клієнт або ручне редагування запиту) |
| Повернення на крок | 2 |

| Крок | Дія Актора | Реакція та відповідь системи |
| --- | --- | --- |
| 1 | — | `ROLLBACK`; відповідь 422 `ITEMS_MISMATCH` з переліком відсутніх і зайвих позицій у `errors` |
| 2 | Бачить повідомлення «Перелік позицій змінився. Оновіть замовлення» | PWA перечитує заявку (крок 1); перехід до кроку 2 |

#### Exception Flows

##### EF-03A. Подвійне надсилання підтвердження (повтор після тайм-ауту клієнта)

| Атрибут | Значення |
| --- | --- |
| Назва збою | Два паралельні запити підтвердження одного замовлення |
| Умова тригеру | Клієнт повторив `POST` після тайм-ауту мережі, поки перший запит ще виконується |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Індикатор очікування; повторне натискання кнопки заблоковано | Перший запит утримує `FOR UPDATE` на `supplier_order`; другий чекає блокування (`lock_timeout` 2 с) |
| 2 | — | Після `COMMIT` першого запиту другий читає `status = 'CONFIRMED'` і отримує 409 `INVALID_STATE_TRANSITION`; при перевищенні `lock_timeout` — 503 з `Retry-After: 2`; дубліката снапшотів немає (PK `price_snapshot (supplier_order_id, request_item_id)`) |
| 3 | PWA на 409 перечитує заявку і показує результат першого запиту | Стан узгоджений; повторних подій немає |

##### EF-03B. Тайм-аут кроку Saga без відповіді постачальника

| Атрибут | Значення |
| --- | --- |
| Назва збою | Постачальник не підтвердив замовлення протягом 72 год |
| Умова тригеру | `now ≥ saga_instance.step_deadline_at` для кроку `AWAIT_SUPPLIER` |

| Крок | Дії для UI / Користувача | Технічні дії сервера та БД |
| --- | --- | --- |
| 1 | Постачальник отримує нагадування (до 3 разів) | `SagaTimeoutJob` (ShedLock, інтервал 60 с): `step_attempt := step_attempt + 1`, новий дедлайн, `INSERT outbox ('SupplierOrderReminder')` |
| 2 | Після третього нагадування замовник і прораб бачать «Скасовано: постачальник не відповів» | `step_attempt = 3`: `supplier_order.status = 'CANCELLED'`, `cancel_reason = 'TIMEOUT'`; `material_request.status = 'CANCELLED'`; `saga_instance.status = 'COMPENSATED'`; `INSERT outbox ('MaterialRequestCancelled')` в одній транзакції |
| 3 | Спроба постачальника підтвердити після скасування — повідомлення «Замовлення скасовано» | 409 `INVALID_STATE_TRANSITION`; прораб створює нову заявку (новий `Idempotency-Key`) |

### 2.6.5. Трасування прецедентів

| Прецедент | Вимоги SRS | Операції API | Таблиці | Алгоритм |
| --- | --- | --- | --- | --- |
| UC-01 | SRS-FUN-07, 08, 14; SRS-NFR-PERF-03, SEC-03 | API-REQ-01, 04, 05, 06 | `qr_session`, `work_session`, `geo_consent`, проєкції, `outbox` | Алгоритм 1 |
| UC-02 | SRS-FUN-17, 18, 20 | API-REQ-09, 10 | `material_request`, `saga_instance`, `supplier_order`, `request_status_history`, `outbox` | Скінченний автомат заявки |
| UC-03 | SRS-FUN-18, 19, 20 | API-REQ-09, 11 | `supplier_order`, `price_snapshot`, `saga_instance`, `outbox` | Алгоритм 2 |

<a id="algorithms"></a>

### 2.6.6. Алгоритми критичних вузлів: нотація

Блок-схеми відповідають ГОСТ 19.701-90 (ISO 5807:1985), чинному в Україні як ДСТУ ГОСТ 19.701:2013, і побудовані засобами Mermaid `graph TD`:

| Блок ДСТУ | Mermaid | Призначення |
| --- | --- | --- |
| Термінатор | `([…])` | Початок / кінець |
| Процес | `[…]` | Операція присвоювання `:=` |
| Рішення | `{…}` | Умова з `AND`, `OR`, `NOT` |
| Дані | `[/…/]` | Ввід / вивід |
| Визначений процес | `[[…]]` | Виклик підпрограми (транзакція, зовнішній API) |
| Підготовка (модифікація) | `{{…}}` | Заголовок циклу з параметром `i := 1, n` |

Правила запису: `:=` — присвоювання; `=`, `≠`, `<`, `≤`, `>`, `≥` — порівняння; `∈`, `∉` — належність множині; `NULL` — відсутність значення; індекси масивів — `X[i]`; `now` — поточний час UTC сервера.

<a id="algorithm-checkin"></a>

### 2.6.7. Алгоритм 1. Check-in з геопросторовою верифікацією

**Компонент:** `CheckInUseCase` ([C4 Level 3](#diagram-level3)). **Операція API:** `checkIn` ([openapi.yaml](./api/openapi.yaml)). **Вимоги:** [SRS-FUN-07](./srs.md#srs-fun-07), [SRS-FUN-08](./srs.md#srs-fun-08), [SRS-FUN-14](./srs.md#srs-fun-14), [SRS-NFR-SEC-03](./srs.md#srs-nfr-sec-03).

**Вхідні дані:** `u` — ідентифікатор користувача з JWT; `T` — токен QR-сесії; `lat`, `lon` — координати WGS 84; `a` — точність GPS, м; `t_dev` — час фіксації координат пристроєм.
**Константи:** `A_max := 50` м; `Δt_skew := 300` с; `K_max := 2` — ліміт повторів транзакції; `TTL_max := 43200` с (12 год); `V_pol` — чинна версія політики геоданих.
**Вихідні дані:** робоча сесія `W` (HTTP 201) або Problem з кодом помилки.

1. Ввід `u, T, lat, lon, a, t_dev`. `now := currentTimeUTC()`.
2. ЯКЩО `T = NULL OR lat ∉ [−90; 90] OR lon ∉ [−180; 180] OR a = NULL OR a < 0 OR a > A_max`, ТО вивід 400 `VALIDATION_FAILED`; кінець.
3. ЯКЩО `abs(now − t_dev) > Δt_skew`, ТО вивід 400 `VALIDATION_FAILED` (застарілі координати); кінець.
4. `h := SHA256(T)`; `Q := qr_session[token_hash = h]`.
5. ЯКЩО `Q = NULL OR Q.revoked_at ≠ NULL`, ТО вивід 422 `QR_TOKEN_INVALID`; кінець.
6. ЯКЩО `now ≥ Q.expires_at`, ТО вивід 422 `QR_TOKEN_EXPIRED`; кінець.
7. `U := user_status_projection[user_id = u]`. ЯКЩО `U ≠ NULL AND U.status = 'BLOCKED'`, ТО вивід 403 `USER_BLOCKED`; кінець.
8. `C := geo_consent[user_id = u, policy_version = V_pol]`. ЯКЩО `C = NULL OR C.revoked_at ≠ NULL`, ТО вивід 403 `GEO_CONSENT_REQUIRED`; кінець.
9. `A := assignment_projection[site_id = Q.site_id, user_id = u]`. ЯКЩО `A = NULL OR A.active = false`, ТО вивід 403 `SITE_ACCESS_DENIED`; кінець.
10. `S := site_projection[site_id = Q.site_id]`. ЯКЩО `S = NULL OR S.site_status ≠ 'ACTIVE'`, ТО вивід 422 `SITE_NOT_ACTIVE`; кінець.
11. `P := ST_MakePoint(lon, lat)::geography`; `covered := ST_Covers(S.boundary, ST_Buffer(P, a))`.
12. ЯКЩО `covered = false`, ТО вивід 422 `OUTSIDE_GEOFENCE`; кінець.
13. `k := 0`.
14. Транзакція: `W.id := uuidv7()`; `W.status := 'ACTIVE'`; `W.check_in_at := now`; `W.geofence_id := S.geofence_id`; INSERT `W`; INSERT `outbox(event_type := 'CheckedIn', aggregate_id := W.id)`; COMMIT.
15. ЯКЩО помилка = порушення індексу `uq_work_session_active`, ТО вивід 409 `ACTIVE_SESSION_EXISTS`; кінець.
16. ЯКЩО помилка ∈ {тайм-аут з'єднання, SQLSTATE 40001, 08006} `AND k < K_max`, ТО `k := k + 1`; очікування `100 × 2^k` мс; перехід до кроку 14.
17. ЯКЩО помилка ∈ {тайм-аут з'єднання, SQLSTATE 40001, 08006} `AND k = K_max`, ТО вивід 503 `SERVICE_UNAVAILABLE` з `Retry-After := 5`; кінець.
18. `ttl := TTL_max`; запис `att:session:active:u := {W.id, Q.site_id, now}` з TTL `ttl`. ЯКЩО Redis повертає помилку, ТО запис у журнал рівня WARN без переривання (cache-aside).
19. Вивід 201, `W`. Кінець.

```mermaid
graph TD
    S0(["Початок"]) --> I1[/"Ввід: u, T, lat, lon, a, t_dev"/]
    I1 --> P1["now := currentTimeUTC()"]
    P1 --> D1{"T = NULL OR lat ∉ [−90; 90] OR<br/>lon ∉ [−180; 180] OR a = NULL OR<br/>a < 0 OR a > A_max"}
    D1 -- Так --> O400[/"Вивід: 400 VALIDATION_FAILED"/]
    D1 -- Ні --> D2{"abs(now − t_dev) > Δt_skew"}
    D2 -- Так --> O400
    D2 -- Ні --> P2["h := SHA256(T)<br/>Q := qr_session[token_hash = h]"]
    P2 --> D3{"Q = NULL OR Q.revoked_at ≠ NULL"}
    D3 -- Так --> O422a[/"Вивід: 422 QR_TOKEN_INVALID"/]
    D3 -- Ні --> D4{"now ≥ Q.expires_at"}
    D4 -- Так --> O422b[/"Вивід: 422 QR_TOKEN_EXPIRED"/]
    D4 -- Ні --> P3["U := user_status_projection[u]"]
    P3 --> D5{"U ≠ NULL AND U.status = 'BLOCKED'"}
    D5 -- Так --> O403a[/"Вивід: 403 USER_BLOCKED"/]
    D5 -- Ні --> P4["C := geo_consent[u, V_pol]"]
    P4 --> D6{"C = NULL OR C.revoked_at ≠ NULL"}
    D6 -- Так --> O403b[/"Вивід: 403 GEO_CONSENT_REQUIRED"/]
    D6 -- Ні --> P5["A := assignment_projection[Q.site_id, u]"]
    P5 --> D7{"A = NULL OR A.active = false"}
    D7 -- Так --> O403c[/"Вивід: 403 SITE_ACCESS_DENIED"/]
    D7 -- Ні --> P6["S := site_projection[Q.site_id]"]
    P6 --> D8{"S = NULL OR S.site_status ≠ 'ACTIVE'"}
    D8 -- Так --> O422c[/"Вивід: 422 SITE_NOT_ACTIVE"/]
    D8 -- Ні --> P7[["covered := ST_Covers(S.boundary,<br/>ST_Buffer(ST_MakePoint(lon, lat), a))"]]
    P7 --> D9{"covered = false"}
    D9 -- Так --> O422d[/"Вивід: 422 OUTSIDE_GEOFENCE"/]
    D9 -- Ні --> P8["k := 0"]
    P8 --> P9[["Транзакція: W.id := uuidv7(); W.status := 'ACTIVE';<br/>INSERT W; INSERT outbox('CheckedIn'); COMMIT"]]
    P9 --> D10{"Помилка = порушення<br/>uq_work_session_active"}
    D10 -- Так --> O409[/"Вивід: 409 ACTIVE_SESSION_EXISTS"/]
    D10 -- Ні --> D11{"Транзієнтна помилка БД"}
    D11 -- Ні --> P10["att:session:active:u := (W.id, Q.site_id, now)<br/>TTL := TTL_max; помилка Redis → WARN"]
    D11 -- Так --> D12{"k < K_max"}
    D12 -- Так --> P11["k := k + 1<br/>очікування 100 × 2^k мс"]
    P11 --> P9
    D12 -- Ні --> O503[/"Вивід: 503 SERVICE_UNAVAILABLE"/]
    P10 --> O201[/"Вивід: 201, W"/]
    O201 --> E0(["Кінець"])
    O400 --> E0
    O422a --> E0
    O422b --> E0
    O403a --> E0
    O403b --> E0
    O403c --> E0
    O422c --> E0
    O422d --> E0
    O409 --> E0
    O503 --> E0
```

| Edge case | Обробка |
| --- | --- |
| Порожні / відсутні поля, `a > 50` м | Крок 2: 400 до будь-якого звернення до БД |
| Повтор старих координат (replay) | Крок 3: відхилення при розбіжності часу > 300 с |
| Подвійне натискання check-in, паралельні запити з двох пристроїв | Частковий унікальний індекс → 409 (крок 15); перевірка «SELECT перед INSERT» не застосовується, оскільки не захищає від гонки |
| Подія `UserBlocked` ще не надійшла, access-токен дійсний ≤ 15 хв | Крок 7 перевіряє проєкцію; після надходження події `SiteProjectionUpdater` закриває активну сесію ([SRS-FUN-04](./srs.md#srs-fun-04)) |
| Точка біля межі геозони з низькою точністю | Буфер радіусом `a` вимагає повного покриття кола точності полігоном; відмова 422 з `detail`, що містить точність |
| Недоступність PostgreSQL | ≤ 2 повтори з експоненційною затримкою, далі 503 з `Retry-After`; нескінченний цикл неможливий (`k ≤ K_max`) |
| Недоступність Redis | Сесія створена в PostgreSQL; кеш заповнюється при наступному читанні |

<a id="algorithm-saga"></a>

### 2.6.8. Алгоритм 2. Saga заявки: підтвердження цін постачальником і компенсація

**Компоненти:** `SupplierConfirmationHandler`, `SagaTimeoutJob` (order-service). **Операція API:** `confirmSupplierOrder`. **Вимоги:** [SRS-FUN-18](./srs.md#srs-fun-18) – [SRS-FUN-20](./srs.md#srs-fun-20).

#### Скінченний автомат заявки

```mermaid
stateDiagram-v2
    [*] --> CREATED : createMaterialRequest
    CREATED --> APPROVED : decision = APPROVE
    CREATED --> REJECTED : decision = REJECT
    APPROVED --> SENT_TO_SUPPLIER : supplier_order(attempt := 1)
    SENT_TO_SUPPLIER --> CONFIRMED : всі Δ[i] ≤ N
    SENT_TO_SUPPLIER --> REAPPROVAL_REQUIRED : ∃ i, Δ[i] > N / компенсація
    SENT_TO_SUPPLIER --> CANCELLED : тайм-аут, step_attempt = 3
    REAPPROVAL_REQUIRED --> APPROVED : decision = APPROVE
    REAPPROVAL_REQUIRED --> CANCELLED : decision = REJECT OR тайм-аут 72 год
    CONFIRMED --> ACCEPTED : всі D[i] = 0
    CONFIRMED --> ACCEPTED_WITH_DISCREPANCY : ∃ i, D[i] ≠ 0
    REJECTED --> [*]
    CANCELLED --> [*]
    ACCEPTED --> [*]
    ACCEPTED_WITH_DISCREPANCY --> [*]
```

`D[i] := quantity_accepted[i] − quantity_requested[i]`. Перехід, відсутній на діаграмі, відхиляється з кодом 409 `INVALID_STATE_TRANSITION`.

#### 2.6.8.1. Обробка підтвердження постачальником

**Вхідні дані:** `o` — ідентифікатор замовлення; `u` — ідентифікатор постачальника з JWT; `C[1..m]` — пари (`requestItemId`, `unitPrice`).
**Константи:** `Δ_max := 99999.99` — верхня межа `numeric(7,2)`; `T_reapp := 72` год; `K_max := 2`.
**Вихідні дані:** `SupplierOrderConfirmationResult` або Problem.

1. Ввід `o, u, C[1..m]`. `k := 0`.
2. Початок транзакції. `O := supplier_order[o]` FOR UPDATE. ЯКЩО `O = NULL`, ТО вивід 404; кінець.
3. `R := material_request[O.request_id]` FOR UPDATE. ЯКЩО `R.supplier_id ≠ u`, ТО вивід 404 `NOT_FOUND` (факт існування чужого замовлення не розкривається, [2.7.3](#appsec)); кінець.
4. ЯКЩО `O.status ≠ 'PENDING' OR R.status ≠ 'SENT_TO_SUPPLIER'`, ТО вивід 409 `INVALID_STATE_TRANSITION`; кінець.
5. `I[1..n] := material_request_item[request_id = R.id]`. ЯКЩО `m ≠ n OR {C[j].requestItemId | j = 1..m} ≠ {I[i].id | i = 1..n}`, ТО вивід 422 `ITEMS_MISMATCH`; кінець.
6. `N := R.price_tolerance_pct`; `exceeded := false`.
7. Для `i := 1, n`:
    1. `p_req := I[i].unit_price_requested`; `p_conf := C[j].unitPrice`, де `C[j].requestItemId = I[i].id`.
    2. ЯКЩО `p_req = 0 AND p_conf = 0`, ТО `Δ[i] := 0`.
    3. ЯКЩО `p_req = 0 AND p_conf > 0`, ТО `Δ[i] := Δ_max`.
    4. ЯКЩО `p_req > 0`, ТО `Δ[i] := min(round(abs(p_conf − p_req) / p_req × 100, 2), Δ_max)`.
    5. INSERT `price_snapshot(o, I[i].id, p_conf, Δ[i], now)`.
    6. ЯКЩО `Δ[i] > N`, ТО `exceeded := true`.
8. ЯКЩО `exceeded = false`, ТО `O.status := 'CONFIRMED'`; `R.status := 'CONFIRMED'`; `saga.current_step := 'AWAIT_DELIVERY'`; `saga.step_deadline_at := NULL`; INSERT `outbox('SupplierOrderConfirmed')`.
9. ЯКЩО `exceeded = true` (компенсація), ТО `O.status := 'CANCELLED'`; `O.cancel_reason := 'PRICE_DEVIATION'`; `R.status := 'REAPPROVAL_REQUIRED'`; `saga.current_step := 'AWAIT_REAPPROVAL'`; `saga.step_attempt := 0`; `saga.step_deadline_at := now + T_reapp`; INSERT `outbox('SupplierOrderCancelled')`; INSERT `outbox('MaterialRequestReapprovalRequested')`.
10. INSERT `request_status_history('SENT_TO_SUPPLIER', R.status, u)`; `R.version := R.version + 1`; COMMIT.
11. ЯКЩО COMMIT завершився транзієнтною помилкою `AND k < K_max`, ТО `k := k + 1`; перехід до кроку 2. ЯКЩО `k = K_max`, ТО вивід 503; кінець.
12. Вивід 200: `orderStatus := O.status`, `requestStatus := R.status`, `items := (I[i].id, p_req, p_conf, Δ[i], Δ[i] ≤ N)` для `i := 1, n`. Кінець.

```mermaid
graph TD
    S0(["Початок"]) --> I1[/"Ввід: o, u, C[1..m]"/]
    I1 --> P0["k := 0"]
    P0 --> P1[["BEGIN; O := supplier_order[o] FOR UPDATE"]]
    P1 --> D1{"O = NULL"}
    D1 -- Так --> O404[/"Вивід: 404 NOT_FOUND"/]
    D1 -- Ні --> P2["R := material_request[O.request_id] FOR UPDATE"]
    P2 --> D2{"R.supplier_id ≠ u"}
    D2 -- Так --> O404b[/"Вивід: 404 NOT_FOUND"/]
    D2 -- Ні --> D3{"O.status ≠ 'PENDING' OR<br/>R.status ≠ 'SENT_TO_SUPPLIER'"}
    D3 -- Так --> O409[/"Вивід: 409 INVALID_STATE_TRANSITION"/]
    D3 -- Ні --> P3["I[1..n] := material_request_item[R.id]"]
    P3 --> D4{"m ≠ n OR<br/>set(C.requestItemId) ≠ set(I.id)"}
    D4 -- Так --> O422[/"Вивід: 422 ITEMS_MISMATCH"/]
    D4 -- Ні --> P4["N := R.price_tolerance_pct<br/>exceeded := false"]
    P4 --> L1{{"i := 1, n"}}
    L1 --> P5["p_req := I[i].unit_price_requested<br/>p_conf := C[j].unitPrice, C[j].requestItemId = I[i].id"]
    P5 --> D5{"p_req = 0"}
    D5 -- Так --> D6{"p_conf = 0"}
    D6 -- Так --> P6a["Δ[i] := 0"]
    D6 -- Ні --> P6b["Δ[i] := Δ_max"]
    D5 -- Ні --> P6c["Δ[i] := min(round(abs(p_conf − p_req) / p_req × 100, 2), Δ_max)"]
    P6a --> P7["INSERT price_snapshot(o, I[i].id, p_conf, Δ[i])"]
    P6b --> P7
    P6c --> P7
    P7 --> D7{"Δ[i] > N"}
    D7 -- Так --> P8["exceeded := true"]
    D7 -- Ні --> L2{"i < n"}
    P8 --> L2
    L2 -- Так --> P9["i := i + 1"]
    P9 --> P5
    L2 -- Ні --> D8{"exceeded = false"}
    D8 -- Так --> P10["O.status := 'CONFIRMED'; R.status := 'CONFIRMED'<br/>saga.current_step := 'AWAIT_DELIVERY'<br/>outbox('SupplierOrderConfirmed')"]
    D8 -- Ні --> P11["O.status := 'CANCELLED'; O.cancel_reason := 'PRICE_DEVIATION'<br/>R.status := 'REAPPROVAL_REQUIRED'<br/>saga.current_step := 'AWAIT_REAPPROVAL'<br/>saga.step_deadline_at := now + T_reapp<br/>outbox('SupplierOrderCancelled', 'MaterialRequestReapprovalRequested')"]
    P10 --> P12[["INSERT request_status_history;<br/>R.version := R.version + 1; COMMIT"]]
    P11 --> P12
    P12 --> D9{"Транзієнтна помилка COMMIT"}
    D9 -- Ні --> O200[/"Вивід: 200, O.status, R.status, Δ[1..n]"/]
    D9 -- Так --> D10{"k < K_max"}
    D10 -- Так --> P13["k := k + 1"]
    P13 --> P1
    D10 -- Ні --> O503[/"Вивід: 503 SERVICE_UNAVAILABLE"/]
    O200 --> E0(["Кінець"])
    O404 --> E0
    O404b --> E0
    O409 --> E0
    O422 --> E0
    O503 --> E0
```

#### 2.6.8.2. Обробка тайм-аутів кроків Saga

**Компонент:** `SagaTimeoutJob`, `@Scheduled` з інтервалом 60 с, ShedLock. **Константи:** `B := 100` — розмір пакета; `A_max := 3` — ліміт нагадувань постачальнику; `T_step := 24` год.

1. `L[1..k] := saga_instance[status = 'RUNNING' AND step_deadline_at ≤ now]` ORDER BY `step_deadline_at` LIMIT `B` FOR UPDATE SKIP LOCKED.
2. ЯКЩО `k = 0`, ТО кінець.
3. Для `j := 1, k` (кожна ітерація — окрема транзакція):
    1. ЯКЩО `L[j].current_step = 'AWAIT_SUPPLIER' AND L[j].step_attempt < A_max`, ТО `L[j].step_attempt := L[j].step_attempt + 1`; `L[j].step_deadline_at := now + T_step`; INSERT `outbox('SupplierOrderReminder')`.
    2. ЯКЩО `L[j].current_step = 'AWAIT_SUPPLIER' AND L[j].step_attempt ≥ A_max`, ТО `order.status := 'CANCELLED'`; `order.cancel_reason := 'TIMEOUT'`; `request.status := 'CANCELLED'`; `L[j].status := 'COMPENSATED'`; `L[j].current_step := 'DONE'`; `L[j].step_deadline_at := NULL`; INSERT `outbox('MaterialRequestCancelled')`.
    3. ЯКЩО `L[j].current_step = 'AWAIT_REAPPROVAL'`, ТО `request.status := 'CANCELLED'`; `L[j].status := 'COMPENSATED'`; `L[j].current_step := 'DONE'`; `L[j].step_deadline_at := NULL`; INSERT `outbox('MaterialRequestCancelled')`.
    4. ЯКЩО транзакція ітерації завершилася помилкою, ТО ROLLBACK ітерації; `L[j].last_error := повідомлення` (окрема транзакція); інкремент метрики `saga_timeout_failures_total`; перехід до `j + 1`.
4. Кінець. Цикл обмежений `k ≤ B`; запис із помилкою повторно обробляється наступним запуском, алерт спрацьовує при `saga_timeout_failures_total` > 0 протягом 10 хв.

```mermaid
graph TD
    S0(["Початок: тригер кожні 60 с, ShedLock"]) --> P1[["L[1..k] := saga_instance: status = 'RUNNING' AND<br/>step_deadline_at ≤ now, LIMIT B, FOR UPDATE SKIP LOCKED"]]
    P1 --> D0{"k = 0"}
    D0 -- Так --> E0(["Кінець"])
    D0 -- Ні --> L1{{"j := 1, k"}}
    L1 --> D1{"L[j].current_step = 'AWAIT_SUPPLIER'<br/>AND L[j].step_attempt < A_max"}
    D1 -- Так --> P2["L[j].step_attempt := L[j].step_attempt + 1<br/>L[j].step_deadline_at := now + T_step<br/>outbox('SupplierOrderReminder')"]
    D1 -- Ні --> D2{"L[j].current_step = 'AWAIT_SUPPLIER'<br/>OR L[j].current_step = 'AWAIT_REAPPROVAL'"}
    D2 -- Так --> P3["order.status := 'CANCELLED' (якщо PENDING)<br/>request.status := 'CANCELLED'<br/>L[j].status := 'COMPENSATED'; L[j].current_step := 'DONE'<br/>L[j].step_deadline_at := NULL; outbox('MaterialRequestCancelled')"]
    D2 -- Ні --> P4["L[j].step_deadline_at := NULL<br/>log WARN: неочікуваний крок"]
    P2 --> P5[["COMMIT ітерації"]]
    P3 --> P5
    P4 --> P5
    P5 --> D3{"Помилка транзакції"}
    D3 -- Так --> P6["ROLLBACK; L[j].last_error := повідомлення<br/>saga_timeout_failures_total := +1"]
    D3 -- Ні --> D4{"j < k"}
    P6 --> D4
    D4 -- Так --> P7["j := j + 1"]
    P7 --> D1
    D4 -- Ні --> E0
```

| Edge case | Обробка |
| --- | --- |
| Ціна в заявці дорівнює 0 | Ділення на нуль виключено (кроки 7.2–7.3); ненульова ціна при нульовій запланованій вважається перевищенням |
| Відхилення перевищує розрядність `numeric(7,2)` | Обмеження `Δ_max` (крок 7.4) |
| Постачальник надіслав неповний або зайвий набір позицій | 422 `ITEMS_MISMATCH` до запису снапшотів |
| Повторне підтвердження того самого замовлення | `O.status ≠ 'PENDING'` → 409 (крок 4); блокування `FOR UPDATE` серіалізує паралельні запити |
| Постачальник не відповідає | 3 нагадування з інтервалом 24 год, далі компенсація зі статусом `CANCELLED` |
| Замовник не погоджує нову ціну | Тайм-аут 72 год → `CANCELLED` |
| Падіння процесу між зміною стану та публікацією події | Подія в outbox у тій самій транзакції; `OutboxRelay` публікує після рестарту |
| Дві репліки `SagaTimeoutJob` | ShedLock + `FOR UPDATE SKIP LOCKED` виключають подвійну обробку |

<a id="algorithm-llm"></a>

### 2.6.9. Алгоритм 3. Консультативна LLM-оцінка дефекту з Circuit Breaker

**Компоненти:** `DefectAssessmentUseCase`, `GeminiClientAdapter` (Resilience4j), `AssessmentRetryJob` (ai-service). **Вимоги:** [SRS-FUN-24](./srs.md#srs-fun-24) – [SRS-FUN-26](./srs.md#srs-fun-26), [SRS-NFR-REL-06](./srs.md#srs-nfr-rel-06).

Звіт про дефект зберігається до виклику LLM зі статусом `PENDING` ([SRS-FUN-24](./srs.md#srs-fun-24)); алгоритм виконується асинхронно за подією `DefectReported` або за `AssessmentRetryJob` для записів `UNAVAILABLE` з `next_attempt_at ≤ now`.

**Вхідні дані:** `d` — ідентифікатор звіту про дефект.
**Константи:** `K_max := 10` — ліміт спроб; `T_total := 24` год; `L_min := 10` символів; `Sev := {LOW, MEDIUM, HIGH, CRITICAL}`; виклик API: timeout 15 с, Retry 2, Bulkhead 10, Circuit Breaker (≥ 50 % помилок у вікні 20 викликів, пауза 30 с).
**Вихідні дані:** запис `defect_recommendation` і статус `ASSESSED` або статус `UNAVAILABLE` / `FAILED`.

1. Ввід `d`. `now := currentTimeUTC()`. `D := defect_report[d]`.
2. ЯКЩО `D = NULL OR D.assessment_status ∈ {'ASSESSED', 'FAILED'}`, ТО кінець (ідемпотентність повторної доставки події).
3. ЯКЩО `now − D.created_at ≥ T_total`, ТО `D.assessment_status := 'FAILED'`; `D.last_error_code := 'DEADLINE_EXCEEDED'`; INSERT `outbox('DefectAssessmentFailed')`; кінець.
4. `x := redact(D.description)`: заміна збігів шаблонів email, телефону (E.164, `+380…`), координат (`±dd.dddd, ±ddd.dddd`) та ПІБ зі словника користувачів об'єкта на маркери `[EMAIL]`, `[PHONE]`, `[COORD]`, `[PERSON]` ([SRS-FUN-25](./srs.md#srs-fun-25)).
5. ЯКЩО `length(trim(x)) < L_min`, ТО `D.assessment_status := 'FAILED'`; `D.last_error_code := 'EMPTY_AFTER_REDACTION'`; кінець.
6. ЯКЩО `CB.state = 'OPEN'`, ТО `e := 'CIRCUIT_OPEN'`; перехід до кроку 12.
7. `t0 := now`; `resp := Gemini.generateContent(prompt(x))` під Timeout, Retry, Bulkhead.
8. ЯКЩО виклик завершився тайм-аутом, HTTP 429, HTTP 5xx або `BulkheadFullException`, ТО `e := код помилки`; перехід до кроку 12.
9. ЯКЩО `resp.candidates = NULL OR length(resp.candidates) = 0 OR resp.candidates[1].finishReason ∈ {'SAFETY', 'RECITATION'}`, ТО: ЯКЩО `finishReason = 'SAFETY'`, ТО `D.assessment_status := 'FAILED'`; `D.last_error_code := 'BLOCKED_BY_SAFETY'`; кінець; ІНАКШЕ `e := 'EMPTY_RESPONSE'`; перехід до кроку 12.
10. `J := parseJson(resp.candidates[1].text)`. ЯКЩО `J = NULL OR J.severity ∉ Sev OR length(trim(J.recommendation)) = 0`, ТО `e := 'INVALID_RESPONSE'`; перехід до кроку 12.
11. Транзакція: INSERT `defect_recommendation(defect_id := d, model_id := resp.modelVersion, recommendation_text := J.recommendation, suggested_severity := J.severity, advisory := true, prompt_sha256 := SHA256(x), latency_ms := now − t0)`; `D.assessment_status := 'ASSESSED'`; INSERT `outbox('DefectAssessed')`; COMMIT. Кінець.
12. `n := D.assessment_attempts + 1`; `D.assessment_attempts := n`; `D.last_error_code := e`.
13. ЯКЩО `n ≥ K_max`, ТО `D.assessment_status := 'FAILED'`; INSERT `outbox('DefectAssessmentFailed')`; кінець.
14. `D.assessment_status := 'UNAVAILABLE'`; `D.next_attempt_at := now + min(5 × 2^(n − 1), 240)` хв; COMMIT. Кінець.

Сума інтервалів очікування для `n = 1..9`: 5 + 10 + 20 + 40 + 80 + 160 + 240 + 240 + 240 = 1035 хв ≈ 17,3 год < `T_total`, тобто 10 спроб вкладаються у вікно 24 год ([SRS-FUN-24](./srs.md#srs-fun-24)).

```mermaid
graph TD
    S0(["Початок: подія DefectReported або AssessmentRetryJob"]) --> I1[/"Ввід: d"/]
    I1 --> P1["now := currentTimeUTC()<br/>D := defect_report[d]"]
    P1 --> D1{"D = NULL OR<br/>D.assessment_status ∈ {'ASSESSED', 'FAILED'}"}
    D1 -- Так --> E0(["Кінець"])
    D1 -- Ні --> D2{"now − D.created_at ≥ T_total"}
    D2 -- Так --> P2["D.assessment_status := 'FAILED'<br/>D.last_error_code := 'DEADLINE_EXCEEDED'<br/>outbox('DefectAssessmentFailed')"]
    P2 --> E0
    D2 -- Ні --> P3[["x := redact(D.description):<br/>EMAIL, PHONE, COORD, PERSON → маркери"]]
    P3 --> D3{"length(trim(x)) < L_min"}
    D3 -- Так --> P4["D.assessment_status := 'FAILED'<br/>D.last_error_code := 'EMPTY_AFTER_REDACTION'"]
    P4 --> E0
    D3 -- Ні --> D4{"CB.state = 'OPEN'"}
    D4 -- Так --> P5["e := 'CIRCUIT_OPEN'"]
    D4 -- Ні --> P6[["t0 := now; resp := Gemini.generateContent(prompt(x))<br/>Timeout 15 с, Retry 2, Bulkhead 10"]]
    P6 --> D5{"Тайм-аут OR HTTP 429 OR<br/>HTTP 5xx OR Bulkhead full"}
    D5 -- Так --> P7["e := код помилки"]
    D5 -- Ні --> D6{"resp.candidates = NULL OR<br/>length(resp.candidates) = 0 OR<br/>finishReason ∈ {'SAFETY', 'RECITATION'}"}
    D6 -- Так --> D7{"finishReason = 'SAFETY'"}
    D7 -- Так --> P8["D.assessment_status := 'FAILED'<br/>D.last_error_code := 'BLOCKED_BY_SAFETY'"]
    P8 --> E0
    D7 -- Ні --> P9["e := 'EMPTY_RESPONSE'"]
    D6 -- Ні --> P10["J := parseJson(resp.candidates[1].text)"]
    P10 --> D8{"J = NULL OR J.severity ∉ Sev OR<br/>length(trim(J.recommendation)) = 0"}
    D8 -- Так --> P11["e := 'INVALID_RESPONSE'"]
    D8 -- Ні --> P12[["INSERT defect_recommendation(advisory := true,<br/>model_id, prompt_sha256 := SHA256(x));<br/>D.assessment_status := 'ASSESSED'; outbox('DefectAssessed'); COMMIT"]]
    P12 --> E0
    P5 --> P13["n := D.assessment_attempts + 1<br/>D.assessment_attempts := n; D.last_error_code := e"]
    P7 --> P13
    P9 --> P13
    P11 --> P13
    P13 --> D9{"n ≥ K_max"}
    D9 -- Так --> P14["D.assessment_status := 'FAILED'<br/>outbox('DefectAssessmentFailed')"]
    D9 -- Ні --> P15["D.assessment_status := 'UNAVAILABLE'<br/>D.next_attempt_at := now + min(5 × 2^(n − 1), 240) хв"]
    P14 --> E0
    P15 --> E0
```

| Edge case | Обробка |
| --- | --- |
| Gemini API недоступний або повертає 5xx / 429 | Retry 2 у межах виклику; далі `UNAVAILABLE` з експоненційною затримкою; Circuit Breaker після ≥ 50 % помилок припиняє виклики на 30 с |
| Порожня відповідь моделі | `EMPTY_RESPONSE` → повторна спроба (крок 9) |
| Відповідь заблокована фільтром безпеки | `BLOCKED_BY_SAFETY` → `FAILED` без повторів: повтор того самого запиту дає той самий результат |
| Відповідь не є валідним JSON або містить невідомий рівень серйозності | `INVALID_RESPONSE` → повторна спроба; некоректна оцінка не зберігається |
| Опис складається лише з персональних даних | Після знеособлення текст коротший за 10 символів → `FAILED`, запит до API не надсилається |
| Повторна доставка події `DefectReported` | Крок 2: записи `ASSESSED` / `FAILED` не обробляються повторно |
| Нескінченні повтори | Обмеження `K_max = 10` та `T_total = 24` год |

<a id="data-model"></a>

## 2.7. Проєктування та документування моделей даних

### 2.7.1. Стратегія шару збереження даних

Шар даних деталізує контейнери [PostgreSQL 16 + PostGIS](#diagram-level2) та [Redis 7](#diagram-level2) з C4 Level 2.

| Рішення | Обґрунтування | Вимоги |
| --- | --- | --- |
| Database-per-service: окрема логічна БД на кожен доменний сервіс в одному кластері PostgreSQL (primary + streaming replica) | Відсутність спільних таблиць і зовнішніх ключів між сервісами; дані інших доменів надходять через події Apache Kafka у локальні проєкції. Один кластер замість семи екземплярів — обмеження ресурсного бюджету dev-кластера. | [SRS-NFR-INFRA-02](./srs.md#srs-nfr-infra-02), [ADR-001](./adr/0001-choice-of-technology.md) |
| Первинні ключі `uuid` (UUIDv7, генерується застосунком) | Часова впорядкованість зменшує розщеплення сторінок B-tree порівняно з UUIDv4; ключ відомий до INSERT, що потрібно для запису події в outbox у тій самій транзакції; неперебірність ідентифікаторів знижує ризик IDOR. | [SRS-FUN-03](./srs.md#srs-fun-03) |
| Ідентифікатор користувача — `uuid` = claim `sub` з JWT Keycloak | Єдиний ключ користувача в усіх БД без зовнішнього ключа між сервісами. | [SRS-FUN-01](./srs.md#srs-fun-01) |
| Час — `timestamptz` (UTC) | Однозначне обчислення робочого часу та TTL незалежно від часового поясу пристрою. | [SRS-FUN-09](./srs.md#srs-fun-09) |
| Грошові величини — `numeric(14,2)` + `char(3)` (ISO 4217); кількості — `numeric(12,3)` | Точна десяткова арифметика для порівняння цін ([алгоритм 2.6.8](#algorithm-saga)); дробові кількості (т, м³). | [SRS-FUN-19](./srs.md#srs-fun-19) – [SRS-FUN-21](./srs.md#srs-fun-21) |
| Геодані — `geography(Point/Polygon, 4326)` | Обчислення в метрах (`ST_Buffer`, `ST_Distance`) без перепроєкції; `ST_Covers` підтримує тип `geography`. | [SRS-FUN-07](./srs.md#srs-fun-07) |
| Статуси — `varchar` + `CHECK` замість типу `ENUM` | Набір значень збігається з `enum` в [openapi.yaml](./api/openapi.yaml); розширення виконується міграцією Flyway без `ALTER TYPE`. | [SRS-NFR-QUAL-04](./srs.md#srs-nfr-qual-04) |
| Оптимістичне блокування — `version bigint` у змінюваних агрегатах | Захист від втрачених оновлень при паралельному погодженні заявки чи закритті завдання; значення передається в API як `ETag`. | [SRS-FUN-17](./srs.md#srs-fun-17) |
| Soft delete (`deleted_at`) лише для довідкових даних | Об'єкти, каталог, завдання, бригади. Факти присутності, заявки та audit trail не видаляються, а змінюють статус. | [SRS-NFR-SEC-09](./srs.md#srs-nfr-sec-09) |

Міграції схем виконує Flyway під час старту сервісу; кожна БД має власного користувача з правами лише на свою схему.

<a id="erd-project"></a>

### 2.7.2. project_db (project-service)

```mermaid
erDiagram
    user_account ||--o{ site : "замовник"
    user_account ||--o{ site_assignment : "призначається"
    site ||--o{ site_assignment : "має учасників"
    site ||--|{ geofence : "має версії геозони"
    user_account ||--o{ audit_log : "ініціює дію"

    user_account {
        uuid id PK "= Keycloak sub"
        citext email UK "NOT NULL"
        varchar(200) full_name "NOT NULL"
        varchar(20) phone "E.164, NULL"
        varchar(16) platform_role "CHECK SUPERADMIN, CUSTOMER, FOREMAN, WORKER, SUPPLIER"
        varchar(16) status "CHECK ACTIVE, BLOCKED"
        timestamptz blocked_at "NULL"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "optimistic lock"
    }
    site {
        uuid id PK "UUIDv7"
        varchar(200) name "NOT NULL"
        varchar(500) address "NOT NULL"
        uuid customer_id FK "NOT NULL"
        varchar(16) status "CHECK PLANNED, ACTIVE, SUSPENDED, CLOSED"
        smallint qr_ttl_default_min "CHECK 5..60, DEFAULT 15"
        smallint out_of_zone_threshold_min "CHECK 1..120"
        smallint immobility_threshold_min "CHECK 5..240"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        timestamptz deleted_at "soft delete"
        bigint version "optimistic lock"
    }
    geofence {
        uuid id PK "UUIDv7"
        uuid site_id FK "NOT NULL"
        geography(Polygon,4326) boundary "NOT NULL, ST_IsValid"
        timestamptz valid_from "NOT NULL"
        timestamptz valid_to "NULL = чинна версія"
        uuid created_by FK "NOT NULL"
    }
    site_assignment {
        uuid id PK "UUIDv7"
        uuid site_id FK "NOT NULL"
        uuid user_id FK "NOT NULL"
        uuid assigned_by FK "NOT NULL"
        timestamptz assigned_at "NOT NULL"
        timestamptz revoked_at "NULL = активне"
    }
    audit_log {
        bigint id PK "IDENTITY"
        timestamptz occurred_at PK "ключ партиціювання"
        uuid actor_id FK "NOT NULL"
        varchar(64) action "NOT NULL"
        varchar(32) resource_type "NOT NULL"
        uuid resource_id "NOT NULL"
        jsonb old_value "NULL"
        jsonb new_value "NULL"
        char(32) trace_id "W3C trace-id"
    }
```

<a id="erd-attendance"></a>

### 2.7.3. attendance_db (attendance-service)

```mermaid
erDiagram
    site_projection ||--o{ qr_session : "видається для"
    site_projection ||--o{ work_session : "фіксує присутність на"
    site_projection ||--o{ assignment_projection : "має призначення"
    qr_session ||--o{ work_session : "підтверджує check-in"
    work_session ||--o{ location_sample : "містить точки"
    work_session ||--o{ anomaly : "має аномалії"
    work_session ||--o{ attendance_correction : "коригується"

    site_projection {
        uuid site_id PK "= project_db.site.id"
        uuid geofence_id "NOT NULL, версія геозони"
        geography(Polygon,4326) boundary "NOT NULL"
        varchar(16) site_status "CHECK PLANNED, ACTIVE, SUSPENDED, CLOSED"
        smallint out_of_zone_threshold_min "NOT NULL"
        smallint immobility_threshold_min "NOT NULL"
        timestamptz source_event_at "відсікання застарілих подій"
    }
    assignment_projection {
        uuid site_id PK, FK "NOT NULL"
        uuid user_id PK "NOT NULL"
        boolean active "NOT NULL"
        timestamptz source_event_at "NOT NULL"
    }
    user_status_projection {
        uuid user_id PK "= Keycloak sub"
        varchar(16) status "CHECK ACTIVE, BLOCKED"
        timestamptz source_event_at "NOT NULL"
    }
    geo_consent {
        uuid id PK "UUIDv7"
        uuid user_id "NOT NULL"
        varchar(16) policy_version "NOT NULL"
        timestamptz granted_at "NOT NULL"
        timestamptz revoked_at "NULL"
    }
    qr_session {
        uuid id PK "UUIDv7"
        uuid site_id FK "NOT NULL"
        uuid foreman_id "NOT NULL"
        char(64) token_hash UK "SHA-256, токен не зберігається"
        timestamptz issued_at "NOT NULL"
        timestamptz expires_at "CHECK 5..60 хв після issued_at"
        timestamptz revoked_at "NULL"
    }
    work_session {
        uuid id PK "UUIDv7"
        uuid user_id "NOT NULL"
        uuid site_id FK "NOT NULL"
        uuid qr_session_id FK "NOT NULL"
        uuid geofence_id "версія геозони при check-in"
        varchar(24) status "CHECK ACTIVE, CLOSED, PENDING_CONFIRMATION, CONFIRMED"
        timestamptz check_in_at "NOT NULL"
        geography(Point,4326) check_in_point "NOT NULL"
        numeric(5,1) check_in_accuracy_m "CHECK 0..50"
        timestamptz check_out_at "CHECK > check_in_at"
        geography(Point,4326) check_out_point "NULL"
        numeric(5,1) check_out_accuracy_m "NULL"
        varchar(16) close_reason "CHECK USER, AUTO_12H, USER_BLOCKED"
        integer worked_seconds "GENERATED STORED"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "optimistic lock"
    }
    location_sample {
        uuid session_id PK, FK "NOT NULL"
        timestamptz recorded_at PK "час пристрою, ключ партиціювання"
        geography(Point,4326) point "NOT NULL"
        numeric(5,1) accuracy_m "CHECK 0..50"
        timestamptz received_at "NOT NULL"
    }
    anomaly {
        uuid id PK "UUIDv7"
        uuid session_id FK "NOT NULL"
        varchar(16) type "CHECK OUT_OF_ZONE, IMMOBILITY"
        timestamptz started_at "NOT NULL"
        timestamptz detected_at "NOT NULL"
        timestamptz resolved_at "NULL"
        jsonb details "пороги, відстань"
    }
    attendance_correction {
        uuid id PK "UUIDv7"
        uuid session_id FK "NOT NULL"
        uuid corrected_by "NOT NULL"
        timestamptz old_check_in_at "NOT NULL"
        timestamptz new_check_in_at "NOT NULL"
        timestamptz old_check_out_at "NULL"
        timestamptz new_check_out_at "NOT NULL"
        varchar(500) reason "NOT NULL"
        timestamptz corrected_at "NOT NULL"
    }
```

`user_status_projection` та `geo_consent` не мають зовнішніх ключів: користувач є сутністю Identity Provider, а подія `UserBlocked` може надійти раніше за будь-яку сесію. Перевірку стану користувача виконує [алгоритм check-in](#algorithm-checkin).

<a id="erd-order"></a>

### 2.7.4. order_db (order-service)

```mermaid
erDiagram
    material_request ||--|{ material_request_item : "містить позиції"
    catalog_item ||--o{ material_request_item : "позиція каталогу"
    material_request ||--o{ supplier_order : "спроби замовлення"
    supplier_order ||--o{ price_snapshot : "фіксує ціни"
    material_request_item ||--o{ price_snapshot : "ціна позиції"
    material_request ||--o| saga_instance : "координується"
    material_request ||--o{ request_status_history : "історія статусів"
    material_request ||--o| idempotency_record : "створена за ключем"

    catalog_item {
        uuid id PK "UUIDv7"
        varchar(64) sku UK "NOT NULL"
        varchar(300) name "NOT NULL"
        varchar(16) unit "UCUM: kg, t, m3, pcs"
        numeric(14,2) reference_price "CHECK >= 0"
        char(3) currency "ISO 4217"
        boolean active "NOT NULL"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        timestamptz deleted_at "soft delete"
        bigint version "optimistic lock"
    }
    material_request {
        uuid id PK "UUIDv7"
        uuid site_id "NOT NULL"
        uuid foreman_id "NOT NULL"
        uuid supplier_id "NOT NULL"
        varchar(32) status "CHECK, 9 станів Saga"
        date desired_delivery_date "NOT NULL"
        numeric(5,2) price_tolerance_pct "CHECK 0..100, DEFAULT 5.00"
        char(3) currency "ISO 4217, DEFAULT UAH"
        uuid decided_by "NULL"
        timestamptz decided_at "NULL"
        varchar(1000) decision_comment "NOT NULL при REJECTED"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "optimistic lock, ETag"
    }
    material_request_item {
        uuid id PK "UUIDv7"
        uuid request_id FK "NOT NULL"
        uuid catalog_item_id FK "NOT NULL"
        numeric(12,3) quantity_requested "CHECK > 0"
        numeric(14,2) unit_price_requested "CHECK >= 0"
        numeric(12,3) quantity_accepted "NULL до приймання"
        numeric(12,3) quantity_discrepancy "GENERATED STORED"
    }
    supplier_order {
        uuid id PK "UUIDv7"
        uuid request_id FK "NOT NULL"
        smallint attempt "NOT NULL, UK з request_id"
        varchar(16) status "CHECK PENDING, CONFIRMED, CANCELLED"
        timestamptz sent_at "NOT NULL"
        timestamptz confirmed_at "NULL"
        timestamptz cancelled_at "NULL"
        varchar(32) cancel_reason "CHECK PRICE_DEVIATION, TIMEOUT, CUSTOMER_REJECTED"
        bigint version "optimistic lock"
    }
    price_snapshot {
        uuid supplier_order_id PK, FK "NOT NULL"
        uuid request_item_id PK, FK "NOT NULL"
        numeric(14,2) unit_price_confirmed "CHECK >= 0"
        numeric(7,2) deviation_pct "фіксується для аудиту"
        timestamptz captured_at "NOT NULL"
    }
    saga_instance {
        uuid id PK "UUIDv7"
        uuid request_id FK, UK "NOT NULL"
        varchar(32) current_step "CHECK AWAIT_SUPPLIER, AWAIT_REAPPROVAL, AWAIT_DELIVERY, DONE"
        varchar(16) status "CHECK RUNNING, COMPENSATING, COMPLETED, COMPENSATED, FAILED"
        timestamptz step_deadline_at "NULL у DONE"
        smallint step_attempt "CHECK 0..3"
        varchar(500) last_error "NULL"
        timestamptz started_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "optimistic lock"
    }
    request_status_history {
        bigint id PK "IDENTITY"
        uuid request_id FK "NOT NULL"
        varchar(32) from_status "NULL для першого запису"
        varchar(32) to_status "NOT NULL"
        uuid actor_id "NULL = система"
        varchar(1000) reason "NULL"
        timestamptz changed_at "NOT NULL"
    }
    idempotency_record {
        uuid user_id PK "NOT NULL"
        uuid idempotency_key PK "заголовок Idempotency-Key"
        char(64) request_hash "SHA-256 канонічного тіла"
        uuid request_id FK "NOT NULL"
        smallint response_status "NOT NULL"
        timestamptz created_at "NOT NULL"
        timestamptz expires_at "created_at + 24 год"
    }
```

Набір значень `material_request.status`: `CREATED`, `APPROVED`, `REJECTED`, `SENT_TO_SUPPLIER`, `CONFIRMED`, `REAPPROVAL_REQUIRED`, `ACCEPTED`, `ACCEPTED_WITH_DISCREPANCY`, `CANCELLED` ([SRS-FUN-18](./srs.md#srs-fun-18)). Дозволені переходи описано в [алгоритмі 2.6.8](#algorithm-saga).

<a id="erd-other"></a>

### 2.7.5. task_db, report_db, ai_db, notification_db

```mermaid
erDiagram
    crew ||--|{ crew_member : "складається з"
    crew ||--o{ task : "виконує"
    progress_entry |o--o{ progress_media : "має зображення"
    progress_entry ||--o{ entry_view : "переглядається"
    defect_report ||--o{ defect_recommendation : "має LLM-оцінки"
    push_subscription ||--o{ notification_delivery : "отримує"

    crew {
        uuid id PK "task_db"
        uuid site_id "NOT NULL"
        varchar(100) name "UK з site_id"
        timestamptz created_at "NOT NULL"
        timestamptz deleted_at "soft delete"
    }
    crew_member {
        uuid crew_id PK, FK "NOT NULL"
        uuid user_id PK "NOT NULL"
        timestamptz joined_at "NOT NULL"
    }
    task {
        uuid id PK "task_db"
        uuid site_id "NOT NULL"
        varchar(200) title "NOT NULL"
        text description "CHECK length <= 4000"
        uuid crew_id FK "NULL"
        uuid assignee_user_id "NULL"
        varchar(24) status "CHECK OPEN, IN_PROGRESS, DONE_BY_ASSIGNEE, CLOSED, CANCELLED"
        date due_date "NULL"
        uuid created_by "NOT NULL"
        timestamptz marked_done_at "NULL"
        uuid closed_by "NULL"
        timestamptz closed_at "NULL"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        timestamptz deleted_at "soft delete"
        bigint version "optimistic lock"
    }
    progress_entry {
        uuid id PK "report_db"
        uuid site_id "NOT NULL"
        uuid author_id "NOT NULL"
        uuid client_entry_id UK "дедуплікація Background Sync"
        text body "CHECK length <= 5000"
        timestamptz client_created_at "час створення офлайн"
        timestamptz server_created_at "NOT NULL"
    }
    progress_media {
        uuid id PK "report_db"
        uuid site_id "NOT NULL"
        uuid uploader_id "NOT NULL"
        uuid entry_id FK "NULL до прив'язки"
        smallint position "CHECK 1..10, UK з entry_id"
        varchar(512) object_key UK "ключ MinIO"
        varchar(32) content_type "CHECK image/jpeg, image/png, image/webp"
        integer size_bytes "CHECK <= 10485760"
        char(64) sha256 "NOT NULL, hex"
        varchar(16) status "CHECK PENDING_UPLOAD, STORED, LINKED"
        timestamptz created_at "NOT NULL"
    }
    entry_view {
        uuid entry_id PK, FK "NOT NULL"
        uuid viewer_id PK "NOT NULL"
        timestamptz viewed_at "NOT NULL"
    }
    defect_report {
        uuid id PK "ai_db"
        uuid site_id "NOT NULL"
        uuid reporter_id "NOT NULL"
        uuid client_report_id UK "дедуплікація Background Sync"
        text description "CHECK length 10..4000"
        varchar(16) assessment_status "CHECK PENDING, ASSESSED, UNAVAILABLE, FAILED"
        smallint assessment_attempts "CHECK 0..10"
        timestamptz next_attempt_at "NULL"
        varchar(32) last_error_code "NULL"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "optimistic lock"
    }
    defect_recommendation {
        uuid id PK "ai_db"
        uuid defect_id FK "NOT NULL"
        varchar(64) model_id "NOT NULL"
        text recommendation_text "NOT NULL"
        varchar(16) suggested_severity "CHECK LOW, MEDIUM, HIGH, CRITICAL"
        boolean advisory "CHECK = true"
        char(64) prompt_sha256 "NOT NULL"
        integer latency_ms "NOT NULL"
        timestamptz created_at "NOT NULL"
    }
    push_subscription {
        uuid id PK "notification_db"
        uuid user_id "NOT NULL"
        text endpoint "NOT NULL"
        char(64) endpoint_sha256 UK "NOT NULL"
        varchar(128) p256dh "NOT NULL"
        varchar(32) auth_secret "NOT NULL"
        smallint consecutive_failures "DEFAULT 0"
        timestamptz last_success_at "NULL"
        timestamptz created_at "NOT NULL"
        timestamptz revoked_at "NULL"
    }
    notification_delivery {
        uuid id PK "notification_db"
        uuid subscription_id FK "NOT NULL"
        uuid event_id "UK з subscription_id"
        varchar(48) event_type "NOT NULL"
        varchar(16) status "CHECK SENT, FAILED, GONE"
        smallint http_status "NULL"
        timestamptz attempted_at "NOT NULL"
    }
```

`task` має обмеження `CHECK (num_nonnulls(crew_id, assignee_user_id) = 1)`: завдання призначається або бригаді, або виконавцю ([SRS-FUN-22](./srs.md#srs-fun-22)).

<a id="erd-common"></a>

### 2.7.6. Технічні таблиці подієвої інтеграції

Таблиці присутні в кожній БД доменного сервісу; `shedlock` — лише в attendance_db, order_db та ai_db, де виконуються планові завдання.

```mermaid
erDiagram
    outbox {
        uuid id PK "= eventId"
        varchar(64) aggregate_type "NOT NULL"
        uuid aggregate_id "ключ партиції Kafka"
        varchar(64) event_type "NOT NULL"
        smallint event_version "NOT NULL"
        jsonb payload "NOT NULL"
        jsonb headers "traceparent"
        timestamptz created_at "NOT NULL"
        timestamptz published_at "NULL = не опубліковано"
        smallint publish_attempts "DEFAULT 0"
    }
    processed_event {
        uuid event_id PK "NOT NULL"
        varchar(64) consumer_group PK "NOT NULL"
        timestamptz processed_at "TTL 7 діб"
    }
    shedlock {
        varchar(64) name PK "назва завдання"
        timestamptz lock_until "NOT NULL"
        timestamptz locked_at "NOT NULL"
        varchar(255) locked_by "pod name"
    }
```

<a id="redis-schema"></a>

### 2.7.7. Схема ключів Redis 7 (Key-Value)

```mermaid
classDiagram
    direction LR
    class ActiveSession {
        <<Hash>>
        key = att:session:active:USER_ID
        sessionId : uuid
        siteId : uuid
        checkInAt : epoch ms
        TTL = 12 год мінус тривалість сесії
    }
    class SitePositions {
        <<GEO Sorted Set>>
        key = att:geo:site:SITE_ID
        member = USER_ID
        score = geohash 52 bit
        GEOADD, GEOSEARCH
    }
    class PositionFreshness {
        <<Sorted Set>>
        key = att:geo:ts:SITE_ID
        member = USER_ID
        score = epoch ms останньої точки
        ZREMRANGEBYSCORE старше 180 с
    }
    class RateLimitBucket {
        <<String x2>>
        key = request_rate_limiter.USER_ID:ROUTE.tokens
        key = request_rate_limiter.USER_ID:ROUTE.timestamp
        TTL = 2 x replenish period
    }
    SitePositions ..> PositionFreshness : очищення застарілих
    ActiveSession ..> SitePositions : siteId
```

Redis не є джерелом істини: втрата даних Redis відновлюється з PostgreSQL (активні сесії) або наступним пакетом координат (позиції, ≤ 60 с). Політика витіснення — `volatile-ttl`; ключі без TTL відсутні, крім `att:geo:*`, які очищуються за `PositionFreshness`.

### 2.7.8. Специфікація таблиць

Технічні поля `created_at`, `updated_at`, `deleted_at`, `version` мають однакову семантику в усіх таблицях і в таблицях нижче не повторюються.

#### project_db

| Таблиця | Поле | Тип | Обмеження | Опис |
| --- | --- | --- | --- | --- |
| user_account | id | uuid | PK | Значення claim `sub` Keycloak |
| | email | citext | UNIQUE, NOT NULL | Регістронезалежний email |
| | platform_role | varchar(16) | CHECK (5 ролей) | Роль RBAC ([SRS-FUN-02](./srs.md#srs-fun-02)) |
| | status, blocked_at | varchar(16), timestamptz | CHECK ACTIVE/BLOCKED | Блокування акаунта ([SRS-FUN-04](./srs.md#srs-fun-04)) |
| site | customer_id | uuid | FK → user_account | Замовник об'єкта |
| | qr_ttl_default_min | smallint | CHECK 5..60 | TTL QR-сесії за замовчуванням ([SRS-FUN-06](./srs.md#srs-fun-06)) |
| | out_of_zone_threshold_min, immobility_threshold_min | smallint | CHECK | Пороги аномалій об'єкта ([SRS-FUN-13](./srs.md#srs-fun-13)) |
| geofence | boundary | geography(Polygon,4326) | NOT NULL, `ST_IsValid` | Полігон периметра ([SRS-FUN-07](./srs.md#srs-fun-07)) |
| | valid_from, valid_to | timestamptz | UNIQUE (site_id) WHERE valid_to IS NULL | Версіонування: одна чинна геозона на об'єкт, історія зберігається для перевірки минулих check-in |
| site_assignment | site_id, user_id | uuid | UNIQUE WHERE revoked_at IS NULL | Призначення користувача на об'єкт ([SRS-FUN-03](./srs.md#srs-fun-03)) |
| audit_log | (id, occurred_at) | bigint, timestamptz | PK, RANGE-партиції за місяцем | Append-only журнал ([SRS-FUN-05](./srs.md#srs-fun-05), [SRS-NFR-SEC-09](./srs.md#srs-nfr-sec-09)); `REVOKE UPDATE, DELETE` для сервісного користувача |
| | old_value, new_value | jsonb | NULL | Значення до та після зміни |

#### attendance_db

| Таблиця | Поле | Тип | Обмеження | Опис |
| --- | --- | --- | --- | --- |
| site_projection | site_id | uuid | PK | Локальна копія об'єкта з подій `SiteGeofenceUpdated` |
| | source_event_at | timestamptz | NOT NULL | Подія зі старішою міткою часу відкидається (захист від перевпорядкування) |
| assignment_projection | (site_id, user_id) | uuid | PK | Проєкція подій `UserAssigned` / `UserUnassigned` |
| user_status_projection | user_id, status | uuid, varchar(16) | PK | Проєкція подій `UserBlocked` / `UserUnblocked` |
| geo_consent | (user_id, policy_version) | uuid, varchar(16) | UNIQUE | Згода на обробку геоданих ([SRS-FUN-14](./srs.md#srs-fun-14)) |
| qr_session | token_hash | char(64) | UNIQUE | SHA-256 токена; сам токен повертається лише в API-відповіді |
| | expires_at | timestamptz | CHECK `expires_at - issued_at BETWEEN 5 AND 60 min` | TTL ([SRS-FUN-06](./srs.md#srs-fun-06)) |
| work_session | status | varchar(24) | UNIQUE (user_id) WHERE status = 'ACTIVE' | Інваріант однієї активної сесії ([SRS-FUN-08](./srs.md#srs-fun-08)) |
| | check_in_point, check_in_accuracy_m | geography(Point,4326), numeric(5,1) | NOT NULL, CHECK 0..50 | Координати та точність GPS ([SRS-FUN-07](./srs.md#srs-fun-07)) |
| | geofence_id | uuid | NOT NULL | Версія геозони, за якою виконано перевірку |
| | worked_seconds | integer | `GENERATED ALWAYS AS (extract(epoch FROM check_out_at - check_in_at)) STORED` | Відпрацьований час ([SRS-FUN-09](./srs.md#srs-fun-09)); похідне поле узгоджене за визначенням |
| | close_reason | varchar(16) | CHECK | USER, AUTO_12H ([SRS-FUN-10](./srs.md#srs-fun-10)), USER_BLOCKED ([SRS-FUN-04](./srs.md#srs-fun-04)) |
| location_sample | (session_id, recorded_at) | uuid, timestamptz | PK; RANGE-партиції за тиждень | Сирі координати ([SRS-FUN-11](./srs.md#srs-fun-11)); партиції старші 90 діб видаляються `DROP PARTITION` ([SRS-NFR-PRIV-02](./srs.md#srs-nfr-priv-02)); PK відкидає дублікати повторної відправки |
| anomaly | (session_id, type, started_at) | uuid, varchar(16), timestamptz | UNIQUE | Дедуплікація при повторних запусках `AnomalyDetectionJob` ([SRS-FUN-13](./srs.md#srs-fun-13)) |
| attendance_correction | усі поля | — | append-only | Ручна корекція прорабом ([SRS-FUN-05](./srs.md#srs-fun-05), [SRS-FUN-10](./srs.md#srs-fun-10)) |

#### order_db

| Таблиця | Поле | Тип | Обмеження | Опис |
| --- | --- | --- | --- | --- |
| catalog_item | sku | varchar(64) | UNIQUE | Артикул позиції каталогу |
| | reference_price, currency | numeric(14,2), char(3) | CHECK ≥ 0 | Довідкова ціна для формування заявки |
| material_request | status | varchar(32) | CHECK (9 значень) | Стан Saga ([SRS-FUN-18](./srs.md#srs-fun-18)) |
| | price_tolerance_pct | numeric(5,2) | CHECK 0..100, DEFAULT 5.00 | Поріг N % ([SRS-FUN-20](./srs.md#srs-fun-20)) |
| | decision_comment | varchar(1000) | CHECK (status <> 'REJECTED' OR decision_comment IS NOT NULL) | Коментар відхилення ([SRS-FUN-17](./srs.md#srs-fun-17)) |
| | version | bigint | NOT NULL | Значення `ETag`; `If-Match` при погодженні |
| material_request_item | (request_id, catalog_item_id) | uuid | UNIQUE | Одна позиція каталогу один раз у заявці |
| | unit_price_requested | numeric(14,2) | CHECK ≥ 0 | Ціна на момент створення заявки (історичне значення, не дублікат каталогу) |
| | quantity_discrepancy | numeric(12,3) | `GENERATED ALWAYS AS (quantity_accepted - quantity_requested) STORED` | Розбіжність «факт/заявка» ([SRS-FUN-21](./srs.md#srs-fun-21)) |
| supplier_order | (request_id, attempt) | uuid, smallint | UNIQUE; UNIQUE (request_id) WHERE status = 'PENDING' | Спроба замовлення; одночасно не більше одного активного замовлення |
| price_snapshot | (supplier_order_id, request_item_id) | uuid | PK | Снапшот ціни ([SRS-FUN-19](./srs.md#srs-fun-19)) |
| | deviation_pct | numeric(7,2) | NOT NULL | Обчислене відхилення, збережене як доказ рішення Saga |
| saga_instance | request_id | uuid | UNIQUE | Один екземпляр Saga на заявку |
| | step_deadline_at, step_attempt | timestamptz, smallint | CHECK step_attempt 0..3 | Тайм-аут і ліміт повторів кроку ([алгоритм 2.6.8](#algorithm-saga)) |
| request_status_history | — | — | append-only | Аудит переходів статусів заявки |
| idempotency_record | (user_id, idempotency_key) | uuid | PK | Ідемпотентність створення заявки ([SRS-FUN-16](./srs.md#srs-fun-16)) |
| | request_hash | char(64) | NOT NULL | Повтор ключа з іншим тілом → HTTP 422 `IDEMPOTENCY_KEY_REUSED` |

#### task_db, report_db, ai_db, notification_db

| Таблиця | Поле | Тип | Обмеження | Опис |
| --- | --- | --- | --- | --- |
| task | crew_id, assignee_user_id | uuid | CHECK num_nonnulls = 1 | Виконавець — бригада або користувач ([SRS-FUN-22](./srs.md#srs-fun-22)) |
| | status | varchar(24) | CHECK | `CLOSED` лише з `DONE_BY_ASSIGNEE` ([SRS-FUN-23](./srs.md#srs-fun-23)) |
| progress_media | (entry_id, position) | uuid, smallint | UNIQUE, CHECK 1..10 | Ліміт 10 зображень на рівні БД ([SRS-FUN-27](./srs.md#srs-fun-27)) |
| | status, entry_id | varchar(16), uuid | CHECK `(status = 'LINKED') = (entry_id IS NOT NULL AND position IS NOT NULL)` | Зображення резервується до створення запису прогресу (presigned URL, [2.5.6](#data-flows)); неприв'язані записи видаляються через 24 год |
| | size_bytes | integer | CHECK ≤ 10485760 | ≤ 10 МБ на файл |
| entry_view | (entry_id, viewer_id) | uuid | PK | Факт перегляду ([SRS-FUN-28](./srs.md#srs-fun-28)) |
| progress_entry, defect_report | client_entry_id, client_report_id | uuid | UNIQUE | Дедуплікація повторної відправки з офлайн-буфера ([SRS-FUN-30](./srs.md#srs-fun-30)) |
| defect_report | assessment_status | varchar(16) | CHECK | PENDING → ASSESSED / UNAVAILABLE → FAILED після 24 год ([SRS-FUN-24](./srs.md#srs-fun-24)) |
| defect_recommendation | advisory, model_id | boolean, varchar(64) | CHECK advisory = true | Позначка «Консультативна» та ідентифікатор моделі ([SRS-FUN-26](./srs.md#srs-fun-26)) |
| | prompt_sha256 | char(64) | NOT NULL | Хеш знеособленого запиту замість тексту з потенційними ПДн ([SRS-FUN-25](./srs.md#srs-fun-25)) |
| push_subscription | endpoint_sha256 | char(64) | UNIQUE | Унікальність endpoint довжиною до 2048 символів без індексу на `text` |
| notification_delivery | (event_id, subscription_id) | uuid | UNIQUE | Ідемпотентне надсилання ([SRS-FUN-29](./srs.md#srs-fun-29)) |

<a id="index-plan"></a>

### 2.7.9. План індексування

| БД | Індекс | Тип | Запит, що обслуговується |
| --- | --- | --- | --- |
| project_db | `geofence (site_id) WHERE valid_to IS NULL` | B-tree, UNIQUE, partial | Вибірка чинної геозони |
| project_db | `geofence USING gist (boundary)` | GiST | Перевірка перетину геозон суміжних об'єктів при збереженні |
| project_db | `site_assignment (user_id) WHERE revoked_at IS NULL` | B-tree, partial | Список об'єктів користувача |
| project_db | `audit_log (resource_type, resource_id, occurred_at DESC)` | B-tree | Історія змін ресурсу |
| project_db | `audit_log USING brin (occurred_at)` | BRIN | Діапазонні запити журналу; розмір індексу ≈ 0,01 % від B-tree |
| attendance_db | `work_session (user_id) WHERE status = 'ACTIVE'` | B-tree, UNIQUE, partial | [SRS-FUN-08](./srs.md#srs-fun-08); пошук активної сесії при промаху кешу |
| attendance_db | `work_session (check_in_at) WHERE status = 'ACTIVE'` | B-tree, partial | Автозакриття через 12 год ([SRS-FUN-10](./srs.md#srs-fun-10)) |
| attendance_db | `work_session (site_id, check_in_at DESC)` | B-tree | Табель об'єкта за період |
| attendance_db | `qr_session (token_hash)` | B-tree, UNIQUE | Перевірка токена при check-in |
| attendance_db | `location_sample` PK `(session_id, recorded_at)` у кожній партиції | B-tree | Трек сесії для `AnomalyDetectionJob`; partition pruning за `recorded_at` |
| attendance_db | `site_projection` — лише PK | B-tree | Геозона вибирається за `site_id`, `ST_Covers` виконується над одним полігоном; GiST не потрібен |
| order_db | `material_request (site_id, created_at DESC, id DESC)` | B-tree | Список заявок об'єкта без фільтра, keyset-пагінація ([API-REQ-03](#api-topology)) |
| order_db | `material_request (site_id, status, created_at DESC, id DESC)` | B-tree | Список заявок об'єкта з фільтром `status`, keyset-пагінація |
| order_db | `material_request (supplier_id, status)` | B-tree | Черга заявок постачальника |
| order_db | `saga_instance (step_deadline_at) WHERE status IN ('RUNNING','COMPENSATING')` | B-tree, partial | Пошук кроків із вичерпаним тайм-аутом |
| order_db | `supplier_order (request_id) WHERE status = 'PENDING'` | B-tree, UNIQUE, partial | Не більше одного активного замовлення |
| order_db | `catalog_item USING gin (name gin_trgm_ops)` | GIN (pg_trgm) | Пошук позиції каталогу за підрядком |
| order_db | `idempotency_record (expires_at)` | B-tree | Видалення записів старших 24 год |
| report_db | `progress_entry (site_id, server_created_at DESC)` | B-tree | Хронологічна стрічка ([SRS-FUN-28](./srs.md#srs-fun-28)) |
| report_db | `progress_media (created_at) WHERE status <> 'LINKED'` | B-tree, partial | Видалення неприв'язаних зображень старших 24 год |
| ai_db | `defect_report (next_attempt_at) WHERE assessment_status = 'UNAVAILABLE'` | B-tree, partial | Черга повторної LLM-оцінки ([алгоритм 2.6.9](#algorithm-llm)) |
| notification_db | `push_subscription (user_id) WHERE revoked_at IS NULL` | B-tree, partial | Адресати сповіщення |
| усі | `outbox (created_at) WHERE published_at IS NULL` | B-tree, partial | Вибірка `OutboxRelay` з `FOR UPDATE SKIP LOCKED`; індекс містить лише неопубліковані записи |
| усі | `processed_event (processed_at)` | B-tree | Видалення записів старших 7 діб ([SRS-NFR-REL-05](./srs.md#srs-nfr-rel-05)) |

Векторні індекси (HNSW, IVFFlat) не застосовуються: система не виконує семантичного пошуку, LLM використовується лише для генерації консультативної оцінки.

**Оцінка обсягу.** `location_sample`: 5000 сесій × 1 точка / 60 с × 8 год ≈ 2,4 млн рядків на добу; ≈ 110 Б на рядок з індексом → ≈ 0,26 ГБ/добу, ≈ 24 ГБ за 90 діб. Тижневі партиції (≈ 17 млн рядків) зберігають індекс PK у межах `shared_buffers` для поточного тижня; видалення застарілих даних виконується `DROP` партиції без `VACUUM`.

<a id="integration-audit"></a>

## 2.8. Інтеграційний аудит та висновок про готовність архітектури до реалізації

### 2.8.1. Об'єкт і метод аудиту

| Артефакт | Версія до аудиту | Версія після аудиту |
| --- | --- | --- |
| Схема даних ([2.7](#data-model)) | 1.0 | 1.1 |
| API-контракт ([openapi.yaml](./api/openapi.yaml)) | 1.0.0 | 1.1.0 |
| Алгоритми ([2.6](#algorithms)) | 1.0 | 1.0 (без змін) |
| [srs.md](./srs.md) | 1.0 | 1.1 |
| C4 Level 3 ([2.3](#diagram-level3)) | ЛР№5 | Оновлено опис ендпоінтів |

Метод: (1) самостійний контроль відповідності типів «поле API ↔ колонка БД» ([таблиця 2.5.4](#api-contracts)); (2) перехресний аудит ШІ-валідатором інтеграційної цілісності за трьома напрямами: API → БД, алгоритми → API/БД, артефакти → SRS/C4; (3) усунення розбіжностей у вихідних файлах; (4) повторна інструментальна перевірка: `redocly lint`, рендер усіх Mermaid-діаграм, перевірка якорів посилань `srs.md#…`.

### 2.8.2. Виявлені розбіжності та їх усунення

| № | Тип | Розбіжність | Виправлення | Файл |
| --- | --- | --- | --- | --- |
| M-1 | API → БД | `WorkSession.status` в API містив значення `OPEN`, у БД і алгоритмі 1 — `ACTIVE` | Enum API `WorkSessionStatus` = 4 значення CHECK-обмеження `work_session.status` | openapi.yaml |
| M-2 | API → БД | `deviationPct` в API — `number (float)`, у БД — `numeric(7,2)`: втрата точності при порівнянні з порогом | Рядок з 2 знаками після коми | openapi.yaml |
| M-3 | Алгоритм → API | Алгоритм 2 використовує поріг `N := R.price_tolerance_pct`, але API не повертав поріг, тому клієнт не міг пояснити причину `REAPPROVAL_REQUIRED` | Поле `priceTolerancePct` у `MaterialRequest`; `withinTolerance` у результаті підтвердження | openapi.yaml |
| M-4 | Алгоритм → API | Алгоритм 1 (крок 8) вимагає згоду на обробку геоданих, але API не мав операції надання згоди: сценарій check-in був недосяжний для нового користувача | Операція `grantGeoConsent` (`POST /me/geo-consents`) | openapi.yaml |
| M-5 | Алгоритм → БД | Алгоритм 2.6.8.2 оперує `step_attempt` і кроком `AWAIT_REAPPROVAL`; у схемі 1.0 поле мало назву `retry_count` без обмеження, а значення `AWAIT_REAPPROVAL` було відсутнє в CHECK | `saga_instance.step_attempt smallint CHECK 0..3`; `current_step` доповнено `AWAIT_REAPPROVAL` | 2_design.md (2.7.4) |
| M-6 | Артефакти → SRS | [SRS-FUN-18](./srs.md#srs-fun-18) перелічував 7 станів; API, БД і алгоритм 2 використовують 9 (`REJECTED`, `REAPPROVAL_REQUIRED`) | SRS-FUN-18 доповнено двома станами; [SRS-FUN-20](./srs.md#srs-fun-20) посилається на стан `REAPPROVAL_REQUIRED` | srs.md |
| M-7 | Артефакти → SRS | [SRS-NFR-QUAL-04](./srs.md#srs-nfr-qual-04) вимагав OpenAPI 3.1; контракт виконано у 3.0.3 | SRS-NFR-QUAL-04 змінено на OpenAPI 3.0.3: стабільна генерація Spring-стабів і TypeScript SDK `openapi-generator`, вимога методичних вказівок ЛР№6 | srs.md |
| M-8 | Артефакти → C4 L3 | Опис компонентів attendance-service ([2.3.3](#233-опис-компонентів)) містив шляхи `POST /attendance/check-in`, `/attendance/{sessionId}/locations` (дієслова в шляху) | Шляхи синхронізовано з контрактом: `POST /work-sessions`, `/work-sessions/{sessionId}/check-out`, `/work-sessions/{sessionId}/locations` | 2_design.md (2.3) |
| M-9 | Алгоритм → БД | Пакет координат може містити дві точки з однаковим `recordedAt`; PK `location_sample (session_id, recorded_at)` відхилив би весь пакет | INSERT … `ON CONFLICT DO NOTHING`; кількість відкинутих точок повертається в `LocationBatchResult.duplicates` | openapi.yaml, 2.7.8 |

Перевірені узгоджені елементи (без змін): ідентифікатори `uuid` в усіх шарах; час `date-time` ↔ `timestamptz`; `Money` ↔ `numeric(14,2)` (12 + 2 знаки); `Quantity` ↔ `numeric(12,3)` (9 + 3 знаки); `Idempotency-Key` ↔ `idempotency_record (user_id, idempotency_key)` зі строком 24 год ([SRS-FUN-16](./srs.md#srs-fun-16)); `ETag` ↔ `material_request.version`; коди 409 `ACTIVE_SESSION_EXISTS` ↔ частковий індекс `uq_work_session_active`; події алгоритмів (`CheckedIn`, `SupplierOrderConfirmed`, `SupplierOrderCancelled`, `MaterialRequestReapprovalRequested`, `MaterialRequestCancelled`, `DefectAssessed`, `DefectAssessmentFailed`) ↔ `outbox.event_type`; статуси `defect_report.assessment_status` ↔ алгоритм 3.

### 2.8.3. Production Readiness Report

| № | Критерій | Статус | Доказ |
| --- | --- | --- | --- |
| 1 | Кожне поле запитів і відповідей API має колонку-джерело з сумісним типом і розмірністю | Пройдено | [Таблиця 2.5.4](#api-contracts), M-1, M-2 |
| 2 | Кожен enum API збігається з CHECK-обмеженням БД | Пройдено | `WorkSessionStatus` (4), `MaterialRequestStatus` (9), `closeReason` (3) |
| 3 | Кожна сутність і атрибут, використані в алгоритмах, існують у схемі даних | Пройдено | M-5, M-9 |
| 4 | Кожен код помилки алгоритмів задокументовано в API (`ProblemCode`, відповіді 4xx/5xx) | Пройдено | 23 коди `ProblemCode` (контракт 1.2.0) |
| 5 | Кожен сценарій алгоритмів досяжний через API | Пройдено | M-4 |
| 6 | Інваріанти забезпечено на рівні БД, а не лише в коді | Пройдено | `uq_work_session_active`, `UNIQUE (request_id) WHERE status = 'PENDING'`, `CHECK num_nonnulls`, `position 1..10` |
| 7 | Цикли та повтори мають ліміт | Пройдено | `K_max` в алгоритмах 1–3, `A_max = 3`, `B = 100`, `T_total = 24` год |
| 8 | Зовнішні збої (БД, Redis, LLM API) мають визначену поведінку | Пройдено | Таблиці edge cases 2.6.7–2.6.9 |
| 9 | Схема безпеки описана в контракті | Пройдено | `bearerAuth` (JWT RS256), `oidc`, `x-roles`, 401/403 |
| 10 | Контракт синтаксично валідний і придатний до генерації стабів | Пройдено | `redocly lint`: 0 помилок, 0 попереджень |
| 11 | SRS, C4 та ADR не суперечать деталізованим специфікаціям | Пройдено | M-6, M-7, M-8 |
| 12 | Контракти Kafka-подій формалізовано | Відкладено | AsyncAPI 3.0 — етап 5 календарного плану; поля подій визначено таблицею `outbox` |

**Висновок.** Критичних блокерів (showstoppers) не виявлено. Дев'ять розбіжностей (M-1 – M-9) усунено у вихідних файлах до злиття; схема даних, API-контракт і алгоритми узгоджені за сутностями, типами, станами та кодами помилок. Специфікації Розділу 2 придатні до передачі в реалізацію (Розділ 3) з такими контрольованими ризиками:

| Ризик | Захід |
| --- | --- |
| Відсутність AsyncAPI-контракту подій | Формалізувати до початку реалізації споживачів; Pact message-тести ([SRS-NFR-QUAL-03](./srs.md#srs-nfr-qual-03)) |
| Обсяг `location_sample` ≈ 24 ГБ за 90 діб при максимальному навантаженні | Тижневі партиції, `DROP` старших 90 діб; PVC PostgreSQL ≥ 50 ГіБ у staging |
| Детекція ПДн у тексті дефекту регулярними виразами не покриває всі форми запису ПІБ | Тестовий набір із 50 текстів ([SRS-FUN-25](./srs.md#srs-fun-25)); розширення словником користувачів об'єкта |

### 2.8.4. Повторна верифікація після консолідації розділу

Під час підготовки підрозділів 2.1, 2.4, 2.5.5 – 2.5.7 і 2.6 внесено зміни, що впливають на інтеграцію артефактів. Кожну зміну повторно звірено з контрактом, схемою даних і алгоритмами.

| № | Тип | Розбіжність | Виправлення | Файл |
| --- | --- | --- | --- | --- |
| M-10 | API → БД | Маршрут `createProgressMediaUploadUrls` резервує зображення до створення запису прогресу, а `progress_media.entry_id` мав `NOT NULL` | `entry_id`, `position` — NULL до прив'язки; статус `LINKED`; CHECK узгодженості; частковий індекс видалення неприв'язаних зображень | 2_design.md (2.7.5, 2.7.8, 2.7.9) |
| M-11 | API → БД | `sha256` в API — base64 (формат `x-amz-checksum-sha256`), у БД — `char(64)` hex | Перетворення в report-service; правило внесено в таблицю 2.5.4 | 2_design.md (2.5.4) |
| M-12 | API → БД | Список заявок без фільтра статусу не обслуговується індексом `(site_id, status, created_at DESC)` | Два індекси keyset-пагінації: `(site_id, created_at DESC, id DESC)` і `(site_id, status, created_at DESC, id DESC)` | 2_design.md (2.7.9) |
| M-13 | Алгоритм → API | Крок 3 алгоритму 2.6.8.1 повертав 403 для чужого замовлення; контракт 1.2.0 вимагає 404 для ресурсів поза доступом користувача (BOLA) | Крок 3 і блок-схему змінено на 404 `NOT_FOUND` | 2_design.md (2.6.8.1) |
| M-14 | Артефакти → SRS | Правило блокування акаунта: проєкцію блокувань мав лише attendance-service, тому інші сервіси приймали чинний access-токен до 15 хв, що суперечить [SRS-FUN-04](./srs.md#srs-fun-04) (≤ 60 с) | Кожен доменний сервіс споживає `UserBlocked`; `SiteAccessGuard` відхиляє запити заблокованого користувача | 2_design.md (2.1.5, 2.4.2) |

Повторна інструментальна перевірка: `redocly lint` контракту 1.2.0 — 0 помилок, 0 попереджень; матриця маршрутів 2.5.5 і таблиця операцій 2.5.2 звірені з контрактом скриптом (13 / 13 операцій, коди відповідей і ролі збігаються); усі діаграми Mermaid розділу відрендерено без помилок; `markdownlint-cli2` — 0 порушень. Критерій 4 Production Readiness Report оновлено: 23 коди `ProblemCode`. Висновок 2.8.3 залишається чинним.

<a id="chapter2-conclusions"></a>

## Висновки до розділу 2

Архітектуру системи Bricklayers виведено з вимірюваних нефункціональних вимог SRS, а не з популярності стилю. Визначальним драйвером є потік геокоординат (≈ 84 запити/с за 5000 активних сесій) та ізоляція відмови зовнішнього LLM API від обліку робочого часу. Обрано подієво-керовану мікросервісну архітектуру із сімома доменними сервісами та правилом «синхронний виклик лише на межі системи, між сервісами — події Apache Kafka через Transactional Outbox». Сервіси зі складними інваріантами побудовано за Clean Architecture з перевіркою правила залежностей у CI; для CRUD-сервісів застосовано спрощену тришарову структуру. Ціна рішення — eventual consistency, експлуатаційна складність, спільний кластер PostgreSQL — зафіксована явно разом із механізмами компенсації та бюджетом ресурсів dev-кластера (≈ 6,65 vCPU / 13,1 GiB з 8 / 16).

Структуру системи формалізовано на трьох рівнях C4 Model, поведінку — діаграмою прецедентів UML (9 акторів, 28 прецедентів) і специфікаціями трьох транзакційних прецедентів з розділенням передумов на продуктові та інфраструктурні, 9 альтернативними потоками і 7 сценаріями технічних збоїв з відкатом транзакцій. Контракт OpenAPI 3.0.3 (13 операцій, 23 коди помилок RFC 9457) доповнено топологічною матрицею маршрутів, звіреною з контрактом автоматично, і трьома наскрізними потоками даних з мережевими інваріантами: ліміт тіла 64 KiB, курсорна пагінація, same-origin CORS, presigned URL для файлів. Контур Application Security специфікує механізми для всіх десяти ризиків OWASP API Security Top 10 (2023) з чисельними параметрами: Argon2id, RS256 з ротацією ключів, RBAC і ABAC з відповіддю 404 для чужих ресурсів, DTO без серверних полів, параметризовані запити, rate limiting на чотирьох рівнях, append-only audit trail.

Моделі даних (7 логічних БД, 32 доменні та 3 технічні таблиці, 24 індекси, схема ключів Redis), алгоритми критичних вузлів і API-контракт пройшли два цикли інтеграційного аудиту: 14 розбіжностей (M-1 – M-14) усунено, контрольовані ризики задокументовано. Кожен підрозділ пройшов краш-тест ШІ-рецензентом з протоколом у блоках AI Insights, а якість Markdown-джерел контролює автоматичний конвеєр markdownlint у GitHub Actions. Архітектурне ядро кваліфікаційної роботи готове до реалізації в Розділі 3; відкритим залишається лише формалізація контрактів подій AsyncAPI 3.0 на етапі 5 календарного плану.

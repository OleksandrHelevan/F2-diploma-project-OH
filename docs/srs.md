# Software Requirements Specification (SRS) — Bricklayers

| Атрибут | Значення |
| --- | --- |
| Система | Bricklayers — розподілена платформа управління будівельним проєктом (PWA) |
| Стандарт | ISO/IEC/IEEE 29148:2018 (Software Requirements Specification) |
| Версія | 1.2 (07.12.2026: трасування вимог на контур безпеки, топологію API і прецеденти; номери підрозділів узгоджено з консолідованим Розділом 2). Попередня: 1.1 (24.11.2026: SRS-FUN-18, SRS-FUN-20, SRS-NFR-QUAL-04 узгоджено за результатами [інтеграційного аудиту](./2_design.md#integration-audit)) |
| Статус | Approved |
| Дата | 10.11.2026 |
| Автор | Гелеван О. В. |
| Пов'язані документи | [Розділ 1. Аналіз](./1_analysis.md), [Розділ 2. Проєктування](./2_design.md), [ADR-001](./adr/0001-choice-of-technology.md), [OpenAPI](./api/openapi.yaml) |

## 1. Вступ

### 1.1. Призначення документа

Документ фіксує контракт вимог до системи Bricklayers і є джерелом для проєктування архітектури (C4 Model, ADR), розроблення тестів та інструментального аудиту якості. Кожна вимога має унікальний ідентифікатор, атомарна та верифікована методом, наведеним у розділі 5.

### 1.2. Конвенції

- **«повинна»** — обов'язкова вимога, невиконання якої означає невідповідність системи контракту.
- **Пріоритет** за MoSCoW: **M** (Must), **S** (Should), **C** (Could).
- **Методи верифікації** за ISO/IEC/IEEE 29148: **T** — тест, **A** — аналіз, **I** — інспекція, **D** — демонстрація.
- Формат ідентифікаторів: `SRS-FUN-NN` (функціональні), `SRS-NFR-<КАТЕГОРІЯ>-NN` (нефункціональні), `SRS-CON-NN` (обмеження).

## 2. System Context (Контекст системи)

### 2.1. Межі системи (Scope)

Bricklayers автоматизує три облікові контури будівельного об'єкта: присутність і робочий час персоналу з геопросторовою верифікацією, життєвий цикл заявок на матеріали, хід робіт і дефекти. Система складається з PWA-клієнта, API Gateway, Identity Provider, семи доменних сервісів, брокера подій Apache Kafka та сховищ даних і розгортається в одному кластері Kubernetes.

**Входить у межі:** керування акаунтами й ролями; об'єкти та геозони; QR-сесії та check-in/check-out; потік геокоординат і детекція аномалій; заявки на матеріали (Saga); завдання; записи прогресу; звіти про дефекти з консультативною LLM-оцінкою; push-сповіщення.

**Не входить у межі:** нарахування заробітної плати та бухгалтерський облік; складський облік постачальника; BIM-моделювання; платіжні операції; нативні мобільні застосунки.

### 2.2. Користувачі

| Роль | Канал доступу | Ключові повноваження |
| --- | --- | --- |
| Суперадміністратор | PWA (desktop) | Керування акаунтами, ролями, об'єктами, геозонами, перегляд audit trail |
| Замовник | PWA | Погодження/відхилення заявок, перегляд стрічки прогресу та карти присутності |
| Прораб | PWA (mobile) | Генерація QR-сесій, формування заявок, призначення та закриття завдань, записи прогресу |
| Будівельник | PWA (mobile) | Check-in/check-out, передача геокоординат, виконання завдань, звіти про дефекти |
| Постачальник | PWA | Підтвердження замовлення та ціни, фіксація відвантаження |

### 2.3. Зовнішні інтерфейси

| Зовнішня система | Протокол | Напрям | Дані | Поведінка при відмові |
| --- | --- | --- | --- | --- |
| Google Gemini API | HTTPS / REST, API key | Вихідний | Знеособлений текст опису дефекту | Звіт зберігається без оцінки ([SRS-FUN-24](#srs-fun-24)) |
| OpenStreetMap Tile Service | HTTPS / XYZ tiles | Вихідний (з браузера) | Растрові тайли | Карта без підкладки, позиції відображаються |
| Web Push Service (FCM, Mozilla Autopush) | HTTPS / Web Push (RFC 8030), VAPID (RFC 8292) | Вихідний | Зашифроване push-повідомлення | Повтор доставки, далі DLQ ([SRS-NFR-REL-04](#srs-nfr-rel-04)) |
| SMTP Relay | SMTP / STARTTLS, порт 587 | Вихідний | Листи-запрошення, скидання пароля | Повтор надсилання засобами Identity Provider |

### 2.4. Обмеження та припущення

| ID | Обмеження |
| --- | --- |
| <a id="srs-con-01"></a>SRS-CON-01 | Система розгортається в одному кластері Kubernetes в одному регіоні; середовище розробки — minikube. Мультирегіональна реплікація не передбачена. |
| <a id="srs-con-02"></a>SRS-CON-02 | Web Geolocation API доступний лише в захищеному контексті (HTTPS) і після явного дозволу користувача. |
| <a id="srs-con-03"></a>SRS-CON-03 | Публічний тайловий сервер OpenStreetMap обмежує інтенсивне використання (Tile Usage Policy); для промислового навантаження потрібен власний або комерційний тайловий сервер. |
| <a id="srs-con-04"></a>SRS-CON-04 | Gemini API має квоти запитів на хвилину; використовується рівень доступу, умови якого виключають використання даних запитів для навчання моделі. |
| <a id="srs-con-05"></a>SRS-CON-05 | Стек реалізації: Java 21, Spring Boot 3.4, React 18 (TypeScript), PostgreSQL 16 + PostGIS 3.4, Redis 7, Apache Kafka 3.8 (KRaft), Keycloak 26. |

## 3. Functional Requirements (Функціональні вимоги)

### 3.1. Автентифікація, доступ і акаунти

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-01"></a>SRS-FUN-01 | Система повинна автентифікувати користувачів за OAuth 2.0 Authorization Code Flow з PKCE (OpenID Connect) і видавати access-токени JWT, підписані алгоритмом RS256. | M | Core Feature 1 |
| <a id="srs-fun-02"></a>SRS-FUN-02 | Система повинна авторизувати кожен API-запит за роллю користувача (одна з п'яти ролей RBAC) на рівні API Gateway та на рівні сервісу-власника ресурсу. | M | Core Feature 1 |
| <a id="srs-fun-03"></a>SRS-FUN-03 | Система повинна перевіряти належність запитуваного ресурсу до об'єкта, на який призначено користувача, та повертати HTTP 403 у разі невідповідності. | M | Core Feature 1 |
| <a id="srs-fun-04"></a>SRS-FUN-04 | Система повинна за командою суперадміністратора блокувати акаунт, відкликати всі refresh-токени та закривати активні робочі сесії користувача протягом ≤ 60 с. | M | Core Feature 1 |
| <a id="srs-fun-05"></a>SRS-FUN-05 | Система повинна записувати в audit trail кожну зміну ролі, блокування акаунта та ручну корекцію запису присутності з атрибутами: ініціатор, дія, ресурс, час UTC, попереднє і нове значення. | M | Core Feature 1 |

### 3.2. Облік робочого часу та геолокація

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-06"></a>SRS-FUN-06 | Система повинна генерувати для прораба QR-сесію, прив'язану до одного об'єкта, з терміном дії, що конфігурується в межах 5–60 хв (за замовчуванням 15 хв). | M | Core Feature 2 |
| <a id="srs-fun-07"></a>SRS-FUN-07 | Система повинна приймати check-in лише за умови чинного токена QR-сесії та належності координат пристрою полігону геозони об'єкта з урахуванням заявленої точності GPS ≤ 50 м. | M | Core Feature 2 |
| <a id="srs-fun-08"></a>SRS-FUN-08 | Система повинна гарантувати на рівні сховища не більше однієї активної робочої сесії на користувача. | M | Core Feature 2 |
| <a id="srs-fun-09"></a>SRS-FUN-09 | Система повинна обчислювати відпрацьований час як інтервал між check-in і check-out. | M | Core Feature 2 |
| <a id="srs-fun-10"></a>SRS-FUN-10 | Система повинна автоматично закривати робочу сесію без check-out через 12 год зі статусом «Потребує підтвердження прорабом». | M | Core Feature 2 |
| <a id="srs-fun-11"></a>SRS-FUN-11 | Система повинна приймати пакети геокоординат активної сесії з інтервалом 60 с і зберігати поточну позицію учасника в Redis GEO. | M | Core Feature 3 |
| <a id="srs-fun-12"></a>SRS-FUN-12 | Система повинна відображати прорабу та замовнику поточні позиції учасників активних сесій об'єкта на карті з періодом оновлення ≤ 60 с. | S | Core Feature 3 |
| <a id="srs-fun-13"></a>SRS-FUN-13 | Система повинна детектувати аномалії «вихід за геозону» та «відсутність зміни координат понад поріг» за порогами, що конфігуруються на рівні об'єкта, і публікувати подію `AnomalyDetected` без зміни запису присутності. | M | Core Feature 3 |
| <a id="srs-fun-14"></a>SRS-FUN-14 | Система повинна вимагати явну згоду на обробку геоданих перед першим check-in і зберігати версію та час надання згоди. | M | Gap Analysis (ШІ-аудит) |

### 3.3. Заявки на матеріали

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-15"></a>SRS-FUN-15 | Система повинна дозволяти прорабу створювати заявку на матеріали з позиціями каталогу, кількістю та бажаною датою поставки. | M | Core Feature 4 |
| <a id="srs-fun-16"></a>SRS-FUN-16 | Система повинна обробляти повторний запит на створення заявки з тим самим заголовком `Idempotency-Key` протягом 24 год без створення дубліката. | M | Gap Analysis (ШІ-аудит) |
| <a id="srs-fun-17"></a>SRS-FUN-17 | Система повинна дозволяти замовнику погодити або відхилити заявку з обов'язковим коментарем при відхиленні. | M | Core Feature 4 |
| <a id="srs-fun-18"></a>SRS-FUN-18 | Система повинна координувати життєвий цикл погодженої заявки оркестрованою Saga зі станами «Створено → Погоджено → Передано постачальнику → Підтверджено → Прийнято / Прийнято з розбіжністю», термінальними станами «Відхилено» (рішення замовника щодо нової заявки) і «Скасовано» та станом «Потребує повторного погодження» після компенсації (`CREATED`, `APPROVED`, `SENT_TO_SUPPLIER`, `CONFIRMED`, `ACCEPTED`, `ACCEPTED_WITH_DISCREPANCY`, `REJECTED`, `CANCELLED`, `REAPPROVAL_REQUIRED`). | M | Core Feature 4 |
| <a id="srs-fun-19"></a>SRS-FUN-19 | Система повинна фіксувати снапшот ціни кожної позиції на момент підтвердження замовлення постачальником. | M | Core Feature 4 |
| <a id="srs-fun-20"></a>SRS-FUN-20 | Система повинна переводити заявку в стан «Потребує повторного погодження» (`REAPPROVAL_REQUIRED`), якщо підтверджена ціна відхиляється від ціни заявки більш ніж на N % (за замовчуванням 5 %), виконуючи компенсуючу транзакцію скасування замовлення. | M | Core Feature 4 |
| <a id="srs-fun-21"></a>SRS-FUN-21 | Система повинна реєструвати при прийманні фактичну кількість кожної позиції та розбіжність «факт/заявка». | M | Core Feature 4 |

### 3.4. Завдання

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-22"></a>SRS-FUN-22 | Система повинна дозволяти прорабу створювати завдання та призначати його бригаді або окремому виконавцю в межах об'єкта. | M | Core Feature 5 |
| <a id="srs-fun-23"></a>SRS-FUN-23 | Система повинна переводити завдання в статус «Закрито» лише після підтвердження прорабом виконання, позначеного виконавцем. | M | Core Feature 5 |

### 3.5. Дефекти та консультативна LLM-оцінка

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-24"></a>SRS-FUN-24 | Система повинна зберігати звіт про дефект незалежно від доступності LLM API і позначати його статусом «Оцінка недоступна» з повторною спробою оцінки протягом 24 год. | M | Core Feature 6 |
| <a id="srs-fun-25"></a>SRS-FUN-25 | Система повинна видаляти з тексту запиту до LLM API персональні дані (ПІБ, номери телефонів, email, координати) перед відправленням. | M | Gap Analysis (ШІ-аудит) |
| <a id="srs-fun-26"></a>SRS-FUN-26 | Система повинна зберігати кожну LLM-рекомендацію в історії дефекту з позначкою «Консультативна» та ідентифікатором моделі. | M | Core Feature 6 |

### 3.6. Звітність і сповіщення

| ID | Вимога | Пріоритет | Джерело (ЛР№4) |
| --- | --- | --- | --- |
| <a id="srs-fun-27"></a>SRS-FUN-27 | Система повинна дозволяти прорабу публікувати запис прогресу з текстом і до 10 зображень розміром ≤ 10 МБ кожне з часовою позначкою сервера. | M | Core Feature 7 |
| <a id="srs-fun-28"></a>SRS-FUN-28 | Система повинна відображати замовнику записи прогресу об'єкта в хронологічному порядку та фіксувати факт перегляду кожного запису. | M | Core Feature 7 |
| <a id="srs-fun-29"></a>SRS-FUN-29 | Система повинна надсилати push-сповіщення адресатам за доменними подіями: зміна статусу заявки, призначення завдання, аномалія присутності, новий запис прогресу. | M | Core Feature 7 |
| <a id="srs-fun-30"></a>SRS-FUN-30 | PWA-клієнт повинен буферизувати записи прогресу та звіти про дефекти за відсутності мережі й надсилати їх після відновлення з'єднання (Background Sync). | S | Gap Analysis (ШІ-аудит) |

## 4. Non-Functional Requirements (Нефункціональні вимоги)

### 4.1. Продуктивність (PERF)

| ID | Метрика | Цільове значення | Умови вимірювання |
| --- | --- | --- | --- |
| <a id="srs-nfr-perf-01"></a>SRS-NFR-PERF-01 | Latency p95 операцій читання через API Gateway | ≤ 200 мс | 500 RPS протягом 10 хв, частка помилок < 0,5 % |
| <a id="srs-nfr-perf-02"></a>SRS-NFR-PERF-02 | Latency p95 операцій запису (check-in, створення заявки) | ≤ 400 мс | 100 RPS протягом 10 хв |
| <a id="srs-nfr-perf-03"></a>SRS-NFR-PERF-03 | Піковий сценарій check-in | 300 check-in за 5 хв: p95 ≤ 400 мс, помилки < 1 % | Профіль ранкового піку |
| <a id="srs-nfr-perf-04"></a>SRS-NFR-PERF-04 | Прийом пакетів геокоординат | ≥ 100 запитів/с, p95 ≤ 150 мс | 5000 сесій × 1 пакет / 60 с ≈ 84 запити/с + 20 % резерву |
| <a id="srs-nfr-perf-05"></a>SRS-NFR-PERF-05 | Пошук активної сесії в Redis, p99 | ≤ 10 мс | Під навантаженням SRS-NFR-PERF-04 |
| <a id="srs-nfr-perf-06"></a>SRS-NFR-PERF-06 | Затримка «commit події → передача у Web Push Service», p95 | ≤ 2 с | Без урахування латентності зовнішнього push-сервісу |
| <a id="srs-nfr-perf-07"></a>SRS-NFR-PERF-07 | Largest Contentful Paint PWA | ≤ 2,5 с | Lighthouse, мобільний профіль, емуляція 4G |

### 4.2. Масштабованість (SCAL)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-scal-01"></a>SRS-NFR-SCAL-01 | Одночасні активні робочі сесії | ≥ 5000 |
| <a id="srs-nfr-scal-02"></a>SRS-NFR-SCAL-02 | Горизонтальне автомасштабування attendance-service та API Gateway | HPA: 2–10 реплік, поріг CPU 70 %, досягнення цільової кількості реплік ≤ 3 хв |

### 4.3. Надійність і відмовостійкість (REL)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-rel-01"></a>SRS-NFR-REL-01 | Доступність (SLI: частка відповідей API Gateway без 5xx) | SLO 99,5 % за календарний місяць (бюджет помилок ≈ 3 год 39 хв) |
| <a id="srs-nfr-rel-02"></a>SRS-NFR-REL-02 | RPO / RTO PostgreSQL | ≤ 15 хв / ≤ 60 хв (WAL-архівація, щоденний базовий бекап, streaming-репліка) |
| <a id="srs-nfr-rel-03"></a>SRS-NFR-REL-03 | Гарантії Apache Kafka | replication factor 3, `min.insync.replicas` 2, `acks=all`, ідемпотентний producer |
| <a id="srs-nfr-rel-04"></a>SRS-NFR-REL-04 | Обробка невдалих подій | 5 спроб з експоненційною затримкою 1–16 с, далі DLQ-топік і алерт |
| <a id="srs-nfr-rel-05"></a>SRS-NFR-REL-05 | Ідемпотентність споживачів | Повторна доставка події з тим самим `eventId` не змінює стан (таблиця оброблених подій, TTL 7 діб) |
| <a id="srs-nfr-rel-06"></a>SRS-NFR-REL-06 | Захист виклику LLM API | Timeout 15 с; Retry 2 з експоненційною затримкою; Circuit Breaker відкривається при ≥ 50 % помилок у вікні 20 викликів, пауза 30 с; Bulkhead ≤ 10 паралельних викликів |
| <a id="srs-nfr-rel-07"></a>SRS-NFR-REL-07 | Оновлення без простою | Rolling update з `maxUnavailable: 0`, readiness/liveness probes, graceful shutdown ≤ 30 с |

### 4.4. Безпека (SEC)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-sec-01"></a>SRS-NFR-SEC-01 | Токени | JWT RS256; access-токен 15 хв; refresh-токен 7 діб з ротацією та детекцією повторного використання |
| <a id="srs-nfr-sec-02"></a>SRS-NFR-SEC-02 | Паролі та транспорт | Argon2id; зовнішній трафік TLS ≥ 1.2 (ціль 1.3), HSTS `max-age` ≥ 31536000 |
| <a id="srs-nfr-sec-03"></a>SRS-NFR-SEC-03 | Rate limiting на API Gateway | 20 запитів/с на користувача (burst 40); check-in — 5 спроб/хв; LLM-оцінка — 10 запитів/хв; перевищення — HTTP 429 з `Retry-After` |
| <a id="srs-nfr-sec-04"></a>SRS-NFR-SEC-04 | Вразливості коду та залежностей | 0 вразливостей рівня Critical/High перед злиттям у `main` |
| <a id="srs-nfr-sec-05"></a>SRS-NFR-SEC-05 | Вразливості образів контейнерів | 0 вразливостей рівня HIGH/CRITICAL з наявним виправленням |
| <a id="srs-nfr-sec-06"></a>SRS-NFR-SEC-06 | Секрети | Відсутність секретів у Git та образах; зберігання в Kubernetes Secrets (Sealed Secrets) |
| <a id="srs-nfr-sec-07"></a>SRS-NFR-SEC-07 | Відповідність OWASP | OWASP ASVS 4.0 рівень 2 для розділів V2 (автентифікація), V3 (сесії), V4 (контроль доступу); DAST — 0 знахідок рівня High |
| <a id="srs-nfr-sec-08"></a>SRS-NFR-SEC-08 | Мережева ізоляція | Kubernetes NetworkPolicy за принципом default deny; дозволено лише зв'язки з діаграми C4 Level 2 |
| <a id="srs-nfr-sec-09"></a>SRS-NFR-SEC-09 | Незмінність audit trail | Append-only таблиця без права UPDATE/DELETE для сервісного користувача, зберігання ≥ 1 рік |

### 4.5. Захист персональних даних (PRIV)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-priv-01"></a>SRS-NFR-PRIV-01 | Мінімізація збору геоданих | Координати передаються лише в інтервалі check-in–check-out; клієнт зупиняє `watchPosition` після check-out |
| <a id="srs-nfr-priv-02"></a>SRS-NFR-PRIV-02 | Строк зберігання сирих координат | ≤ 90 діб, далі видалення плановим завданням (агрегати присутності зберігаються) |
| <a id="srs-nfr-priv-03"></a>SRS-NFR-PRIV-03 | Права суб'єкта даних | Експорт персональних даних у JSON та знеособлення за запитом протягом ≤ 30 діб, крім даних з обов'язковим строком зберігання |
| <a id="srs-nfr-priv-04"></a>SRS-NFR-PRIV-04 | Оцінка впливу | DPIA (ст. 35 GDPR) до промислового запуску; відповідність ЗУ «Про захист персональних даних» |
| <a id="srs-nfr-priv-05"></a>SRS-NFR-PRIV-05 | Персональні дані в логах | Логи не містять координат, токенів і персональних даних (маскування на рівні логера) |

### 4.6. Спостережуваність (OBS)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-obs-01"></a>SRS-NFR-OBS-01 | Метрики | RED-метрики кожного endpoint; scrape-інтервал 15 с |
| <a id="srs-nfr-obs-02"></a>SRS-NFR-OBS-02 | Логи | Структуровані JSON-логи з `trace_id` і `span_id`; централізоване зберігання 14 діб |
| <a id="srs-nfr-obs-03"></a>SRS-NFR-OBS-03 | Трасування | W3C Trace Context через API Gateway і заголовки Kafka; семплювання 10 % та 100 % трас з помилками |
| <a id="srs-nfr-obs-04"></a>SRS-NFR-OBS-04 | Алертинг | Multi-window burn-rate алерти для SRS-NFR-REL-01; алерт на кожне повідомлення в DLQ |

### 4.7. Якість і супровід (QUAL)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-qual-01"></a>SRS-NFR-QUAL-01 | Покриття коду | ≥ 80 % рядків у доменних сервісах, ≥ 70 % у PWA |
| <a id="srs-nfr-qual-02"></a>SRS-NFR-QUAL-02 | Статичний аналіз | SonarQube Quality Gate: Passed; 0 issues рівня Blocker/Critical |
| <a id="srs-nfr-qual-03"></a>SRS-NFR-QUAL-03 | Контракти | 100 % міжсервісних REST- та Kafka-контрактів покрито consumer-driven тестами |
| <a id="srs-nfr-qual-04"></a>SRS-NFR-QUAL-04 | Документація API | OpenAPI 3.0.3 для REST ([api/openapi.yaml](./api/openapi.yaml), `redocly lint` без помилок), AsyncAPI 3.0 для Kafka-топіків; серверні стаби та клієнтський SDK генеруються в CI |

### 4.8. Інфраструктура (INFRA)

| ID | Метрика | Цільове значення |
| --- | --- | --- |
| <a id="srs-nfr-infra-01"></a>SRS-NFR-INFRA-01 | Контейнеризація | Docker-образи на базі JRE 21 / distroless, запуск від non-root користувача |
| <a id="srs-nfr-infra-02"></a>SRS-NFR-INFRA-02 | Ресурси | `requests` і `limits` CPU/RAM для кожного контейнера; сукупний запит кластера dev ≤ 8 vCPU / 16 GiB |
| <a id="srs-nfr-infra-03"></a>SRS-NFR-INFRA-03 | Розгортання | Helm-чарти; середовища dev (minikube) і staging |
| <a id="srs-nfr-infra-04"></a>SRS-NFR-INFRA-04 | CI/CD | GitHub Actions: build → test → SonarQube → Trivy → push → deploy; тривалість ≤ 15 хв |
| <a id="srs-nfr-infra-05"></a>SRS-NFR-INFRA-05 | Сумісність клієнта | Chrome/Edge ≥ 120, Firefox ≥ 120, Safari iOS ≥ 16.4 (Web Push для встановленої PWA) |

## 5. Verification Criteria (Критерії верифікації)

| Вимоги | Метод | Інструмент | Критерій проходження | Етап |
| --- | --- | --- | --- | --- |
| [SRS-FUN-01](#srs-fun-01), [SRS-NFR-SEC-01](#srs-nfr-sec-01) | T | Spring Security Test, Testcontainers (Keycloak), OWASP ZAP | Токен без підпису / з `alg: none` / прострочений відхиляється з HTTP 401; повторне використання refresh-токена відкликає сімейство токенів | CI, integration |
| [SRS-FUN-02](#srs-fun-02), [SRS-FUN-03](#srs-fun-03) | T | JUnit 5, MockMvc, Postman/Newman | Матриця «роль × endpoint» і IDOR-сценарії повертають очікувані 200/403 | CI, integration |
| [SRS-FUN-04](#srs-fun-04) | T | Testcontainers (Keycloak, Kafka) | Після блокування refresh повертає 400 `invalid_grant`, активна сесія закрита ≤ 60 с | CI, integration |
| [SRS-FUN-07](#srs-fun-07) | T | JUnit 5, Testcontainers (PostGIS), параметризовані GeoJSON-фікстури | Точки всередині, на межі, ззовні та з точністю > 50 м класифікуються коректно | CI, integration |
| [SRS-FUN-08](#srs-fun-08) | T | JUnit 5, Testcontainers, 50 паралельних потоків | Рівно одна активна сесія; решта запитів — HTTP 409 | CI, integration |
| [SRS-FUN-16](#srs-fun-16), [SRS-NFR-REL-05](#srs-nfr-rel-05) | T | JUnit 5, Testcontainers (Kafka) | Повторний запит / подія не створює дубліката запису | CI, integration |
| [SRS-FUN-18](#srs-fun-18)–[SRS-FUN-20](#srs-fun-20) | T | JUnit 5 (тести скінченного автомата), Testcontainers | Усі дозволені переходи виконуються, заборонені відхиляються; компенсація відновлює узгоджений стан | CI, integration |
| [SRS-FUN-24](#srs-fun-24), [SRS-NFR-REL-06](#srs-nfr-rel-06) | T | WireMock (затримки, 5xx), Resilience4j metrics | При 100 % помилок Circuit Breaker переходить в OPEN; звіт збережено зі статусом «Оцінка недоступна» | CI, integration |
| [SRS-FUN-25](#srs-fun-25) | T | JUnit 5, набір із 50 текстів з ПДн | Вихідний payload WireMock не містить жодного шаблону ПДн | CI, unit |
| [SRS-NFR-QUAL-03](#srs-nfr-qual-03) | T | Pact (HTTP і message pacts), Pact Broker | `can-i-deploy` повертає успіх для всіх пар consumer–provider | CI |
| [SRS-NFR-PERF-01](#srs-nfr-perf-01), [SRS-NFR-PERF-02](#srs-nfr-perf-02) | T | k6 (constant-arrival-rate), Prometheus | Пороги `http_req_duration{p(95)}` і `http_req_failed` виконано | Staging, nightly |
| [SRS-NFR-PERF-03](#srs-nfr-perf-03) | T | k6 (spike: ramping-arrival-rate) | p95 ≤ 400 мс, помилки < 1 % | Staging |
| [SRS-NFR-PERF-04](#srs-nfr-perf-04), [SRS-NFR-PERF-05](#srs-nfr-perf-05), [SRS-NFR-SCAL-01](#srs-nfr-scal-01) | T | k6 (soak 60 хв, 5000 віртуальних сесій), Redis `LATENCY`, Grafana | Пороги виконано, відсутнє зростання пам'яті > 10 % за годину | Staging |
| [SRS-NFR-SCAL-02](#srs-nfr-scal-02) | D | k6 + `kubectl get hpa -w` | Кількість реплік зростає до цільової ≤ 3 хв | Staging |
| [SRS-NFR-PERF-06](#srs-nfr-perf-06) | A | OpenTelemetry, Jaeger | p95 тривалості спанів «outbox commit → push send» ≤ 2 с | Staging |
| [SRS-NFR-PERF-07](#srs-nfr-perf-07) | T | Lighthouse CI | LCP ≤ 2,5 с, PWA-аудит пройдено | CI |
| [SRS-NFR-REL-02](#srs-nfr-rel-02) | D | pgBackRest, сценарій відновлення | Відновлення на момент часу ≤ 60 хв, втрата даних ≤ 15 хв | Щоквартально |
| [SRS-NFR-REL-03](#srs-nfr-rel-03), [SRS-NFR-REL-04](#srs-nfr-rel-04) | T | Chaos-тест: `kubectl delete pod kafka-1` під навантаженням k6 | 0 втрачених подій; повідомлення з помилкою потрапляє в DLQ після 5 спроб | Staging |
| [SRS-NFR-REL-07](#srs-nfr-rel-07) | D | k6 під час `helm upgrade` | 0 відповідей 5xx під час оновлення | Staging |
| [SRS-NFR-SEC-03](#srs-nfr-sec-03) | T | k6, інтеграційні тести Gateway | Перевищення ліміту повертає 429 з `Retry-After` | CI, staging |
| [SRS-NFR-SEC-04](#srs-nfr-sec-04) | I | SonarQube (SAST), OWASP Dependency-Check | Quality Gate блокує злиття за наявності Critical/High | CI |
| [SRS-NFR-SEC-05](#srs-nfr-sec-05) | I | Trivy (`--severity HIGH,CRITICAL --exit-code 1`) | Збірка завершується помилкою за наявності знахідок | CI |
| [SRS-NFR-SEC-06](#srs-nfr-sec-06) | I | Gitleaks | 0 знайдених секретів | CI |
| [SRS-NFR-SEC-07](#srs-nfr-sec-07) | T | OWASP ZAP baseline scan, чек-лист ASVS | 0 знахідок High; чек-лист V2–V4 заповнено | Staging |
| [SRS-NFR-SEC-08](#srs-nfr-sec-08) | T | Скрипт `kubectl exec … curl` до заборонених сервісів | Заборонені з'єднання відхиляються | Staging |
| [SRS-NFR-PRIV-01](#srs-nfr-priv-01)–[SRS-NFR-PRIV-05](#srs-nfr-priv-05), [SRS-FUN-14](#srs-fun-14) | I, T | Інспекція коду, тест планового видалення, grep-перевірка логів | Координати поза сесією не надходять; записи > 90 діб видалено; у логах відсутні ПДн | CI, staging |
| [SRS-NFR-OBS-01](#srs-nfr-obs-01)–[SRS-NFR-OBS-04](#srs-nfr-obs-04) | D | Prometheus, Grafana, Loki, Jaeger | Наскрізна траса запиту «PWA → Gateway → сервіс → Kafka → notification-service» відображається в Jaeger | Staging |
| [SRS-NFR-QUAL-01](#srs-nfr-qual-01), [SRS-NFR-QUAL-02](#srs-nfr-qual-02) | I | JaCoCo, Jest, SonarQube | Пороги покриття та Quality Gate виконано | CI |
| [SRS-NFR-INFRA-01](#srs-nfr-infra-01)–[SRS-NFR-INFRA-04](#srs-nfr-infra-04) | I | Hadolint, `helm lint`, kube-linter | 0 помилок лінтерів; усі контейнери мають `requests`/`limits` | CI |

## 6. Трасування вимог в архітектуру

| Вимоги | Контейнер (C4 Level 2) |
| --- | --- |
| SRS-FUN-01, SRS-FUN-02 | Identity Provider (Keycloak), API Gateway |
| SRS-FUN-03 – SRS-FUN-05 | project-service |
| SRS-FUN-06 – SRS-FUN-14 | attendance-service ([C4 Level 3](./2_design.md#diagram-level3)) |
| SRS-FUN-15 – SRS-FUN-21 | order-service |
| SRS-FUN-22 – SRS-FUN-23 | task-service |
| SRS-FUN-24 – SRS-FUN-26 | ai-service |
| SRS-FUN-27 – SRS-FUN-28 | report-service, Object Storage |
| SRS-FUN-29 | notification-service, Apache Kafka ([ADR-001](./adr/0001-choice-of-technology.md)) |
| SRS-FUN-30 | PWA Client |

Деталізацію вимог до рівня даних, контрактів і алгоритмів наведено в [2_design.md](./2_design.md): SRS-FUN-06 – SRS-FUN-14 → `attendance_db` ([2.7.3](./2_design.md#erd-attendance)), операції тегу `Attendance` ([openapi.yaml](./api/openapi.yaml)), [алгоритм check-in](./2_design.md#algorithm-checkin); SRS-FUN-15 – SRS-FUN-21 → `order_db` ([2.7.4](./2_design.md#erd-order)), операції тегу `Material Requests`, [алгоритм Saga](./2_design.md#algorithm-saga); SRS-FUN-24 – SRS-FUN-26 → `ai_db` ([2.7.5](./2_design.md#erd-other)), [алгоритм LLM-оцінки](./2_design.md#algorithm-llm).

Механізми забезпечення вимог безпеки SRS-NFR-SEC-01 – SRS-NFR-SEC-09 і SRS-NFR-PRIV-05 специфіковано в [2.4. Контур безпеки](./2_design.md#appsec); маршрути API з ролями й обмеженнями — у [карті маршрутів 2.5.5](./2_design.md#api-topology); поведінку SRS-FUN-07, SRS-FUN-08, SRS-FUN-14 деталізує прецедент [UC-01](./2_design.md#uc-01), SRS-FUN-17, SRS-FUN-18, SRS-FUN-20 — [UC-02](./2_design.md#uc-02), SRS-FUN-18 – SRS-FUN-20 — [UC-03](./2_design.md#uc-03).

## 7. Glossary (Глосарій)

| Термін | Визначення |
| --- | --- |
| JWT (JSON Web Token) | Компактний токен (RFC 7519) з підписаними claims, що передає ідентичність і ролі користувача між Identity Provider, API Gateway та сервісами без звернення до сховища сесій. |
| Геозона (Geofence) | Полігон у системі координат WGS 84, що описує периметр будівельного об'єкта; належність точки перевіряється функцією PostGIS `ST_Covers`. |
| Saga | Патерн керування розподіленою бізнес-транзакцією як послідовністю локальних транзакцій сервісів, у якій відмова кроку компенсується зворотними (компенсуючими) транзакціями. |
| Transactional Outbox | Патерн, за яким доменна подія записується в таблицю outbox у тій самій транзакції, що й зміна стану, а окремий процес публікує її в брокер; усуває проблему подвійного запису. |
| Ідемпотентність | Властивість операції, за якої повторне виконання з тим самим ключем (`Idempotency-Key`, `eventId`) не змінює результат після першого виконання. |
| Circuit Breaker | Патерн відмовостійкості, що після перевищення порогу помилок тимчасово припиняє виклики зовнішньої залежності та повертає резервну відповідь. |
| Eventual Consistency | Модель узгодженості, за якої репліки та проєкції даних у різних сервісах досягають однакового стану через обмежений час після завершення запису. |

**Скорочення:** PWA — Progressive Web Application; RBAC — Role-Based Access Control; DLQ — Dead Letter Queue; HPA — Horizontal Pod Autoscaler; SLO/SLI — Service Level Objective/Indicator; RPO/RTO — Recovery Point/Time Objective; DPIA — Data Protection Impact Assessment; IDOR — Insecure Direct Object Reference; PKCE — Proof Key for Code Exchange.

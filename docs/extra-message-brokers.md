# Лабораторна №8 — Message brokers

**Обсяг:** новий `site-service` (керування об'єктами будівництва) публікує події, `notification-service` їх споживає й
надсилає листи прорабам. Брокер — **RabbitMQ**. `market-service`, `user-service` і `chat-service` у цій лабі не беруть участі
в обміні подіями.

## 1. Три бізнес-дії

Предметна область — будівельні об'єкти. Кожна дія змінює дані в `site-service` і публікує одну подію, на яку реагує
інший сервіс.

| # | Дія (REST у `site-service`) | Подія (routing key) | Що робить споживач (`notification-service`) |
|---|---|---|---|
| 1 | `POST /api/v1/sites` — реєстрація об'єкта з прорабом | `SITE_REGISTERED` (`site.registered`) | лист прорабу: «вас призначено на новий об'єкт» |
| 2 | `POST /api/v1/sites/{id}/status` — зміна статусу (`PLANNED → IN_PROGRESS → SUSPENDED/COMPLETED`) | `SITE_STATUS_CHANGED` (`site.status-changed`) | лист прорабу: статус змінився з X на Y |
| 3 | `POST /api/v1/sites/{id}/foreman` — передача об'єкта іншому прорабу | `FOREMAN_REASSIGNED` (`site.foreman-reassigned`) | лист новому прорабу: об'єкт передав вам N |

Результат видно в трьох місцях: рядок у `notification_outbox` (`notifications_db`), лист у Mailpit
(<http://localhost:8025>) і статус `SENT`.

## 2. Топологія

```mermaid
flowchart LR
    C[Клієнт] -->|REST| S[site-service]
    S -->|1 tx: site + outbox_event| DB[(sites_db)]
    S -.->|OutboxRelay після commit,<br/>persistent + publisher confirm| X{{exchange site.events<br/>topic, durable}}
    X -->|site.#| Q[[queue notification.site-events<br/>durable]]
    Q -->|dead-letter після 3 спроб| DLQ[[notification.site-events.dlq]]
    Q --> N[notification-service]
    N -->|ідемпотентно за eventId| NDB[(notifications_db)]
    N -->|SMTP| MP[Mailpit]
```

| Елемент | Де описаний |
|---|---|
| Брокер `rabbitmq` (+ UI `:15672`) | [docker-compose.yml](../src/docker-compose.yml), порти для IDE — [docker-compose.override.yml](../src/docker-compose.override.yml) |
| Exchange, черга, DLQ, прив'язки | [setup.sh](../src/infra/rabbitmq/setup.sh) (одноразовий контейнер `rabbitmq-setup` викликає management API; ідемпотентно) і ті самі об'єкти декларує [SiteEventTopology](../src/web-api/notification-service/src/main/java/com/bricklayers/notificationservice/messaging/SiteEventTopology.java) |
| Контракт повідомлення | [SiteEvent](../src/web-api/common/src/main/java/com/bricklayers/common/events/SiteEvent.java) — спільний DTO у `common` |

Сервіси **не використовують класи одне одного**: спільні лише DTO-контракт `SiteEvent`/`SiteEventType` та імена exchange у
`common`. Повідомлення — звичайний JSON; консюмер сам розбирає тіло в `SiteEvent` (без `__TypeId__` з класом продюсера).
Продюсер володіє лише exchange, а черга належить консюмеру: `site-service` не знає, хто слухає.

## 3. Як виконано вимоги

### Публікація лише після commit (сценарії 1, 2) — transactional outbox

[SiteService](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/service/SiteService.java) виконує
кожну дію **в одній транзакції БД**: змінює `construction_site` і через
[SiteEventRecorder](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/events/SiteEventRecorder.java)
додає рядок у `outbox_event`. Брокеру в цей момент нічого не надсилається.

[OutboxRelay](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/events/OutboxRelay.java) раз на
500 мс бере **вже зафіксовані** рядки (`SELECT ... FOR UPDATE SKIP LOCKED`, тож кілька реплік не заважають одна одній),
публікує їх у порядку створення й чекає publisher confirm від брокера, і лише тоді ставить `published_at`.

- Помилка або rollback → рядка в `outbox_event` немає → подія не публікується. Недійсний перехід статусу, неіснуючий чи
  неактивний прораб, збій запису події — усе це відкочує транзакцію (перевірено в `SiteEventsIT`).
- Подія не може вийти до commit, бо relay бачить лише закомічені рядки.
- Якщо брокер недоступний, дія все одно завершується успішно, а рядки чекають в outbox і надсилаються, коли брокер повернеться.
- Якщо процес впаде між «confirm» і «позначено», подія піде вдруге; це безпечно завдяки ідемпотентному споживачу
  (**at-least-once**).

### Консюмер не втрачає дані (сценарій 4)

- Exchange і черга **durable**, повідомлення **persistent**, queue існує вже після `rabbitmq-setup` (ще до першого запуску консюмера).
- Консюмер зупинений → `site-service` відповідає `201/200`, події накопичуються в `notification.site-events`.
- Після запуску `notification-service` обробляє обидві події. Ack відбувається лише після успішної обробки
  (`acknowledge-mode: auto`): аварія посеред обробки призводить до повторної доставки.
- Помилка обробки → до 3 спроб із зростаючою паузою → повідомлення потрапляє в dead-letter queue
  `notification.site-events.dlq`. Нечитабельне повідомлення відразу йде в DLQ, без нескінченних повторів.

### Ідемпотентність (сценарій 5)

[SiteEventHandler](../src/web-api/notification-service/src/main/java/com/bricklayers/notificationservice/messaging/SiteEventHandler.java)
робить `eventId` ідентифікатором повідомлення в `notification_outbox`. Вставка
`INSERT ... ON CONFLICT (id) DO NOTHING` зберігає подію один раз, тож повторна доставка не створює другого запису й
другого листа. Це підтверджує модульний тест
[SiteEventHandlerTest](../src/web-api/notification-service/src/test/java/com/bricklayers/notificationservice/messaging/SiteEventHandlerTest.java):
`redeliveredEventIsIgnored` перевіряє один запис, один виклик відправки й `duplicate=true` на другій доставці.

### Без HTTP між сервісами (сценарій 3)

У процесі лаби 8 `site-service` не звертається до `notification-service`, і навпаки (у конфігурації `notification-service`
взагалі немає адреси `site-service`). Єдиний зв'язок між ними — RabbitMQ. Консюмер залежить лише від `common`.

> Примітка: лише для **реєстрації та передачі об'єкта** `site-service` перед транзакцією дізнається дані прораба з
> `user-service` (лаба 9). Це інша пара сервісів і не споживач подій; HTTP/gRPC між producer і consumer немає.

### Адреса брокера зі змінної середовища (сценарій 6)

| Сервіс | Змінна | У Docker | З IDE (значення за замовчуванням) |
|---|---|---|---|
| `site-service` | `RABBITMQ_HOST` / `RABBITMQ_PORT` | `rabbitmq` / `5672` (ім'я сервісу compose) | `localhost` / `5672` |
| `notification-service` | `RABBITMQ_HOST` / `RABBITMQ_PORT` | `rabbitmq` / `5672` | `localhost` / `5672` |

Логін і пароль — `RABBITMQ_USER` / `RABBITMQ_PASSWORD` (за замовчуванням `bricklayers`).
`docker-compose.override.yml` публікує `5672` на хост, тож сервіс, запущений з IDE, використовує `localhost:5672`.

## 4. Як перевірити

```powershell
cd src
docker compose up -d --build --wait
.\scripts\demo-site-events.ps1        # усі сценарії по черзі
```

Вручну (токен — `foreman/foreman`, пароль-грант клієнта `bricklayers-load-test`, див.
[lab-common.ps1](../src/scripts/lab-common.ps1)):

1. `POST http://localhost:8080/api/v1/sites` з `{"name":"ЖК Липки","address":"Київ, Липська 5","foremanId":"<id прораба>"}`;
   `id` прораба: `GET /api/v1/users` у `user-service`.
2. Лист з'являється в Mailpit; `SELECT type,status,recipient FROM notification_outbox` показує `SITE_REGISTERED | SENT`.
3. `docker compose stop notification-service`, зробіть дві дії, перегляньте <http://localhost:15672> (черга містить 2
   повідомлення), `docker compose start notification-service`: обидва листи надійдуть.

## 5. Автоматичні перевірки

| Тест | Що доводить |
|---|---|
| `SiteServiceTest` (unit) | одна дія = одна подія; відмова/rollback = жодної; перехід статусів |
| `OutboxRelayTest` (unit) | порядок, `published_at` лише після успіху, збій брокера залишає рядки |
| `SiteEventsIT` (Testcontainers: PostgreSQL + RabbitMQ) | подія доходить до черги рівно один раз після commit; rollback і недійсна дія нічого не публікують; два повідомлення чекають у durable-черзі |
| `SiteEventHandlerTest` (unit) | ідемпотентність консюмера, відхилення некоректних повідомлень |

## 6. Обмеження

- Гарантія **at-least-once**, а не exactly-once; ідемпотентність консюмера прибирає наслідки дублів.
- Якщо брокер приймає повідомлення без прив'язаної черги, воно втрачається (unroutable). Тут цього не буває, бо
  `rabbitmq-setup` створює прив'язку до старту сервісів.
- Порядок подій гарантовано в межах одного relay; кілька реплік `site-service` можуть змінити порядок між собою, тож
  консюмер не покладається на порядок.

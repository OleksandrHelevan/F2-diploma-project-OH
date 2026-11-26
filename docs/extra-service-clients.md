# Лабораторна №9 — Interservice communication: HTTP interface client, Feign, gRPC

**Обсяг:** `site-service` (керування об'єктами будівництва) під час реєстрації об'єкта та передачі його іншому прорабу має
перевірити, що вказаний користувач існує, активний і є прорабом тієї ж компанії. Ці дані живуть у `user-service`.
Виклик реалізовано трьома способами за одним інтерфейсом, а вибір робить властивість `users.client`. `market-service`
не змінювався.

## 1. Один інтерфейс, три адаптери

```mermaid
flowchart LR
    SC[SiteController] --> SS[SiteService]
    SS --> UL{{UserLookup}}
    UL -->|users.client=http, за замовчуванням| H[HttpInterfaceUserLookup<br/>HttpServiceProxyFactory + RestClient]
    UL -->|users.client=feign| F[FeignUserLookup<br/>@FeignClient]
    UL -->|users.client=grpc| G[GrpcUserLookup<br/>blocking stub + deadline]
    H -->|GET /api/v1/users/id :8081| U[(user-service REST)]
    F -->|GET /api/v1/users/id :8081| U
    G -->|UserDirectory/GetUser :9081| UG[(user-service gRPC)]
```

[UserLookup](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/UserLookup.java) — єдине, що
знає решта коду: `RemoteUser find(UUID userId, String accessToken)`. Помилки транспорту перекладаються в два власні
винятки (`UserNotFoundException`, `UserDirectoryUnavailableException`), тож `SiteService` і контролери нічого не знають
про Feign, `RestClientException` чи `StatusRuntimeException`.

Значення `users.client` (`USERS_CLIENT` у compose) вибирає рівно один адаптер через `@ConditionalOnProperty`. **Невідоме
значення не створює жодного бина `UserLookup`, тож застосунок не стартує**: помилка в назві не повинна тихо змінити
поведінку (перевірено в `UserLookupSelectionTest`).

| `users.client` | Адаптер | Створення клієнта | Помилки |
|---|---|---|---|
| `http` (за замовчуванням) | [HttpInterfaceUserLookup](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/http/HttpInterfaceUserLookup.java) | інтерфейс [UserDirectoryHttpApi](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/http/UserDirectoryHttpApi.java) на `@GetExchange`; proxy будується вручну в [HttpInterfaceClientConfig](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/http/HttpInterfaceClientConfig.java): `JdkClientHttpRequestFactory` з явними таймаутами + `HttpServiceProxyFactory` | `RestClientException`, 404 → `HttpClientErrorException.NotFound` |
| `feign` | [FeignUserLookup](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/feign/FeignUserLookup.java) | інтерфейс [UserFeignClient](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/feign/UserFeignClient.java) на `@FeignClient` + `@GetMapping`; налаштування в [UserFeignConfig](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/feign/UserFeignConfig.java) (не `@Configuration`, щоб не потрапити до інших клієнтів) | `FeignException` (`NotFound`; відмова з'єднання й таймаут теж `FeignException`) |
| `grpc` | [GrpcUserLookup](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/grpc/GrpcUserLookup.java) | `ManagedChannel` — звичайний бін ([GrpcClientConfig](../src/web-api/site-service/src/main/java/com/bricklayers/siteservice/client/grpc/GrpcClientConfig.java)), blocking stub, `withDeadlineAfter` на кожен виклик | `StatusRuntimeException`: `NOT_FOUND` → `UserNotFoundException`, решта (`UNAVAILABLE`, `DEADLINE_EXCEEDED`, `UNAUTHENTICATED`…) → `UserDirectoryUnavailableException` |

### Таймаути

Типові Feign-значення (10 с на connect і 60 с на read) занадто довгі для виклику сусіднього сервісу. У всіх трьох клієнтів
однакові: **connect 1 с, read/deadline 2 с** (`USERS_CONNECT_TIMEOUT`, `USERS_READ_TIMEOUT`). Без них повільний
`user-service` тримав би запит `site-service` необмежено довго. Для gRPC deadline ставиться на кожен виклик.
Перевірено тестами: сервер, що не відповідає, приводить до `UserDirectoryUnavailableException` менш ніж за 2 с.

### Місце виклику

Виклик у `user-service` робиться **до** відкриття транзакції в `SiteService.register` / `reassignForeman`, щоб не тримати
з'єднання з БД, поки триває мережевий виклик.

## 2. gRPC

### Контракт

[user_directory.proto](../src/web-api/user-service/src/main/proto/user_directory.proto): `service UserDirectory { rpc GetUser (GetUserRequest) returns (GetUserReply); }`
Один unary-виклик. Файл — це весь контракт, він мовонезалежний. У кожного сервісу лежить **власна ідентична копія**
(`user-service/src/main/proto` і `site-service/src/main/proto`), з якої Maven генерує класи, тож сервіси не діляться Java-класами.
Правила еволюції записано в коментарі до файлу: номери полів не змінюються й не використовуються повторно, а видалене
поле позначається `reserved`. У proto3 відсутнє поле дорівнює значенню за замовчуванням, тому `GrpcUserLookup` перетворює
порожній рядок (`first_name`, `last_name`, `company_id`) на `null`.

Генерація коду — [protobuf-maven-plugin](https://github.com/ascopes/protobuf-maven-plugin) (`io.github.ascopes`) під
час збирання, результат у `target/generated-sources/protobuf`; налаштовано в
[pom.xml](../src/web-api/pom.xml) (`protoc` і `protoc-gen-grpc-java` беруться з версій, якими керує Spring Boot).

### Сервер у `user-service`

Plain grpc-java без starter-а:
[GrpcServerLifecycle](../src/web-api/user-service/src/main/java/com/bricklayers/userservice/grpc/GrpcServerLifecycle.java)
— `SmartLifecycle`, що запускає `NettyServerBuilder.forPort(9081)` разом із застосунком і при зупинці робить
`shutdown` + `awaitTermination(5s)`. Реплікам не заважає спільний порт, бо кожна слухає у власному контейнері.
`ProtoReflectionService` увімкнено змінною `GRPC_REFLECTION` (для `grpcurl`); у production його варто вимикати.

[UserDirectoryGrpcService](../src/web-api/user-service/src/main/java/com/bricklayers/userservice/grpc/UserDirectoryGrpcService.java)
викликає той самий `UserService.getColleague`, що й REST `GET /api/v1/users/{id}`; відрізняється лише транспорт.
Помилки перетворюються на статуси: `NOT_FOUND`, `INVALID_ARGUMENT` (не UUID), `UNAUTHENTICATED`, `INTERNAL` (без
подробиць у повідомленні). Якщо клієнт уже скасував виклик (deadline), сервер не звертається до БД.

### Автентифікація

REST вимагає Keycloak-токен, тому gRPC теж. [BearerTokenServerInterceptor](../src/web-api/user-service/src/main/java/com/bricklayers/userservice/grpc/BearerTokenServerInterceptor.java)
читає `authorization: Bearer <jwt>` з metadata й перевіряє його **тим самим `JwtDecoder`** (issuer, підпис, audience
`user-service`), що й REST. Без дійсного токена виклик закривається статусом `UNAUTHENTICATED` ще до сервісу.
`site-service` пересилає токен користувача, який викликав його API, тому правило «прораб має бути з тієї самої компанії»
діє однаково в усіх трьох транспортах.

### Клієнт і балансування

Цілі: REST `http://user-service:8081`, gRPC `dns:///user-service:9081`. Схема `dns:///` разом із
`defaultLoadBalancingPolicy("round_robin")` змушує gRPC-канал розпізнати всі репліки за іменем сервісу й розподіляти виклики
між ними. Звичайний HTTP-клієнт тримає keep-alive з'єднання й кожна репліка може отримати інший трафік. `usePlaintext()`
виправдано лише в мережі Compose; через межі довіри потрібен TLS.

## 3. Як перевірити

```powershell
cd src
docker compose up -d --build --wait
.\scripts\demo-service-clients.ps1            # створює об'єкт трьома транспортами й показує негативні сценарії
```

Перемикання вручну: `USERS_CLIENT=grpc` (у `.env` або перед командою), `docker compose up -d site-service`. Далі
`POST /api/v1/sites` працює так само, а в логах `user-service` для gRPC немає HTTP-запиту до `/api/v1/users/...`.
Список методів: `grpcurl -plaintext <контейнер user-service>:9081 list` (reflection).

Кодування помилок для клієнта `site-service` однакове у всіх трьох режимах:

| Ситуація | HTTP-відповідь `site-service` |
|---|---|
| прораба не існує або він з іншої компанії | `422` |
| користувач неактивний або не `FOREMAN` | `422` |
| `user-service` недоступний, повільний, відхилив токен | `503` |

## 4. Автоматичні перевірки

| Тест | Що доводить |
|---|---|
| `RestLookupsTest` | HTTP interface proxy проти справжнього HTTP-сервера: JSON → `RemoteUser`, токен у `Authorization`, 404 → not found, 5xx/403/відмова з'єднання/повільна відповідь → unavailable; Feign-адаптер: 404 і решта помилок |
| `GrpcUserLookupTest` | справжній gRPC (in-process): відповідь, токен у metadata, `NOT_FOUND`, `UNAVAILABLE`, deadline |
| `UserLookupSelectionTest` | `users.client` вибирає один адаптер, невідоме значення дає порожній контекст |
| `UserDirectoryGrpcServiceTest` (`user-service`) | автентифікація bearer-токеном, `NOT_FOUND`, `INVALID_ARGUMENT`, `INTERNAL` не розкриває деталей |

## 5. Порівняння та висновки

| | HTTP interface client | Feign | gRPC |
|---|---|---|---|
| Хто підтримує | Spring Framework (рекомендований Spring підхід) | Spring Cloud OpenFeign: **feature-complete**, лише виправлення помилок | Google / CNCF |
| Контракт | Java-інтерфейс; JSON за домовленістю про імена | Java-інтерфейс; JSON за домовленістю | `.proto` (обов'язковий, кодогенерація) |
| Формат | JSON, видно в логах, `curl` | JSON | бінарний protobuf, потрібні `grpcurl`/reflection |
| Помилки | `RestClientException` | `FeignException` | `StatusRuntimeException` + статус-коди |
| Налаштування | `HttpServiceProxyFactory` вручну, прозорі таймаути | `@EnableFeignClients` + `@FeignClient` + конфіг-клас | канал + stub + deadline |
| Зміна контракту | перевіряється лише в рантаймі | так само | несумісність видно під час збирання; еволюція за номерами полів |

Для нового коду на REST варто брати HTTP interface client; Feign лишається лише там, де він уже є. gRPC виправданий,
коли потрібні жорсткий контракт, компактний формат і виклики «як метод», але платить за це складнішою діагностикою та
окремим портом.

> На платформі Spring Boot 4 є й офіційний `spring-boot-starter-grpc-*`. Тут свідомо використано plain grpc-java, як у
> матеріалах лекції: сервер стартує кількома рядками, клієнт це звичайний бін, а видно справжнє gRPC API без прихованої
> автоконфігурації.

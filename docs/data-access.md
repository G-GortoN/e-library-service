# Data access and code-reading guide

[中文](data-access.zh-CN.md) | [Project overview](../README.md)

## Responsibilities

The backend uses Java 21, Spring Boot 4.1 and plain MyBatis with XML SQL. Flyway owns schema migrations. Production code no longer mixes JPA, JdbcTemplate and a generic SQL executor.

| Package | Responsibility | Examples |
| --- | --- | --- |
| `controller` | HTTP validation, session identity and response status | `LibraryController` |
| `service` | Business rules, transactions, ownership checks and notifications | `LendingService`, `CatalogService`, `IdentityService`, `AdminQueryService` |
| `mapper` | Named persistence operations with explicit parameters | `LendingMapper`, `ReservationMapper` |
| `resources/mapper` | SQL, dynamic filters and explicit result maps | `LendingMapper.xml`, `CatalogMapper.xml` |
| `entity` | Typed table snapshots | `Book` |
| `repository` | Database concurrency boundary for business writes | `WriterLock` |
| `support` | Pagination, result access and single-instance rate limiting | `QueryResults`, `RateLimits` |
| `exception` | Stable business error codes and ProblemDetail responses | `ApiException`, `ApiErrors` |
| `job`, `bootstrap` | Scheduled entry points and idempotent initialization | `LibraryJobs`, `SeedData` |

Chinese class and method JavaDoc explain responsibilities and preconditions. Inline comments explain the important lock, token, queue and delivery decisions.

## Follow a borrowing request

1. [`LibraryController.borrow()`](../backend/src/main/java/dev/elibrary/controller/LibraryController.java) takes the reader ID from the session.
2. [`LendingService.borrow()`](../backend/src/main/java/dev/elibrary/service/LendingService.java) enters a Spring transaction, acquires `WriterLock`, and checks account eligibility, publication status, reader limits and reservation priority.
3. [`LendingMapper`](../backend/src/main/java/dev/elibrary/mapper/LendingMapper.java) exposes named operations such as `countActiveByReader()` and `insertLoan()`. Their SQL and mappings live in the [matching XML](../backend/src/main/resources/mapper/LendingMapper.xml).
4. [`ReservationQueue`](../backend/src/main/java/dev/elibrary/service/ReservationQueue.java) expires collection windows and advances the queue. A claimed reservation becomes `CLAIMED`.
5. [`NotificationService`](../backend/src/main/java/dev/elibrary/service/NotificationService.java) persists a deduplicated notification and, when enabled, an email task. All these database changes commit or roll back together.
6. A separate scheduled transaction calls `deliverPending()` after business data has committed. Borrowing does not wait for SMTP.

## Why plain MyBatis

Partial unique indexes, advisory locks, `RETURNING`, `ON CONFLICT`, queue-position and fine calculations, and `SKIP LOCKED` are central to the application. Explicit XML keeps these operations visible while named Mapper methods give service code a readable persistence contract.

MyBatis Plus would reduce basic CRUD, but the core queries still require custom SQL. This implementation uses plain MyBatis without additional CRUD base classes, wrappers or pagination plugins. Pagination binds validated `LIMIT` and `OFFSET` parameters; counts reuse list filters.

## Transactions, locks and constraints

- Spring `@Transactional` and MyBatis-Spring bind Mapper calls to the Spring-managed transaction connection. Database changes commit or roll back together.
- `WriterLock` calls `pg_advisory_xact_lock(73190421)` through `ConcurrencyMapper`. Only transactions following the same lock protocol exclude each other; normal reads are not automatically blocked. PostgreSQL releases the lock when the transaction ends. Calls without an active transaction are rejected.
- Partial unique indexes independently enforce one active loan per book and valid reservation uniqueness, including writes that bypass the application lock.

One writer lock is a deliberate throughput tradeoff for the current NAS workload. Scaling requires a lock protocol covering both reader limits and book occupancy, with consistent ordering; locking only a book is insufficient.

## Mapping and SQL binding

Inputs use `#{parameter}` bindings and `<if>` / `<choose>` for dynamic conditions. No generic `${sql}` execution path accepts caller-provided SQL syntax.

Explicit `resultMap` declarations define camelCase fields and Java types. Timestamps become `Instant`, money remains integer minor units, and `call-setters-on-nulls=true` preserves nullable JSON fields such as `coverUrl` and `returnedAt`.

Some joined API projections retain `Map<String,Object>` for compatibility with the frontend. Explicit field allowlists and `autoMapping=false` prevent credential hashes or internal fields from appearing accidentally. `Book` is a typed record snapshot.

Inserts returning IDs use `<select affectData="true" flushCache="true">`. The second-level cache is disabled and the local cache scope is `STATEMENT`, keeping lock execution and subsequent reads independent of cached results.

Hibernate schema-validation settings have been removed. Flyway still runs and validates migration history at startup; PostgreSQL integration tests verify mapper/schema compatibility.

## Email delivery boundary

The outbox is a durable database task queue. `FOR UPDATE SKIP LOCKED` lets concurrent workers claim different batches while holding row locks in a transaction. SMTP runs inside the batch transaction in this lightweight design, so slow delivery lengthens the transaction.

Stable event keys prevent duplicate notification records. A crash after SMTP acceptance but before commit can still cause duplicate delivery; the system does not promise exactly-once email. Failures back off and retry; successful delivery redacts the message body.

## Verification

Run `cd backend && ./mvnw clean verify`. Tests use PostgreSQL through Testcontainers or a **dedicated test database** configured as described in the [backend guide](../backend/README.md). Fixture cleanup is destructive to that test database.

Regression coverage includes borrowing, renewal, competing borrowers, FIFO reservations and expiry, account permissions, single-use tokens, fines, CSV and image uploads, and mail retries. Migration checks also cover rollback across multiple Mappers, nullable/time response fields, safe literal wildcard searches, and concurrent outbox claims.

The JDBC-based `TestDatabase` exists only under `src/test` to prepare fixtures and independently verify database state. It is not part of production data access.

See the official [MyBatis XML reference](https://mybatis.org/mybatis-3/sqlmap-xml.html) and [Spring Boot 4.1 Starter release notes](https://github.com/mybatis/spring-boot-starter/releases/tag/mybatis-spring-boot-4.1.0) for framework details.

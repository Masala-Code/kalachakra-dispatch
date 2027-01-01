# Changelog

## Unreleased

- Optional completion deadlines for MQ and HTTP executions: scheduled, trigger or first-claim reference; durable breach audit, active-active monitor and independent email/webhook notification publishing. New policy/history APIs and additive deadline migrations for PostgreSQL, Oracle and H2.

- Update GitHub Actions checkout to v7 and setup-java to v6, Maven Compiler Plugin to 3.16.0, Maven Surefire Plugin to 3.7.0, Oracle JDBC to 23.26.4.0.0 and Apache POI to 6.0.1.
- Add an offline Oracle JDBC driver-discovery regression test. Published v0.23.0 binaries remain unchanged; native Oracle connectivity requires environment-specific validation.

## 0.23.0 — 2026-12-30

- EVENT trigger type and authenticated tenant notification API, atomic fan-out to existing MQ or HTTP dispatch, durable receipts and duplicate prevention.
- Event-specific incremental migrations, event history endpoints, calendar and pause semantics, forecast notes, API/Swagger documentation and tests.

- Job-level MQ (default) or direct HTTP dispatch through the transactional outbox, with an independently deployable HTTP runtime.
- Durable HTTP attempts and outcomes, opt-in idempotent retries, authenticated asynchronous completion and tenant-specific origin allowlists.
- Dispatch configuration REST endpoint, Swagger/OpenAPI updates, full fresh schemas and separate optional upgrade scripts; HTTP smoke and regression tests.

### Upgrade and validation

- Fresh installations use the complete PostgreSQL, Oracle or H2 schema. For an existing original v0.22.0 MQ-only database, stop all instances and executors, back up, and apply `db/upgrade-http/<database>.sql` followed by `db/upgrade-event/<database>.sql`. If the HTTP migration is already applied, apply only the event migration. If both are already applied, do not rerun them. Test on a restored copy first; mixed-version rolling upgrades are not supported.
- The release includes both executable JARs, the database scripts archive and SHA-256 checksums. See the [HTTP upgrade](docs/HTTP-DISPATCH.md#existing-installations) and [event upgrade](docs/EVENT-TRIGGERS.md#data-model-and-upgrade) guides.
- Source validation: 81 JUnit tests passed, one external-database test skipped; actual RabbitMQ, active-active scheduler, HTTP/event and all 44 REST operation smoke tests passed. Native PostgreSQL/Oracle migration execution and event/HTTP throughput remain unverified. See [verification](verification/RESULTS.md).

## 0.22.0 — 2026-12-29
- Integrated configurable SLF4J/Logback logging across all modules, correlated
  scheduler, outbox and execution events, throttled repeated warnings, and
  documented production logging considerations.
- Consolidated documentation under `docs/`, including API examples, OpenAPI,
  calendars, policies, architecture, broker and operating scenarios.
- Prepared the source repository with Apache 2.0 licensing, contribution and
  vulnerability reporting guidance, and Maven/Java 21 CI with RabbitMQ and
  executable smoke tests.
- Existing 0.21.0 schema, broker topology, functionality and API contracts are
  unchanged.

## 0.21.0
- Spring AMQP transport with confirmed mandatory publishing, cached channels,
  push consumers, tenant/group routing, durable retry and dead-letter queues.
- Quorum queues default to at-least-once dead-letter routing; classic is optional
  with weaker guarantees. See the [broker configuration guide](docs/BROKER.md) for compatible
  queue settings.

Historical verification and known limits: [verification/RESULTS.md](verification/RESULTS.md).

# Changelog

## Unreleased

- EVENT trigger type and authenticated tenant notification API, atomic fan-out to existing MQ or HTTP dispatch, durable receipts and duplicate prevention.
- Event-specific incremental migrations, event history endpoints, calendar and pause semantics, forecast notes, API/Swagger documentation and tests.

- Job-level MQ (default) or direct HTTP dispatch through the transactional outbox, with an independently deployable HTTP runtime.
- Durable HTTP attempts and outcomes, opt-in idempotent retries, authenticated asynchronous completion and tenant-specific origin allowlists.
- Dispatch configuration REST endpoint, Swagger/OpenAPI updates, full fresh schemas and separate optional upgrade scripts; HTTP smoke and regression tests.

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

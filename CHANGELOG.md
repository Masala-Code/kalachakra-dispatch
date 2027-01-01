# Changelog

## 0.24.0 — 2027-01-01

### Deadline Alerts & Tracking

- Optional completion deadlines per MQ or HTTP execution: scheduled time, trigger time or first execution claim.
- Active-active indexed deadline monitoring, durable breach history and independent, lease-fenced email/webhook publishing with bounded retries. Notifications do not change execution results or tenant retries.
- Standard email template and SMTP delivery; HTTP POST webhook payload with a stable idempotency key, tenant origin allowlist and optional authentication reference.
- Three new management APIs for policy configuration and breach history, execution deadline/completion fields, updated Swagger/OpenAPI (47 operations), and new deadline documentation.

### Maintenance

- Update GitHub Actions checkout to v7 and setup-java to v6, Maven Compiler Plugin to 3.16.0, Maven Surefire Plugin to 3.7.0, Oracle JDBC to 23.26.4.0.0 and Apache POI to 6.0.1.
- Add an offline Oracle JDBC driver-discovery regression test. Native Oracle connectivity requires environment-specific validation.

### Upgrade and validation

- Back up and stop all Kalachakra instances/executors before migration. Existing v0.23.0 databases: apply `db/upgrade-deadline/<database>.sql` once. Older databases must apply the applicable HTTP and event upgrades first. Fresh installations use the complete 15-table DDL. Mixed-version rolling upgrades are not supported.
- Runtime roles are disabled by default: enable `DEADLINE_MONITOR_ENABLED=true` and `ALERT_PUBLISHER_ENABLED=true` and configure SMTP or approved webhook origins as required. See the [deadline alerts guide](https://github.com/Masala-Code/kalachakra-dispatch/blob/v0.24.0/docs/DEADLINE-ALERTS.md).
- Source validation: [Java CI](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/53134030997) passed all seven modules, 96 JUnit tests (one external-database test skipped), zero failures/errors, and packaged API, RabbitMQ, active-active, HTTP/event and deadline webhook smoke tests. Local SMTP test-server delivery also passed. Native PostgreSQL/Oracle upgrades and enterprise SMTP relay validation remain deployment-specific.
- Release assets: server and optional executor JARs, database scripts and upgrade guides archive, SHA-256 checksums.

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

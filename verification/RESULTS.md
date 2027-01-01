# Verification — Kalachakra Dispatch

## v0.22.0 — executed 2026-12-29

- Full Maven reactor `clean verify` passed using full Java 21 JDK,
  Spring Boot 4.2.1, Spring AMQP 4.2.1, Spring JDBC 7.1.1,
  SLF4J 2.0.20 and Logback 1.6.8. **64 JUnit tests; 63 passed,
  0 failures, 0 errors and 1 skipped external database test.**
- New logging regression verifies a correlated manual trigger, outbox failed
  publication/recovery, execution outcome, quiet idle cycles, and absence of
  payload, exception-message and claim-token content in captured application logs.
  A separate runtime test verifies three failures produce one warning, all
  failures are counted, and recovery is logged.
- Both real RabbitMQ integration tests passed against RabbitMQ 4.0.5 on a
  single node in quorum mode (push delivery, retry TTL, unsettled redelivery,
  confirmed DLQ transfer, mandatory return and route recreation).
- Executable server + two executor JARs passed actual RabbitMQ dispatch,
  execution-group isolation, delayed retries and terminal outcome. The
  enhanced script verifies DEBUG correlation in both deployables, a confirmed
  terminal DLQ transfer log and no bearer token in their logs.
- Swagger UI, JSON/YAML and all 40 REST operations passed the executable
  smoke; `docs/openapi.json` was regenerated from the running server.
- Two active scheduler JVMs sharing H2 TCP DB passed the peer-termination
  smoke (one fire per occurrence and the surviving node continued).
- The 1,000-job / 1,000-group four-node acquisition regression, calendar/
  forecast, misfire, rollback and competing outbox tests passed.
- All three DDL files are byte-identical to 0.21.0 (SHA-256 verified):
  13 tables each, no ALTER TABLE. H2 repeat initialization and
  PostgreSQL/Oracle scripts in H2 compatibility modes passed, not against
  the native databases.
- All relative Markdown links verified after moving detailed docs to docs/.
  Packaging and JAR contents checked. Reference executor has no JDBC drivers,
  Spring JDBC or persistence module.

## Follow-up local validation — 2026-12-30

The maintainer subsequently confirmed local PostgreSQL/RabbitMQ scheduling of
10,000 simultaneous jobs, routing across 100 groups, broker outage/restart
recovery and two active scheduler JVMs sharing PostgreSQL. See the
[performance and functional test report](../docs/PERFORMANCE-TESTING.md) for
the measurements, acceptance criteria and reproducible scripts. This is not a
full native database integration matrix.

## v0.23.0 — HTTP dispatch source validation — 2026-12-30

[GitHub Actions validation run](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52772191690): all seven Maven modules built; 75 tests passed, one external-database test skipped. Nine HTTP runtime tests passed; API tests cover default fields, dispatch lookup and authenticated completion. Packaged HTTP-only, API/Swagger (41 operations), actual RabbitMQ and two-JVM active-active smoke tests passed. Fresh and upgrade DDL also exercised locally with H2 dialect modes; native PostgreSQL/Oracle upgrades remain unverified. This does not constitute an HTTP throughput benchmark or native database certification.

## v0.23.0 — Event trigger source validation — 2026-12-30

[GitHub Actions run](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52788607318): all seven modules built; 81 JUnit tests passed, one native external-database test skipped. Six new tests cover fan-out to both dispatch modes, duplicate/concurrent receipt submission, tenant isolation, pause/calendar filtering, rollback and retry, manual triggering, forecast, trigger replacement, API auth/history and incremental migrations on H2 including dialect modes. Existing RabbitMQ and active-active smoke tests passed. Packaged HTTP-only smoke verified authenticated event invocation while the scheduler loop and MQ were disabled, with duplicate suppression. Swagger generated and checked all 44 API operations. Native PostgreSQL/Oracle migration execution and event throughput under load remain unverified.

## Dependency maintenance validation — 2026-12-31 (included in v0.24.0)

The six Dependabot changes were applied individually to the current v0.23.0 source; all isolated builds and smoke suites passed. The older Dependabot branch history was not merged wholesale.

- actions/checkout 4 → 7: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901341129).
- actions/setup-java 4 → 6: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901328384).
- Maven Compiler Plugin 3.13.0 → 3.16.0: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901350209).
- Maven Surefire Plugin 3.5.4 → 3.7.0: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901324446).
- Oracle JDBC 23.7.0.25.01 → 23.26.4.0.0: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901341466).
- Apache POI 5.4.1 → 6.0.1: [isolated CI passed](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901328472).

[Combined validation](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/52901603011): all seven modules built; 82 JUnit tests passed, one external-database test skipped, zero failures/errors. Excel import/export and invalid-workbook regression tests, JDBC driver discovery, all 44 API operations, real RabbitMQ dispatch, active-active scheduling and HTTP/event smoke tests passed. The published v0.23.0 tag and binaries are unchanged. Native Oracle database connectivity and migration execution were not exercised by the driver-discovery test. The release publication workflow was not invoked.

## v0.24.0 — Deadline alerts source validation — 2027-01-01

- Compiled all seven modules from current source with Java 21. The full Maven invocation was blocked by the environment's dependency resolution; direct compilation/JUnit used dependencies from the prior executable plus the required test/mail libraries. This does not replace CI against the pinned Maven dependency graph.
- 94 JUnit tests passed, three environment-dependent tests skipped (including live RabbitMQ/external DB), zero failures. Coverage includes H2 fresh and incremental DDL (including dialect simulation), active-active deadline acquisition, late completion, retries, snapshot isolation, direct HTTP/event execution, tenant-scoped APIs, email template, webhook allowlist and alert recovery.
- Real Spring Boot server smoke: persisted a pending MQ execution with a one-second deadline, detected one breach, delivered a webhook once to a local HTTP 204 endpoint and recorded SENT without modifying execution status. Generated and verified the 47-operation OpenAPI document from the running server.
- [GitHub Java CI](https://github.com/Masala-Code/kalachakra-dispatch/actions/runs/53134030997): full pinned Maven build and all seven modules passed; 96 JUnit tests passed, one external-database test skipped, zero failures/errors. Packaged API, RabbitMQ, active-active, HTTP/event and deadline webhook smoke tests all passed.
- A separate real Spring Mail smoke against an isolated local SMTP test server verified the generated recipient, subject, deadline notification body and successful delivery audit. An enterprise SMTP relay/inbox, native PostgreSQL/Oracle upgrade and production capacity remain deployment-specific validation. No release tag/artifact was changed.

Reproduce with `mvn clean verify` and `python3 scripts/deadline-smoke.py`.

## Not yet verified

Full native PostgreSQL integration matrix, native Oracle, RabbitMQ multi-node
quorum loss/failover, sustained broker restart under load, classic queue mode, production capacity/endurance,
production ACL/TLS, production log retention/rotation settings, and
mixed-version rolling upgrades. This release does not promise exactly-once
external effects. The logging tests are not a security certification of
third-party framework logs.

## Reproduce

```sh
mvn clean verify
# Disposable RabbitMQ broker or vhost:
NATIVECRON_TEST_AMQP_URI=amqp://guest:guest@localhost:5672/%2F mvn clean verify
NATIVECRON_TEST_AMQP_URI=amqp://guest:guest@localhost:5672/%2F python3 scripts/broker-smoke.py
python3 scripts/openapi-smoke.py
python3 scripts/ha-smoke.py
python3 scripts/http-smoke.py
```

The HA smoke uses the local Maven H2 jar or the H2_JAR environment variable.
The broker smoke creates randomly named tenant queues; use a disposable
vhost/broker and clean it up afterwards. Raw local test transcripts are not committed to the repository; reproduce with
the commands above. See the [logging guide](../docs/LOGGING.md).

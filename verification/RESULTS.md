# Verification — Kalachakra Dispatch 0.22.0

## Executed 2026-12-29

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
```

The HA smoke uses the local Maven H2 jar or the H2_JAR environment variable.
The broker smoke creates randomly named tenant queues; use a disposable
vhost/broker and clean it up afterwards. Raw local test transcripts are not committed to the repository; reproduce with
the commands above. See the [logging guide](../docs/LOGGING.md).

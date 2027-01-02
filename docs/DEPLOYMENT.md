# Installation and deployment

Use the [five-minute quick start](QUICKSTART.md) for a local demo with the
released JAR, or follow this guide to build from source, configure a database
and dispatch work to RabbitMQ or HTTP endpoints.

## Build

Full JDK 21 and Maven 3.9+:
```sh
mvn clean verify
```

API integration tests use an isolated H2 test profile independently of production
PostgreSQL/Oracle datasource settings. Set runtime database properties via the
configuration environment variables below; the JDBC driver is inferred from the URL.

The server executable is scheduler-app/target/scheduler-app-0.24.0.jar.
The optional worker executable is tenant-executor/target/tenant-executor-0.24.0-exec.jar.
The worker has no database module or JDBC driver dependencies.

## Technology stack

| Layer | Technology |
|---|---|
| Runtime and build | Java 21, Maven 3.9+ |
| Server/API | Spring Boot 4.2.1, Spring MVC, Jackson 3; optional Spring Mail alerts |
| Scheduling | cron-utils 9.2.1 and the Java time API; no Quartz |
| Persistence | Spring JDBC 7.1.1, JdbcTemplate, NamedParameterJdbcTemplate, TransactionTemplate, HikariCP; no ORM |
| Broker | Spring AMQP 4.2.1, RabbitTemplate, RabbitAdmin, cached channels, MANUAL acknowledgements and persistent RabbitMQ messages |
| Databases | H2 (local), PostgreSQL and Oracle |
| Observability | SLF4J 2.0.20, Logback 1.6.8, Micrometer, Actuator, Prometheus |
| API documentation | Springdoc OpenAPI 3.3.1 and Swagger UI |
| Calendar files | Apache POI 6.0.1, Commons CSV 1.14.1 |
| Tests | JUnit Jupiter 6.1.3, Spring Boot test, real RabbitMQ opt-in tests, executable smoke scripts |

Versions shown reflect the current main branch; published release artifacts may
use earlier patch versions. Versions are managed through the Spring Boot BOM
unless explicitly pinned. See the module POMs for dependency definitions.

## Start server locally

After building:

```sh
java -jar scheduler-app/target/scheduler-app-0.24.0.jar
```

Binds to localhost; H2 at `./data/kalachakra` by default. Scheduler enabled,
publisher disabled. Jobs can be configured and occurrences created without
RabbitMQ; they remain in the outbox until the publisher is enabled.

Follow [quick start steps 2–4](QUICKSTART.md#2-register-a-tenant-and-execution-group)
to register the finance tenant, linux execution group and daily-report job,
then trigger it and inspect execution history.

## Enable RabbitMQ dispatch and start an executor

Start local RabbitMQ before enabling publishing. The application config is
`scheduler-app/src/main/resources/application.yml`. Publisher and executor
must agree on AMQP_URI and RABBIT_QUORUM. The root RabbitMQ vhost is `/%2F`.

If the local server is already running, stop it before restarting with publishing
enabled. Use the same working directory to retain the demo database.

For local testing, generate a tenant secret, create a protected external
`executor-api.yml` and start the server:

```sh
export FINANCE_EXECUTOR_TOKEN="$(openssl rand -hex 32)"
export AMQP_URI="amqp://guest:guest@localhost:5672/%2F"
export RABBIT_QUORUM=true
export PUBLISHER_ENABLED=true
umask 077
cat > executor-api.yml <<'YAML'
kalachakra:
  executor-tokens:
    finance: "${FINANCE_EXECUTOR_TOKEN}"
YAML
java -jar scheduler-app/target/scheduler-app-0.24.0.jar \
  --spring.config.additional-location=file:./executor-api.yml
```

Follow the quick start steps above if the demo job does not exist; in another terminal
supply the same secret securely and run:

```sh
export EXECUTION_API_URL=http://127.0.0.1:8080
export TENANT_ID=finance
export EXECUTOR_TOKEN="$FINANCE_EXECUTOR_TOKEN"
export EXECUTOR_QUEUE=kalachakra.finance.linux
export AMQP_URI="amqp://guest:guest@localhost:5672/%2F"
export RABBIT_QUORUM=true
export EXECUTOR_SLOTS=2
export EXECUTOR_RETRY_DELAY_SECONDS=5
java -jar tenant-executor/target/tenant-executor-0.24.0-exec.jar
```

The local guest broker is for development only. Set classic queues with
`RABBIT_QUORUM=false` consistently before provisioning if desired.
No manual exchanges or queue creation; the publisher creates execution and DLQ
routes on first dispatch, and the executor creates the delayed retry queue at
startup. Three durable queues per active tenant/group, not per job. Retry TTL
must match across executor instances sharing a group. For custom executors,
authentication, leases, result callbacks and command allowlists, read
[Execution API](EXECUTION-API.md) and [Broker](BROKER.md).

### Configuration reference

| Server setting/environment variable | Default / meaning |
|---|---|
| SERVER_ADDRESS / SERVER_PORT | 127.0.0.1 / 8080 |
| SCHEDULER_ENABLED / PUBLISHER_ENABLED | true / false |
| HTTP_DISPATCH_ENABLED / HTTP_DISPATCH_WORKERS | false / 4 |
| HTTP_ALLOWED_ORIGINS / HTTP_DISPATCH_POLL_MS | empty (deny all) / 1000 ms |
| SCHEDULER_POLL_MS / SCHEDULER_BATCH_SIZE | 1000 ms / 100 |
| MISFIRE_GRACE_SECONDS | 30 |
| INITIALIZE_H2 | true; false for external database |
| SCHEDULER_JDBC_URL / SCHEDULER_DB_USER / SCHEDULER_DB_PASSWORD | local H2 / sa / empty |
| DB_POOL_SIZE | 16 |
| AMQP_URI | local guest broker, root vhost |
| RABBIT_QUORUM | true; same on both deployables |
| OPENAPI_ENABLED / SWAGGER_UI_ENABLED | true / true |
| KALACHAKRA_LOG_LEVEL | INFO; DEBUG for application diagnostics |
| LOGGING_FILE_NAME | unset; stdout, optional server file logging |

Executor: EXECUTION_API_URL, TENANT_ID, EXECUTOR_TOKEN, EXECUTOR_QUEUE and
AMQP_URI required; EXECUTOR_SLOTS defaults to 2, EXECUTOR_RETRY_DELAY_SECONDS
to 5 (range 1–86400), RABBIT_QUORUM to true, EXECUTOR_COMMAND_FILE optional,
KALACHAKRA_LOG_LEVEL defaults to INFO.

## Enable direct HTTP dispatch

For HTTP jobs, enable `HTTP_DISPATCH_ENABLED=true` and configure approved
origins and any tenant credential references. RabbitMQ is not required for
HTTP-only deployments. Follow the [HTTP dispatch guide](HTTP-DISPATCH.md)
for endpoint allowlists, job definitions, completion callbacks and retries.

## Deploy independently

| Server role | SCHEDULER_ENABLED | PUBLISHER_ENABLED | HTTP_DISPATCH_ENABLED |
|---|---|---|---|
| Scheduler | true | false | false |
| MQ publisher | false | true | false |
| HTTP dispatcher | false | false | true |
| API-only | false | false | false |

All server roles share the same DB. Publisher uses
AMQP_URI (default local guest broker); RABBIT_QUORUM defaults to true.
Use identical queue-type settings across components. Server instances have distinct
ports and shared-database configuration. No cluster-wide global scheduler lock. Multiple scheduler, publisher and HTTP dispatcher instances can run active-active against the same database. Use an HA database and broker for production. An active/passive standby needs deployment-controlled promotion; no automatic leader service is required or provided.

Reference executor setup and API contract: [EXECUTION-API.md](EXECUTION-API.md).
The server does not run tenant code. Configure authentication, TLS, RabbitMQ
tenant routing permissions and management endpoint access before remote exposure.

## Deadline monitor and alert publisher

Enable the independent roles and configure notifications using the [deadline alerts guide](DEADLINE-ALERTS.md). Both roles are disabled by default and may run together or independently against the shared database. Email uses SMTP, webhooks use approved HTTP origins; neither requires RabbitMQ.

## Database schema — fresh installation

Run the following commands from the repository root.

All 15 tables, columns, primary keys, foreign keys, unique indexes and other indexes
are defined directly in the initial schema. No migration statements or seed data
updates are needed for fresh installations. Back up existing databases and stop all instances before migrations. Existing original 0.22.0 databases require the [HTTP schema upgrade](HTTP-DISPATCH.md#existing-installations), then the [event schema upgrade](EVENT-TRIGGERS.md#data-model-and-upgrade). HTTP-enabled installations require the event upgrade if not already applied. For v0.24.0, also apply the [deadline migration](DEADLINE-ALERTS.md#database-upgrade) after the event migration. H2 uses the complete same standalone SQL resource through
`JdbcStore.initialize()`; it may initialize an already-created matching schema without
changing it. PostgreSQL and Oracle scripts are intended to be run once on an empty
dedicated schema.

| Database | SQL file |
|---|---|
| PostgreSQL | [postgresql.sql](../scheduler-persistence/src/main/resources/db/postgresql.sql) |
| Oracle | [oracle.sql](../scheduler-persistence/src/main/resources/db/oracle.sql) |
| H2 | [h2.sql](../scheduler-persistence/src/main/resources/db/h2.sql) |

For PostgreSQL, connect with an authorized schema owner, then:
```sh
psql -v ON_ERROR_STOP=1 -d kalachakra -f scheduler-persistence/src/main/resources/db/postgresql.sql
```
For Oracle, connect to the intended schema using SQL*Plus or SQLcl and run:
```sql
WHENEVER SQLERROR EXIT SQL.SQLCODE
@scheduler-persistence/src/main/resources/db/oracle.sql
```
Set `INITIALIZE_H2=false` for external databases and supply `SCHEDULER_JDBC_URL`,
`SCHEDULER_DB_USER` and `SCHEDULER_DB_PASSWORD` through protected environment/config.
Default local H2 initializes automatically; no manual install is necessary.
Hikari pool size is `DB_POOL_SIZE` (default 16).

For the table inventory and relationships, see the [architecture guide](ARCHITECTURE.md#4-data-model-and-transaction-boundaries).

## API access and monitoring

See [Swagger UI and the REST API reference](API-REFERENCE.md#interactive-api-documentation-swagger-ui)
and [logging configuration](LOGGING.md). Monitor `/actuator/health`,
`/actuator/metrics` and `/actuator/prometheus` alongside database and broker
monitoring. Logs default to INFO and stdout. Use `KALACHAKRA_LOG_LEVEL=DEBUG`
for per-execution details; avoid full framework wire/SQL tracing.
Protect logs, metrics, Swagger and management endpoints before remote exposure.

See [operational behaviour](OPERATIONAL-BEHAVIOUR.md) for recovery and
[verification results](../verification/RESULTS.md) for validation and limitations.

For dependency-aware scheduling upgrades from v0.24.0, stop all nodes and apply the additive [dependency migration](JOB-DEPENDENCIES.md#upgrade). Restart all nodes on the upgraded code; the scheduler role also reconciles waiting occurrences.

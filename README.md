<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/kalachakra-logo-dark.png">
  <img alt="Kalachakra Dispatch — Wheel of Time" src="assets/kalachakra-logo.png" width="390">
</picture>

# Kalachakra Dispatch 0.23.0

[![Java CI](https://github.com/Masala-Code/kalachakra-dispatch/actions/workflows/ci.yml/badge.svg)](https://github.com/Masala-Code/kalachakra-dispatch/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://openjdk.org/projects/jdk/21/)

**Simple scheduling. Reliable dispatch.** A UNIX Cron Styled, multi-tenant distributed scheduler with durable MQ or direct HTTP dispatch. On-premises or cloud-neutral deployment; no Quartz, DAGs, workflows, or multi-trigger jobs.

**Why Kalachakra?** Kalachakra (कालचक्र) means **“wheel of time”** in Sanskrit. The name reflects the recurring rhythm of cron schedules and the separation of scheduling from execution: *You define time. Kalachakra takes care of dispatch. Tenants execute.*

### Maintainer & Contact

**Maintainer:** Ravindra P.  
**Email:** [darkavenger57@yahoo.co.in](mailto:darkavenger57@yahoo.co.in)

Feedback, suggestions, enterprise adoption enquiries and technical discussions are welcome.
For security vulnerability reporting, please follow the [security policy](SECURITY.md).

**[Get started in 5 minutes](docs/QUICKSTART.md)** ·
[Architecture](docs/ARCHITECTURE.md) ·
[Enterprise use cases](docs/ENTERPRISE_USE_CASES.md) ·
[Cyber hygiene](docs/CYBER_HYGIENE.md) ·
[Roadmap](docs/ROADMAP.md) ·
[Download v0.23.0](https://github.com/Masala-Code/kalachakra-dispatch/releases/tag/v0.23.0)

## How Kalachakra differs

Kalachakra deliberately separates the decision to schedule work from the act
of running it. It is a scheduling and dispatch service, not a workflow or
business execution engine.

### Scheduling and execution operating models

| Platform | Representative operating model | Execution mechanism |
|---|---|---|
| [Rundeck](https://docs.rundeck.com/6.0.0/manual/projects/node-execution/) | Server–Node | Remote execution through node-executor plugins such as SSH. |
| [Apache DolphinScheduler](https://dolphinscheduler.apache.org/) | Master–Worker | Distributed task scheduling to worker groups. |
| [Control-M](https://docs.bmc.com/xwiki/bin/view/Control-M-Orchestration/Control-M/workloadautomation/Control-M-Automation-API/ctmapi9211/) | Server–Agent | Job submission to agents installed on application hosts. |
| [Apache Airflow (CeleryExecutor)](https://airflow.apache.org/docs/apache-airflow-providers-celery/stable/celery_executor.html) | Scheduler–Broker–Worker | Tasks are queued through a message broker and executed by Celery workers. |
| **Kalachakra Dispatch** | **Transactional outbox–MQ or HTTP** | Scheduling persists dispatch intent atomically; an independent publisher sends execution IDs to durable tenant/group queues consumed by independently managed executors, or invokes approved HTTP endpoints through a separate dispatcher. |

This comparison illustrates representative execution architectures, not feature
completeness, performance or product superiority. Other products may support
alternative operating models. Product names identify their respective products;
Kalachakra is not affiliated with or endorsed by them.

### What makes Kalachakra different?

**Schedule centrally. Dispatch reliably. Execute independently.**

Message-driven execution and the transactional outbox pattern are established
approaches. Kalachakra's distinguishing proposition is their combination with
focused scheduling, durable per-tenant/group dispatch and tenant-owned execution
through an authenticated, language-independent execution API.

![Operating model: management API, scheduler, transactional outbox, MQ publisher or HTTP dispatcher and tenant-owned execution](assets/architecture-overview.png)

[Deployment and security architecture](docs/ARCHITECTURE.md#2-high-level-architecture-logical)

- **UNIX Cron Styled scheduling:** five-field expressions with business calendars, time
  zones, recovery and forecasting.
- **Event-driven scheduling:** Tenant-authenticated named events trigger registered jobs through the same transactional outbox; one trigger per job, duplicate-event prevention and no extra infrastructure. See [Event triggers](docs/EVENT-TRIGGERS.md).
- **Transactional outbox:** the scheduling decision and dispatch intent are
  committed atomically. An unavailable broker does not prevent due occurrences
  being persisted while the database is healthy. Publishing resumes after
  recovery; failures may delay delivery.
- **Independent roles:** deploy scheduler, MQ publisher, HTTP dispatcher and execution API together
  or separately. Multiple instances can acquire work from the shared database
  without a separate leader service. The reference executor is optional.
- **Tenant-owned execution:** per-tenant/group durable queues keep business
  execution and its infrastructure outside the central scheduler. Consumers
  claim and report through the authenticated API without database credentials.
- **Cyber hygiene by architecture:** separation of scheduling from privileged
  business execution reduces the need to centralize tenant credentials.
  Execution IDs on the broker, tenant-authenticated callbacks and no executor
  database access support least-privilege deployments. Management access, TLS,
  queue ACLs and tenant security controls must be configured; this is not a
  security certification. See [Cyber hygiene](docs/CYBER_HYGIENE.md).
- **Practical reliability:** confirmed at-least-once publishing, bounded
  recovery, fenced claims, delayed retries and an execution/audit ledger.
  Duplicate delivery remains possible; tenant handlers must be idempotent.
- **Focused infrastructure / low operational footprint:** A lightweight JVM application
  backed by PostgreSQL or Oracle, with RabbitMQ required only for MQ dispatch.
  Fewer infrastructure components, simpler deployments, easier upgrades and reduced
  operational overhead. Local scheduler/API development needs only the JVM and embedded H2.
- **Job Dispatch:** Choose `MQ` (default) or `HTTP` when defining a job. The same scheduler and transactional outbox serve both paths. An independent HTTP dispatcher invokes tenant-approved microservice endpoints without RabbitMQ or a tenant executor, tracks success/failure and supports authenticated asynchronous completion. Existing MQ jobs work as before. See the [HTTP dispatch guide](docs/HTTP-DISPATCH.md) for configuration, examples and existing database upgrades.

These are design properties, not performance or availability benchmarks.
Production scaling and external database/HA validation remain outstanding;
see [verification results](verification/RESULTS.md).

## Enterprise use cases

| Area | Examples |
|---|---|
| Cyber hygiene | Authorized vulnerability scans, patch posture, certificate expiry and credential rotation checks |
| Banking and payments | Settlement dispatch, reconciliation and end-of-day batch jobs |
| Regulatory reporting | Recurring evidence collection and report generation |
| Data and infrastructure | Data refresh, backup verification and housekeeping |
| Cloud and managed services | Tenant-specific operational automation |

Kalachakra schedules and dispatches these workloads; the tenant implements,
authorizes and executes them. For examples, see [enterprise use cases](docs/ENTERPRISE_USE_CASES.md).

## Design

- Exactly one schedule per job; many versioned business calendars per schedule.
- Shared Spring JDBC persistence; active-active optimistic compare-and-set acquisition.
- Transactional schedule advancement, occurrence, execution and outbox creation.
- Spring AMQP confirmed publishing, cached channels and push consumers. Independent tenant/group RabbitMQ execution, retry and dead-letter queues. Chronological acquisition and outbox publishing; no central priority or execution-group capacity limit.
- Tenant workers manage threads, resources and retry decisions; the scheduler records execution attempts. Optional job-level overlap and execution-window constraints are still enforced on claim.
- Worker uses a tenant-authenticated execution API; **no scheduler database credentials**. Independent reference executor is optional.

```mermaid
flowchart TD
  E[External event producer] --> EA[Event REST API]
  EA --> DB
  SL[SchedulerLifecycle] --> DB[(Schedules / Fires / Executions / Outbox)]
  DB -->|MQ| MP[OutboxPublisherLifecycle]
  DB -->|HTTP| HD[HttpDispatcherLifecycle]
  MP --> MQ[RabbitMQ tenant/group queues]
  MQ --> W[Tenant executor]
  HD -->|HTTP request| H[Tenant microservice]
  H -->|HTTP response| HD
  HD -->|Record outcome| DB
  W -->|Claim / renew / report| API[Execution API]
  H -. Optional completion callback .-> API
  API --> DB
```

## Maven modules

| Module | Role |
|---|---|
| scheduler-core | Domain, cron, calendar, forecast, scheduling engine and storage contract |
| scheduler-persistence | Spring JDBC storage, transactions, execution ledger, outbox, schema and locking |
| scheduler-runtime | Independent scheduler cycle and outbox publishing |
| scheduler-app | REST, SchedulerLifecycle, OutboxPublisherLifecycle, HttpDispatcherLifecycle, SchedulerMetrics |
| dispatch-transport | RabbitMQ transport and execution protocol |
| dispatch-http | Direct HTTP invocation, tenant origin allowlist and credential references |
| tenant-executor | Optional standalone Java reference executor, HTTP client and local command handlers |

## Java package layout

All packages use `io.kalachakra.dispatch`.

| Module | Packages |
|---|---|
| scheduler-core | domain, domain.calendar, cron, engine, repository |
| scheduler-persistence | persistence, persistence.jdbc |
| scheduler-runtime | runtime.scheduling, runtime.publishing |
| scheduler-app | app.api, app.calendar, app.config, app.lifecycle, app.metrics |
| dispatch-transport | transport |
| dispatch-http | http |
| tenant-executor | executor |

## Build

Full JDK 21 and Maven 3.9+:
```sh
mvn clean verify
```

API integration tests use an isolated H2 test profile independently of production
PostgreSQL/Oracle datasource settings. Set runtime database properties via the
configuration environment variables below; the JDBC driver is inferred from the URL.

The server executable is scheduler-app/target/scheduler-app-0.23.0.jar.
The optional worker executable is tenant-executor/target/tenant-executor-0.23.0-exec.jar.
The worker has no database module or JDBC driver dependencies.

## Technology stack

| Layer | Technology |
|---|---|
| Runtime and build | Java 21, Maven 3.9+ |
| Server/API | Spring Boot 4.2.1, Spring MVC, Jackson 3 |
| Scheduling | cron-utils 9.2.1 and the Java time API; no Quartz |
| Persistence | Spring JDBC 7.1.1, JdbcTemplate, NamedParameterJdbcTemplate, TransactionTemplate, HikariCP; no ORM |
| Broker | Spring AMQP 4.2.1, RabbitTemplate, RabbitAdmin, cached channels, MANUAL acknowledgements and persistent RabbitMQ messages |
| Databases | H2 (local), PostgreSQL and Oracle |
| Observability | SLF4J 2.0.20, Logback 1.6.8, Micrometer, Actuator, Prometheus |
| API documentation | Springdoc OpenAPI 3.3.1 and Swagger UI |
| Calendar files | Apache POI 6.0.1, Commons CSV 1.14.1 |
| Tests | JUnit Jupiter 6.1.3, Spring Boot test, real RabbitMQ opt-in tests, executable smoke scripts |

Versions managed through the Spring Boot BOM unless explicitly pinned. See the
module POMs for dependency definitions.

## Release notes — 0.23.0

- **Direct HTTP dispatch:** invoke approved HTTP endpoints with durable outcomes, optional asynchronous completion and opt-in idempotent retries; MQ remains the default.
- **Event-driven scheduling:** tenant-authenticated named events, durable receipts, duplicate suppression and atomic dispatch to matching jobs.
- **44 REST operations:** updated Swagger/OpenAPI, API examples and operational guidance.
- **Database upgrades:** existing original v0.22.0 installations must apply the HTTP migration followed by the event migration; HTTP-enabled installations apply only the event migration. Back up and stop all instances before migration. Fresh installations use the complete standalone schema.

See the [changelog](CHANGELOG.md), [HTTP dispatch guide](docs/HTTP-DISPATCH.md), [event trigger guide](docs/EVENT-TRIGGERS.md) and [release downloads](https://github.com/Masala-Code/kalachakra-dispatch/releases/tag/v0.23.0).

## Start server locally

```sh
java -jar scheduler-app/target/scheduler-app-0.23.0.jar
```

Binds to localhost; H2 at ./data/kalachakra by default. Scheduler enabled,
publisher disabled. Jobs can be configured and occurrences created without
RabbitMQ; they remain in the outbox until the publisher is enabled.

```sh
BASE=http://127.0.0.1:8080/api/tenants
curl -X POST "$BASE" -H 'Content-Type: application/json' -d '{"id":"finance"}'
curl -X POST "$BASE/finance/groups" -H 'Content-Type: application/json' -d '{"id":"linux"}'
curl -X POST "$BASE/finance/jobs" -H 'Content-Type: application/json' -d '{
 "id":"report","groupId":"linux","handler":"echo","payload":"hello",
 "maxAttempts":3,"cron":"0 9 * * MON-FRI","zone":"Asia/Kolkata",
 "policy":"FIRE_ONCE","catchUpLimit":10
}'
curl -X POST "$BASE/finance/jobs/report/trigger"
curl "$BASE/finance/jobs/report/executions"
```

## Enable RabbitMQ dispatch and start an executor

Start local RabbitMQ before enabling publishing. The application config is
`scheduler-app/src/main/resources/application.yml`. Publisher and executor
must agree on AMQP_URI and RABBIT_QUORUM. The root RabbitMQ vhost is `/%2F`.

For local testing, generate a tenant secret, create a protected external
`executor-api.yml` and start the server:

```sh
export FINANCE_EXECUTOR_TOKEN="$(openssl rand -hex 32)"
export AMQP_URI="amqp://guest:guest@localhost:5672/%2F"
export RABBIT_QUORUM=true
export PUBLISHER_ENABLED=true
cat > executor-api.yml <<'YAML'
kalachakra:
  executor-tokens:
    finance: "${FINANCE_EXECUTOR_TOKEN}"
YAML
java -jar scheduler-app/target/scheduler-app-0.23.0.jar \
  --spring.config.additional-location=file:./executor-api.yml
```

Use the same tenant/group/job creation calls above; in another terminal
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
java -jar tenant-executor/target/tenant-executor-0.23.0-exec.jar
```

The local guest broker is for development only. Set classic queues with
`RABBIT_QUORUM=false` consistently before provisioning if desired.
No manual exchanges or queue creation; the publisher creates execution and DLQ
routes on first dispatch, and the executor creates the delayed retry queue at
startup. Three durable queues per active tenant/group, not per job. Retry TTL
must match across executor instances sharing a group. For custom executors,
authentication, leases, result callbacks and command allowlists, read
[Execution API](docs/EXECUTION-API.md) and [Broker](docs/BROKER.md).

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

## Interactive API documentation (Swagger UI)

Springdoc OpenAPI is integrated only in `scheduler-app`. It generates the OpenAPI
spec from the actual Spring REST controllers and enriches it with operation
descriptions, request examples, file upload/download schemas and executor bearer
authentication. No Springdoc dependency is added to the scheduling core or tenant executor.

### Access the documentation

1. Start the server using the local H2 settings above. No RabbitMQ is needed for
   API exploration; the publisher defaults to disabled.
2. In a browser open **http://localhost:8080/swagger-ui.html** (redirects to Swagger UI).
   The direct page is http://localhost:8080/swagger-ui/index.html.
3. Expand **Tenant and job management** → **Create tenant** → **Try it out**.
   Use the example JSON with ID finance and press **Execute**. Expect HTTP 201.
4. Create execution group linux, create job report, then list/get the job.
   Try **Trigger manually** and inspect execution history. HTTP 202 means a fire
   was accepted; if publishing is disabled it remains pending in the database.
5. Under **Business calendars**, download the Excel template or create calendar
   versions through JSON. Under **Scheduling policies and forecast**, set policies
   and query forecast (adjust UTC dates to a future interval).
6. For **Executor callbacks**, configure a tenant secret on the server (see
   [Execution API](docs/EXECUTION-API.md)). Click **Authorize**, choose tenantBearer,
   enter the secret itself (without the Bearer prefix), then authorize. Use a real
   execution ID and claim token. Do not manually claim work in a live environment.
   Management APIs are not authenticated by this button.

### API URLs

| Purpose | URL |
|---|---|
| Swagger UI | http://localhost:8080/swagger-ui.html |
| OpenAPI JSON | http://localhost:8080/v3/api-docs |
| OpenAPI YAML | http://localhost:8080/v3/api-docs.yaml |

Use the actual host/port when overriding SERVER_PORT or deploying through a gateway.
The OpenAPI JSON/YAML can also be imported into Postman or other OpenAPI tooling.
A verified portable copy is included at [docs/openapi.json](docs/openapi.json).
For multipart CSV imports, use the documented curl example with the JSON definition
part explicitly typed as application/json if the client does not set the part media type.

Swagger UI and spec are enabled by default for local development. Set
`SWAGGER_UI_ENABLED=false` and `OPENAPI_ENABLED=false` in production unless you
intentionally expose both behind authenticated access. Do not publish management
endpoints or real tenant tokens. Swagger documentation is not an authentication layer.

**Documentation:** [API reference with 44 examples](docs/API-REFERENCE.md) ·
[High-level architecture and key module design](docs/ARCHITECTURE.md) ·
[Broker configuration and operational guide](docs/BROKER.md).

## Deploy independently

Scheduler: SCHEDULER_ENABLED=true, PUBLISHER_ENABLED=false.
Publisher: SCHEDULER_ENABLED=false, PUBLISHER_ENABLED=true.
HTTP dispatcher: SCHEDULER_ENABLED=false, PUBLISHER_ENABLED=false, HTTP_DISPATCH_ENABLED=true.
API-only: set all three runtime flags false. All server roles share the same DB. Publisher uses
AMQP_URI (default local guest broker); RABBIT_QUORUM defaults to true.
Use identical queue-type settings across components. Server instances have distinct
ports and shared-database configuration. No cluster-wide global scheduler lock. Multiple scheduler, publisher and HTTP dispatcher instances can run active-active against the same database. Use an HA database and broker for production. An active/passive standby needs deployment-controlled promotion; no automatic leader service is required or provided.

Reference executor setup and API contract: [EXECUTION-API.md](docs/EXECUTION-API.md).
The server does not run tenant code. Configure authentication, TLS, RabbitMQ
tenant routing permissions and management endpoint access before remote exposure.

## Database schema — fresh installation

All 14 tables, columns, primary keys, foreign keys, unique indexes and other indexes
are defined directly in the initial schema. No migration statements or seed data
updates are needed for fresh installations. Existing original 0.22.0 databases require the [HTTP schema upgrade](docs/HTTP-DISPATCH.md#existing-installations), then the [event schema upgrade](docs/EVENT-TRIGGERS.md#data-model-and-upgrade). HTTP-enabled installations require only the event upgrade. H2 uses the complete same standalone SQL resource through
`JdbcStore.initialize()`; it may initialize an already-created matching schema without
changing it. PostgreSQL and Oracle scripts are intended to be run once on an empty
dedicated schema.

| Database | SQL file |
|---|---|
| PostgreSQL | `scheduler-persistence/src/main/resources/db/postgresql.sql` |
| Oracle | `scheduler-persistence/src/main/resources/db/oracle.sql` |
| H2 | `scheduler-persistence/src/main/resources/db/h2.sql` |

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

| Table | Purpose |
|---|---|
| TENANTS | Tenant registration |
| EXECUTION_GROUPS | Tenant/group queue routing only |
| JOBS | Handler, payload, configured attempt ceiling |
| SCHEDULES | Cron, trigger settings, next fire, locking version |
| FIRES | Scheduling occurrence ledger |
| BUSINESS_CALENDARS | Immutable calendar revisions |
| CALENDAR_DATES | Holiday / working overrides |
| SCHEDULE_CALENDAR_MEMBERS | Versioned calendar set membership |
| EXECUTIONS | Current execution state and fenced claim |
| EXECUTION_ATTEMPTS | Individual run attempt history |
| EVENT_OUTBOX | Reliable at-least-once publishing |
| EVENT_RECEIPTS | Tenant event history, deduplication and fan-out counts |
| EXECUTORS | Optional worker heartbeat registry |
| MISFIRE_AUDIT | Missed occurrence / release or drop history |

## Scheduling functionality

- Five-field UNIX cron with day-of-month/day-of-week OR semantics when both are
  restricted, ranges, lists, steps and names. No Quartz extensions.
- Time zones and DST: skip gaps; earlier offset on repeated local time.
- Trigger types CRON, ONCE, FIXED_RATE, FIXED_DELAY and EVENT (one per job).
- Pause/resume and manual triggering. Ad-hoc triggers do not move recurring
  schedule and bypass calendar rules; execution windows still apply on claim.
- SKIP, FIRE_ONCE, bounded CATCH_UP, HOLD with recovery audit and release/drop.
- Execution windows, optional overlap ALLOW, WAIT, SKIP; no group-level limit.
- Immutable calendar versions, import/export through JSON/CSV/XLSX; calendar preview,
  revision-impact and expiry checks, preceding/following business day and fiscal
  rules, multiple calendars with AND/OR/exclusions.
- Forecast single job or tenant, read-only, with fixed-delay forecasting limited to
  the next known occurrence; EVENT reports WAITING_FOR_EVENT. Durable execution history and retry attempt history.
- Active-active scheduling acquisition and outbox publisher leasing; no broker
  dependency during schedule configuration and database fire creation.

## Performance and resilience validation

In a maintainer-reported v0.22.0 local MacBook Air M1 test using PostgreSQL and RabbitMQ,
Kalachakra recorded 10,000 simultaneous scheduled occurrences in 26.72 seconds
(374.3 fires/second with batch size 500), with zero duplicate scheduled fires and
all 10,000 outbox events published. Separate tests validated 100-group routing,
broker outage recovery and two active scheduler instances sharing PostgreSQL.
See [performance and functional testing](docs/PERFORMANCE-TESTING.md) for the
configuration, baseline comparison, acceptance criteria, scripts and limitations.
These local measurements are not a production SLA or a job-execution benchmark.

## Documentation

| Document | Contents |
|---|---|
| [QUICKSTART.md](docs/QUICKSTART.md) | Five-minute local scheduling demo |
| [ENTERPRISE_USE_CASES.md](docs/ENTERPRISE_USE_CASES.md) | Enterprise workload examples |
| [CYBER_HYGIENE.md](docs/CYBER_HYGIENE.md) | Security boundaries, benefits and deployment responsibilities |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | High-level architecture, key modules and state transitions |
| [API-REFERENCE.md](docs/API-REFERENCE.md) | All 44 REST operations and curl examples |
| [openapi.json](docs/openapi.json) | Portable OpenAPI definition |
| [CALENDARS.md](docs/CALENDARS.md) | JSON/CSV/XLSX calendar definitions, revisions and assignments |
| [COMPOSITION-AND-FORECAST.md](docs/COMPOSITION-AND-FORECAST.md) | Multiple calendars and forecast |
| [EVENT-TRIGGERS.md](docs/EVENT-TRIGGERS.md) | Event REST API, tenant authentication, idempotency, behaviour and schema upgrade |
| [HTTP-DISPATCH.md](docs/HTTP-DISPATCH.md) | HTTP jobs, outcome semantics, configuration, retries and upgrades |
| [EXECUTION-API.md](docs/EXECUTION-API.md) | Tenant executor configuration, protocol and result reporting |
| [BROKER.md](docs/BROKER.md) | Queue topology, RabbitMQ configuration and retry/DLQ |
| [OPERATIONAL-BEHAVIOUR.md](docs/OPERATIONAL-BEHAVIOUR.md) | Scheduling policies, configuration examples, misfires, recovery, audit and HA scenarios |
| [LOGGING.md](docs/LOGGING.md) | Log levels, correlation, configuration and troubleshooting |
| [PERFORMANCE-TESTING.md](docs/PERFORMANCE-TESTING.md) | Local 10,000-job benchmark, routing, broker recovery, active-active acquisition and reproducible scripts |
| [ROADMAP.md](docs/ROADMAP.md) | Upcoming capabilities, design priorities and delivered milestones |
| [Verification results](verification/RESULTS.md) | Actual test outcomes, reproducibility and limitations |

Monitor `/actuator/health`, `/actuator/metrics` and `/actuator/prometheus`
alongside database and broker monitoring. Logs default to INFO and stdout.
Use `KALACHAKRA_LOG_LEVEL=DEBUG` for per-execution details; avoid full framework
wire/SQL tracing. Protect logs, metrics, Swagger and management endpoints before
remote exposure.

## Operational guarantees and limits

The database CAS prevents duplicate acquisition of the same current schedule
version. The outbox and broker are at-least-once; tenant handlers must use an
execution ID as an idempotency key for external effects. A lease can expire
while old work continues, so lease fencing protects database outcomes, not
external business side effects. Execution APIs are tenant-scoped and require
a configured bearer token. Event REST APIs use a separate tenant event token. Management APIs are intentionally local-only
unless secured by deployment infrastructure. No resource management,
priority or centralized retry scheduling. The reference executor uses a durable
per-group RabbitMQ delay queue; quorum mode uses at-least-once dead-lettering.
Classic mode has weaker broker-side dead-letter guarantees. See [broker guide](docs/BROKER.md).
See verification/RESULTS.md for actual test outcomes and remaining validations.


## What's next?

Kalachakra is actively evolving with a continued focus on simplicity, reliability,
operational resilience and enterprise readiness.

The [development roadmap](docs/ROADMAP.md) tracks upcoming capabilities, including
dependency-aware job scheduling, a web-based management console, deadline alerts and tracking
and further performance and resilience validation.

### Stay connected

- **Star** the repository if you find Kalachakra useful or interesting.
- **Watch → Releases only** to receive notifications about new releases, or watch
  all activity to follow ongoing development.
- **Share your feedback and suggestions** with the maintainer using the contact
  details above.

## Contributing, security and license

- [Contributing](CONTRIBUTING.md) — development and change guidelines.
- [Security policy](SECURITY.md) — private reporting and deployment precautions.
- [Changelog](CHANGELOG.md) — release changes.
- [License](LICENSE) — Apache License 2.0.

This is a pre-1.0 project. Evaluate security, database and broker behavior,
operational resilience and capacity in your own environment before production use.

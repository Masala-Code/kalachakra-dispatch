<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/kalachakra-logo-dark.png">
  <img alt="Kalachakra Dispatch — Wheel of Time" src="assets/kalachakra-logo.png" width="390">
</picture>

# Kalachakra Dispatch — Open Source Distributed Job Scheduler

[![Java CI](https://github.com/Masala-Code/kalachakra-dispatch/actions/workflows/ci.yml/badge.svg)](https://github.com/Masala-Code/kalachakra-dispatch/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://openjdk.org/projects/jdk/21/)

**Simple scheduling. Reliable dispatch.** Kalachakra Dispatch is an open-source distributed job scheduler built in Java, with UNIX Cron Styled scheduling, durable MQ or direct HTTP dispatch, multi-tenancy and deadline alerts. Deploy on-premises or in the cloud using PostgreSQL or Oracle. No Quartz, DAGs, workflows or multi-trigger jobs.

**Why Kalachakra?** Kalachakra (कालचक्र) means **“wheel of time”** in Sanskrit. The name reflects the recurring rhythm of cron schedules and the separation of scheduling from execution: *You define time. Kalachakra takes care of dispatch. Tenants execute.*

### Maintainer & Contact

**Maintainer:** Ravindra P.  
**Email:** [darkavenger57@yahoo.co.in](mailto:darkavenger57@yahoo.co.in)

Feedback, suggestions, enterprise adoption enquiries and technical discussions are welcome.
For security vulnerability reporting, please follow the [security policy](SECURITY.md).

**[Get started in 5 minutes](docs/QUICKSTART.md)** ·
[Product website](https://masala-code.github.io/kalachakra-dispatch/) ·
[Architecture](docs/ARCHITECTURE.md) ·
[Enterprise use cases](docs/ENTERPRISE_USE_CASES.md) ·
[Cyber hygiene](docs/CYBER_HYGIENE.md) ·
[Roadmap](docs/ROADMAP.md) ·
[Download v0.24.0](https://github.com/Masala-Code/kalachakra-dispatch/releases/tag/v0.24.0)

## How Kalachakra differs

**Schedule centrally. Dispatch reliably. Execute independently.**

Kalachakra combines focused scheduling, a transactional outbox and tenant-owned
execution. It is a scheduling and dispatch service, not a workflow or business
execution engine.

![Operating model: management API, scheduler, transactional outbox, MQ publisher or HTTP dispatcher, tenant-owned execution, optional deadline monitor and email/webhook alert delivery](assets/architecture-overview.png)

- **Transactional outbox:** Scheduling and dispatch intent are committed atomically.
  A broker outage does not prevent recording due occurrences while the database is
  healthy; publishing resumes when the broker recovers.
- **Independent, active-active roles:** Scheduler, MQ publisher, HTTP dispatcher and
  API can run together or separately, using the shared database without a separate
  leader service.
- **Tenant-owned execution:** Durable tenant/group queues and an authenticated,
  language-independent execution API let tenants manage their own workloads,
  resources and retries.
- **Cyber hygiene by architecture:** Execution IDs on the broker, scoped callbacks
  and no executor database credentials reduce the need to centralize privileged
  access. See [cyber hygiene](docs/CYBER_HYGIENE.md).
- **Focused infrastructure / low operational footprint:** A lightweight JVM
  application, PostgreSQL or Oracle, and RabbitMQ only when using MQ dispatch.
  No workflow engine, central worker fleet or additional coordination service is
  required. Local development runs with embedded H2.
- **Job Dispatch:** Choose `MQ` (default) or `HTTP` per job. The same scheduler
  and outbox support durable queue delivery or direct invocation of approved HTTP
  endpoints, including authenticated asynchronous completion.
  See [HTTP dispatch](docs/HTTP-DISPATCH.md).

### Scheduling and execution operating models

| Platform | Representative operating model | Execution mechanism |
|---|---|---|
| [Rundeck](https://docs.rundeck.com/6.0.0/manual/projects/node-execution/) | Server–Node | Remote execution through node-executor plugins such as SSH. |
| [Apache DolphinScheduler](https://dolphinscheduler.apache.org/) | Master–Worker | Distributed task scheduling to worker groups. |
| [Control-M](https://docs.bmc.com/xwiki/bin/view/Control-M-Orchestration/Control-M/workloadautomation/Control-M-Automation-API/ctmapi9211/) | Server–Agent | Job submission to agents installed on application hosts. |
| [Apache Airflow (CeleryExecutor)](https://airflow.apache.org/docs/apache-airflow-providers-celery/stable/celery_executor.html) | Scheduler–Broker–Worker | Tasks are queued through a message broker and executed by Celery workers. |
| **Kalachakra Dispatch** | **Transactional outbox–MQ or HTTP** | Independent publisher sends work to durable tenant/group queues or an HTTP dispatcher invokes approved endpoints; tenants own execution. |

This comparison illustrates representative execution architectures, not feature
completeness, performance or product superiority. Other products may support
alternative operating models. Product names identify their respective products;
Kalachakra is not affiliated with or endorsed by them.

## Scheduling capabilities

| Capability | Support |
|---|---|
| Cron and triggers | Five-field UNIX cron (day-of-month/day-of-week OR semantics), CRON, ONCE, FIXED_RATE, FIXED_DELAY, EVENT; one trigger per job |
| Schedule controls | Pause, resume, on-demand trigger, execution windows and optional job-level overlap policies (ALLOW, WAIT, SKIP) |
| Business calendars | Versioned calendars, JSON/CSV/XLSX import/export, composition, business-day rules and previews |
| Time zones | Named zones; skip DST gaps, use earlier offset on repeated local times |
| Recovery | SKIP, FIRE_ONCE, bounded CATCH_UP, HOLD; misfire audit and release/drop |
| Forecasting | Read-only single-job or tenant forecast; fixed-delay and event-specific limits |
| Dispatch | Transactional outbox, confirmed at-least-once MQ publishing to tenant/group queues or direct HTTP dispatch |
| Execution tracking | Fenced claims, attempts, outcomes, retry history and executor heartbeats |
| Deadline alerts | Optional per-job completion deadlines; email or webhook notifications |
| Events | Tenant-authenticated named events, durable receipts and duplicate-event prevention |

See [operational behaviour](docs/OPERATIONAL-BEHAVIOUR.md) for detailed
policy semantics, recovery, failure scenarios and configuration.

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

## Performance and resilience validation

In a maintainer-reported v0.22.0 local MacBook Air M1 test using PostgreSQL and RabbitMQ,
Kalachakra recorded 10,000 simultaneous scheduled occurrences in 26.72 seconds
(374.3 fires/second with batch size 500), with zero duplicate scheduled fires and
all 10,000 outbox events published. Separate tests validated 100-group routing,
broker outage recovery and two active scheduler instances sharing PostgreSQL.
See [performance and functional testing](docs/PERFORMANCE-TESTING.md) for the
configuration, baseline comparison, acceptance criteria, scripts and limitations.
These local measurements are not a production SLA or a job-execution benchmark.

## Technology stack

| Layer | Technology |
|---|---|
| Runtime | Java 21, Spring Boot, Maven |
| Scheduling | cron-utils and Java time API (no Quartz) |
| Persistence | Spring JDBC / HikariCP; PostgreSQL, Oracle, H2 (local); no ORM |
| Dispatch | Spring AMQP / RabbitMQ; Java HTTP client |
| APIs and files | Spring MVC, Springdoc OpenAPI / Swagger UI, Apache POI, Commons CSV |
| Observability and tests | SLF4J, Logback, Micrometer, Actuator, Prometheus and JUnit |

See the [deployment guide](docs/DEPLOYMENT.md#technology-stack) for component
versions, build requirements and configuration.

## Build and explore

- **First time?** Follow the [five-minute quick start](docs/QUICKSTART.md).
  No external database or RabbitMQ is needed for the local demo.
- **From source:** With JDK 21 and Maven 3.9+, run `mvn clean verify`.
  Start the server with `java -jar scheduler-app/target/scheduler-app-0.24.0.jar`.
- **Interactive API:** Open [Swagger UI](http://localhost:8080/swagger-ui.html)
  after starting the server. The [API reference](docs/API-REFERENCE.md)
  includes all 50 REST operations and examples.
- **Deployment:** See [installation and deployment](docs/DEPLOYMENT.md) for
  PostgreSQL/Oracle scripts, RabbitMQ, HTTP dispatch and independent roles.

**Release v0.24.0:** Deadline alerts and tracking, with optional email and webhook notifications. For an existing v0.23.0 database, apply the [deadline migration](docs/DEADLINE-ALERTS.md#database-upgrade) once. Older schemas require the applicable [HTTP](docs/HTTP-DISPATCH.md#existing-installations) and [event](docs/EVENT-TRIGGERS.md#data-model-and-upgrade) migrations first. Fresh installations use the standalone schema. See the [changelog](CHANGELOG.md).

## Documentation

| Topic | Guides |
|---|---|
| Getting started | [Quick start](docs/QUICKSTART.md) · [Installation and deployment](docs/DEPLOYMENT.md) |
| Architecture | [Architecture and data model](docs/ARCHITECTURE.md) · [Cyber hygiene](docs/CYBER_HYGIENE.md) · [Enterprise use cases](docs/ENTERPRISE_USE_CASES.md) |
| Scheduling | [Operational behaviour](docs/OPERATIONAL-BEHAVIOUR.md) · [Deadline alerts](docs/DEADLINE-ALERTS.md) · [Dependency-aware scheduling (in development)](docs/JOB-DEPENDENCIES.md) · [Business calendars](docs/CALENDARS.md) · [Composition and forecast](docs/COMPOSITION-AND-FORECAST.md) · [Event triggers](docs/EVENT-TRIGGERS.md) |
| Dispatch and execution | [RabbitMQ](docs/BROKER.md) · [HTTP dispatch](docs/HTTP-DISPATCH.md) · [Execution API](docs/EXECUTION-API.md) |
| APIs | [REST API reference](docs/API-REFERENCE.md) · [OpenAPI JSON](docs/openapi.json) |
| Operations | [Logging](docs/LOGGING.md) · [Performance testing](docs/PERFORMANCE-TESTING.md) · [Verification results](verification/RESULTS.md) |
| Evolution | [Roadmap](docs/ROADMAP.md) · [Changelog](CHANGELOG.md) |

## Operational guarantees and limits

Database compare-and-set acquisition guards against duplicate scheduled fires.
Outbox delivery is at-least-once, not exactly-once business execution; tenant
executors must use execution IDs for idempotency. Lease fencing protects
recorded outcomes, not external effects. Configure management access, TLS,
broker ACLs and tenant authentication before remote exposure.

This is a pre-1.0 project. The design is not a security certification or
production HA guarantee. Evaluate security, external database and broker
behaviour, resilience and capacity in your own environment. See the
[verification results](verification/RESULTS.md) for remaining validations.

## What's next?

Kalachakra is actively evolving with a continued focus on simplicity, reliability,
operational resilience and enterprise readiness.

The [development roadmap](docs/ROADMAP.md) tracks upcoming capabilities, including
dependency-aware job scheduling, a web-based management console,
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

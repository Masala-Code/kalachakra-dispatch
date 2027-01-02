# Kalachakra Dispatch — architecture and key module design (v0.24.0)

## 1. Purpose and scope

A database-backed scheduler supporting UNIX Cron Styled five-field expressions and simple non-cron triggers, including named EVENT notifications.
The platform determines **when** a job should fire; tenant-side services or executors determine
**how** to execute it. The scheduler does not host arbitrary tenant business code,
DAGs or workflows. One job maps to exactly one schedule. A schedule can reference
multiple immutable business-calendar revisions.

Core responsibilities: validation, next-fire calculation, persistent job and
schedule, concurrent acquisition, misfire recovery, pause/resume/adhoc execution,
outbox publishing, timezone/DST correctness, audit, optional overlap controls and
optional execution deadline monitoring and notifications.

## 2. High-level architecture (logical)

### Operating model

![Operating model](../assets/architecture-overview.png)

### Enterprise deployment

![Enterprise deployment architecture](../assets/deployment-architecture.png)

Dashed paths denote authenticated tenant execution callbacks, not direct
database access. Solid paths depict configuration, acquisition, dispatch and
notification delivery. Amber identifies optional deadline roles and outbound
notifications, independently coordinated through the shared database.

### Security and trust boundaries

![Security and trust boundaries](../assets/security-architecture.png)

These are logical boundaries, not automatic network segregation. Configure SMTP
relay and recipient policies, approved webhook origins, scoped credentials, TLS
and outbound egress controls. Notifications exclude job payloads and execution
claim tokens. See [Cyber hygiene](CYBER_HYGIENE.md) and
[Deadline alerts](DEADLINE-ALERTS.md) for deployment controls.

### Direct HTTP dispatch

Each job selects MQ (default) or HTTP. Schedule acquisition and atomic fire/execution/outbox creation remain unchanged. The HTTP dispatcher claims only HTTP outbox records containing snapshotted invocation settings, calls the approved endpoint outside the database transaction, and records a fenced outcome and attempt. Its bounded worker pool runs independently of the scheduler and MQ publisher. HTTP-only deployments need no RabbitMQ or reference executor. A 202 response can await a tenant-authenticated completion callback. See [HTTP-DISPATCH.md](HTTP-DISPATCH.md) for the full outcome and retry contract.

### Deadline monitoring and notification

A job owner defines an optional completion deadline via the management API.
The execution snapshots its deadline policy; the indexed monitor evaluates due
rows and records breaches durably. The independent alert publisher claims those
records and sends email or webhook notifications, with bounded retries and delivery
audit. Both optional roles use the existing database; no RabbitMQ or separate
coordinator is required for alerts. See [Deadline alerts](DEADLINE-ALERTS.md).

### Logical flow (MQ, HTTP and deadline paths)

```mermaid
flowchart LR
  E[External event producer] --> EV[Event REST API]
  EV --> DB
  U[Operator or tenant management client] --> API[Management and Calendar REST APIs]
  API --> DB[(Shared Oracle / PostgreSQL / H2)]
  S1[Scheduler instance A] --> DB
  S2[Scheduler instance B] --> DB
  DB -->|MQ| P[Outbox publisher instances]
  P --> Q1[Finance linux queue]
  P --> Q2[Payments batch queue]
  Q1 --> W1[Finance executor JVMs]
  Q2 --> W2[Payments executor JVMs]
  DB -->|HTTP| H[HTTP dispatcher instances]
  H -->|Request| M[Tenant-approved microservice]
  M -->|Response| H
  H -->|Fenced outcome| DB
  W1 --> X[Execution callback API]
  W2 --> X
  M -. Optional completion callback .-> X
  X --> DB
  DB <-->|Due deadlines / breach audit| DM[Deadline monitor - optional]
  DB <-->|Claim / delivery outcome| AP[Alert publisher - optional]
  AP --> SMTP[SMTP relay]
  AP --> WH[Approved webhook]
```

- REST application, scheduler, MQ publisher, HTTP dispatcher, deadline monitor
  and alert publisher are configurable roles of one executable server JAR. Each
  runtime role can run on separate VMs; API-only disables all five runtime flags.
  Deadline monitoring and alert publishing are independently enabled and use the
  same database. SMTP is required only for email delivery.
- All server nodes sharing one scheduler database see the same schedules and
  execution ledger. No separate coordinator, election service or cluster-wide lock.
- A tenant/group routes to `kalachakra.<tenant>.<group>`; queues contain execution
  IDs, not command scripts or DB credentials. Different groups may reside on
  different machines. Actual broker capacity needs measurement.
- The optional reference executor uses RabbitMQ plus authenticated HTTP. A custom
  tenant executor can implement the same protocol in another language.
- Swagger/OpenAPI lives on the application API boundary; it has no role in firing.

## 3. Maven modules and dependencies

```mermaid
flowchart TD
  App[scheduler-app] --> Runtime[scheduler-runtime]
  App --> Store[scheduler-persistence]
  App --> Core[scheduler-core]
  App --> Transport[dispatch-transport]
  Runtime --> Store
  Runtime --> Core
  Runtime --> Transport
  Runtime --> HTTP[dispatch-http]
  HTTP --> Core
  Store --> Core
  Store --> SpringJDBC[Spring JDBC / TX]
  Executor[tenant-executor] --> Transport
```

Production dependencies are shown; test-only dependencies omitted.

| Module | Principal types | Responsibility |
|---|---|---|
| scheduler-core | Schedule, Fire, MisfireAudit, ScheduleSettings, CalendarInput, BusinessCalendar, SingleBusinessCalendar, CompositeBusinessCalendar, CalendarComposition, CronEngine, Scheduler, ScheduleRepository | Pure-Java domain, calculation, policy and repository contract; no Spring, RabbitMQ, POI or JDBC store |
| scheduler-persistence | JdbcStore, PlatformStore, DeadlineStore, DependencyStore | Spring JDBC, SQL, database clock, CAS, transactions, route metadata, execution attempts, outbox, deadlines, alert delivery and schema |
| scheduler-runtime | SchedulerCycle, OutboxPublisher, HttpDispatcher, DeadlineMonitor, AlertPublisher, AlertNotifier | Scheduling, dispatch, deadline evaluation and alert publishing passes independent of Spring lifecycle |
| scheduler-app | PlatformApplication, PlatformConfiguration, ManagementApi, CalendarApi, ExecutionApi, EventApi, CalendarFiles, SchedulerLifecycle, OutboxPublisherLifecycle, HttpDispatcherLifecycle, DeadlineMonitorLifecycle, AlertPublisherLifecycle, EmailNotifier, WebhookNotifier, RuntimeTask, SchedulerMetrics, OpenApiConfiguration | Configuration and startup, REST, notification adapters, file import/export, periodic threads, metrics and Swagger |
| dispatch-http | HttpTransport | Bounded Java HTTP client, tenant origin allowlist and scoped bearer credentials |
| dispatch-transport | Broker, RabbitBroker, ExecutionGateway | Spring AMQP adapter, durable per-group topology, cached channels, confirmed publication, push listeners and tenant callback contract |
| tenant-executor | ExecutorRuntime, Worker, HttpExecutionGateway, JobHandler, CommandJobHandler | Independent worker lifecycle, local execution, claim and renewal, acknowledgment and retry |

The core engine depends on ScheduleRepository, not JdbcStore. It declares no checked SQL exceptions and imports no Spring or JDBC classes.
PlatformStore delegates schedule persistence to JdbcStore and registers the
fire hook in the same Spring-managed JDBC transaction; no runtime/persistence
dependency cycle.

### Java package layout

All packages use `io.kalachakra.dispatch`.

| Module | Packages |
|---|---|
| scheduler-core | domain, domain.calendar, cron, engine, repository |
| scheduler-persistence | persistence, persistence.jdbc |
| scheduler-runtime | runtime.scheduling, runtime.publishing, runtime.deadline |
| scheduler-app | app.api, app.calendar, app.config, app.lifecycle, app.metrics, app.deadline |
| dispatch-transport | transport |
| dispatch-http | http |
| tenant-executor | executor |

### Persistence implementation

- `JdbcStore` manages schedules, calendars and versioned acquisition; `PlatformStore` manages job routing, execution history and the outbox.
- Spring JDBC (`JdbcTemplate`, `NamedParameterJdbcTemplate`) handles parameter binding and resource management. A shared `JdbcTransactionManager` and `TransactionTemplate` preserve atomic schedule/job and schedule/fire/outbox writes.
- Version CAS and lease/token checks coordinate concurrent instances. SQL failures roll back the transaction; management/calendar APIs map integrity conflicts to HTTP 409 and database failures to 503.
- No JPA, Hibernate or generic persistence framework. H2 can initialize locally; Oracle and PostgreSQL use the supplied fresh-installation DDL.

Transaction boundaries and the complete data model are described below.

## 4. Data model and transaction boundaries

```mermaid
erDiagram
  TENANTS ||--o{ EXECUTION_GROUPS : owns
  TENANTS ||--o{ JOBS : owns
  EXECUTION_GROUPS |o--o{ JOBS : routes_MQ
  SCHEDULES ||--|| JOBS : defines
  SCHEDULES ||--o{ FIRES : generates
  TENANTS ||--o{ EVENT_RECEIPTS : receives
  EVENT_RECEIPTS |o--o{ FIRES : triggers
  SCHEDULES ||--o{ MISFIRE_AUDIT : records
  SCHEDULES ||--o{ SCHEDULE_CALENDAR_MEMBERS : references
  BUSINESS_CALENDARS ||--o{ SCHEDULE_CALENDAR_MEMBERS : included_or_excluded
  BUSINESS_CALENDARS ||--o{ CALENDAR_DATES : exceptions
  FIRES ||--o| EXECUTIONS : execution_id
  EXECUTIONS ||--o{ EXECUTION_ATTEMPTS : attempts
  EXECUTIONS ||--o| EVENT_OUTBOX : publishes
  EXECUTIONS ||--o| DEADLINE_ALERTS : breaches
  EXECUTORS }o..|| EXECUTION_GROUPS : logical_queue
  SCHEDULES {
    varchar event_name
  }
  FIRES {
    varchar event_receipt_id
  }
  EVENT_RECEIPTS {
    varchar event_id
    varchar event_name
    varchar tenant_id
  }
  JOBS {
    varchar dispatch_type
    varchar http_url
  }
  EXECUTIONS {
    varchar dispatch_type
    varchar http_url
  }
  EVENT_OUTBOX {
    varchar dispatch_type
  }
```

Execution groups route MQ jobs only; HTTP jobs have no execution group. HTTP invocation settings are snapshotted on execution creation; the outbox stores the dispatch type. The diagram shows selected dispatch fields, not the full schema.

The legacy single-calendar reference is stored in schedules.calendar_id. An
execution uses the same ID as its fire and outbox row. EXECUTORS relates by
queue name, not FK. The platform creates the job/schedule pair and fire/execution/
outbox trio transactionally; the schema itself also supports standalone core
schedule tests without job metadata. See the [schema scripts](../scheduler-persistence/src/main/resources/db)
for the exact 17-table physical definitions.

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
| EXECUTIONS | Current execution state, fenced claim and deadline snapshot |
| DEADLINE_ALERTS | Breach audit and independent leased notification delivery |
| EXECUTION_ATTEMPTS | Individual run attempt history |
| EVENT_OUTBOX | Reliable at-least-once publishing |
| EVENT_RECEIPTS | Tenant event history, deduplication and fan-out counts |
| EXECUTORS | Optional worker heartbeat registry |
| MISFIRE_AUDIT | Missed occurrence / release or drop history |

| Transaction | Changes |
|---|---|
| Job registration | Insert SCHEDULES and JOBS together |
| Event ingestion | Insert unique tenant event receipt, CAS matched eligible schedules and insert fire/execution/outbox records atomically; commit counts |
| Firing | CAS SCHEDULES version, insert FIRES, EXECUTIONS, EVENT_OUTBOX and MISFIRE_AUDIT where applicable |
| Calendar reassignment | CAS schedule version and insert/update versioned membership |
| Publisher claim | Conditional update EVENT_OUTBOX READY or expired SENDING to SENDING with token and lease |
| Execution claim | Lock schedule and execution rows, enforce window/overlap, insert EXECUTION_ATTEMPTS and update EXECUTIONS |
| Execution completion | Verify token and attempt, update EXECUTIONS and EXECUTION_ATTEMPTS in one transaction |
| Held recovery | Release/drop execution and outbox with misfire audit in one transaction |

New installations use complete create scripts, not a series of schema upgrades.
Timestamps in ledger tables are epoch milliseconds; cron timezone is a named
ZoneId; calendar dates are ISO local dates.

## 5. Scheduling flow — active-active

```mermaid
sequenceDiagram
  participant L as SchedulerLifecycle
  participant C as SchedulerCycle
  participant S as Scheduler
  participant R as ScheduleRepository / JdbcStore
  participant D as Database
  L->>C: tick(batch)
  C->>R: recover fixed-delay terminal executions via PlatformStore
  C->>S: tick(batch)
  S->>R: database now and due schedules
  R->>D: query due rows ordered by next fire
  loop Each candidate
    S->>S: evaluate cron/calendar/window/misfire and next fire
    S->>R: change(before, after, fires, audit)
    R->>D: conditional version update
    alt Version matches
      R->>D: insert fire, execution, outbox and audit
      R->>D: commit
    else Another node advanced version
      R->>D: rollback / no fire
    end
  end
  S-->>C: committed fire count
```

SchedulerLifecycle starts RuntimeTask, a single scheduled thread with fixed delay
between invocations; it records successful cycles and counts. SchedulerCycle
reconciles fixed-delay completion first, then calls Scheduler.tick. The scheduler
uses database time, bounded due selection and a schedule version compare-and-set
(CAS). Concurrent instances may read the same row; only the successful version
update can commit the corresponding occurrence. A failed transaction rolls back
both schedule advancement and outbox creation. This prevents scheduler-created
duplicate occurrences for one version, not exactly-once tenant side effects.

### Scheduling policy design

- CronEngine uses five-field UNIX cron validation and predicts the next eligible
  local timestamp. Named timezone rules skip DST gaps and select the earlier
  offset on ambiguous local time. The scheduled instant is recorded in UTC.
- ScheduleSettings represents execution window, overlap, trigger, timing anchor
  and maximum lateness. The persisted settings field is encoded by that class.
- CRON, ONCE, FIXED_RATE, FIXED_DELAY replace the same single trigger.
  Fixed delay waits for terminal scheduled execution, then schedules from
  terminal timestamp plus interval; the recovery pass repairs after restart.
- SKIP advances past missed opportunities; FIRE_ONCE coalesces; CATCH_UP
  creates a bounded set; HOLD creates held executions and outbox rows that
  require explicit release or drop. The grace threshold distinguishes ordinary
  latency from misfire. MISFIRE_AUDIT records ranges, not necessarily one row
  for every omitted occurrence.
- Pause prevents future recurring acquisition, not execution of prior fires;
  resume skips elapsed pause time; ad-hoc trigger leaves recurring next fire.
- Execution window filters recurring candidates and checks the current time
  again at executor claim. Optional overlap is job-local lease admission.
  A lease does not itself terminate an old process.

### Event-driven scheduling

The authenticated Event API invokes the existing PlatformStore transaction directly. The receipt is unique by tenant and producer ID; it queries indexed named event schedules, evaluates pause/calendar eligibility and reuses the Scheduler CAS and fire hook. One transaction commits all matching fires and receipt counts or rolls back. The clock-based scheduler never polls event-only jobs (NEVER sentinel). No dedicated engine or additional runtime. See [event triggers](EVENT-TRIGGERS.md) for the complete API and failure contract.

## 6. Calendar and forecasting design

BusinessCalendar is the interface; SingleBusinessCalendar defines weekday and
date exceptions; CompositeBusinessCalendar combines included members via AND
or OR with exclusions as holiday vetoes. CalendarComposition stores IDs and
mode. CalendarInput is a domain-level JSON/import definition. CalendarFiles is
application infrastructure using POI and Commons CSV, not core logic.

Each revision is immutable; the assignment points to a specific revision.
Legacy simple calendars and versioned calendars coexist. Creating a revision
does not mutate jobs. The impact endpoint previews next-fire changes; assign
the new revision explicitly. Calendar rules include business day,
first/last business day, last fiscal-quarter day and preceding/following
business-day adjustment. Use the job timezone to interpret local dates.

Forecast is read-only: it resolves the same calendars and rules, iterates
eligible future times, and merges results by instant across jobs. It does not
write schedules, fires or a forecast table. Paused, consumed one-time and
waiting fixed-delay jobs have explicit notes; fixed-delay future runs beyond
the currently knowable occurrence cannot be predicted. EVENT schedules report WAITING_FOR_EVENT; there is no predicted timestamp. Limit and horizon
bounds prevent expensive unbounded requests.

## 7. Dispatch and execution lifecycle

### MQ dispatch

HTTP uses the same durable ledger but bypasses this MQ sequence.

```mermaid
sequenceDiagram
  participant P as OutboxPublisher
  participant D as Database
  participant Q as RabbitMQ queue
  participant W as Tenant worker
  participant A as ExecutionApi
  P->>D: claim eligible outbox token and lease
  P->>Q: publish execution ID with confirmation
  Q-->>P: confirmation
  P->>D: token-fenced mark SENT
  Q->>W: delivery
  W->>A: claim(group, random token, lease)
  A->>D: claim + attempt insert
  A-->>W: CLAIMED + handler/payload/attempt
  W->>W: invoke locally configured JobHandler
  W->>A: renew lease while running
  W->>A: complete(token, attempt, outcome, result)
  A->>D: commit execution and attempt
  A-->>W: 204
  alt RETRY
    W->>Q: publish same ID to retry queue, await confirm, ack original
  else FAILED
    W->>Q: publish same ID to DLQ, await confirm, ack original
  else SUCCEEDED
    W->>Q: acknowledge
  end
```

OutboxPublisherLifecycle opens RabbitBroker, schedules OutboxPublisher.tick and
closes resources at shutdown. Publisher claims READY rows (or expired SENDING)
with a lease and token; on failure it applies bounded backoff and returns them
to READY. Broker confirmations precede marking SENT. Crash between confirmation
and commit can cause duplicate delivery.

Worker receives one ID, claims it through authenticated API, renews its lease,
runs the registered local handler and reports a fenced outcome. TERMINAL messages
never rerun handlers; SUCCEEDED/SKIPPED are acknowledged and FAILED goes to DLQ.
BUSY messages are transferred to the delayed retry queue; REJECTED messages go to DLQ.
Spring AMQP uses a long-lived manual-ack listener with prefetch 1 per slot. Completion for an already-recorded identical
attempt is idempotent. Lost lease or conflicting completion prevents a stale
worker recording success. Tenant handlers must use execution IDs for idempotency.

### Direct HTTP dispatch

```mermaid
sequenceDiagram
  participant H as HttpDispatcher
  participant D as Database
  participant M as Tenant microservice
  participant A as ExecutionApi
  H->>D: claim HTTP outbox and execution with lease
  D-->>H: execution ID, attempt and HTTP settings
  H->>M: HTTP request with idempotency key
  alt 2xx except 202 (completed work)
    M-->>H: success response
    H->>D: commit SUCCEEDED and SENT
  else 202 with callback configured
    M-->>H: accepted
    H->>D: record SENT / RUNNING and callback lease
    M->>A: authenticated terminal completion
    A->>D: commit fenced outcome and attempt
    A-->>M: 204
  else Error / timeout / unconfirmed outcome
    H->>D: record failure or durable idempotent retry
  end
```

The callback can arrive before acceptance is recorded; a committed terminal outcome is not overwritten. The dispatcher recovers expired claims and callback waits. Automatic HTTP retries require explicit idempotency and remaining attempts. See [HTTP dispatch](HTTP-DISPATCH.md) for the detailed outcome contract.

| Execution state | Meaning |
|---|---|
| HELD | Recovery occurrence awaiting operator decision |
| PENDING | Eligible for MQ tenant claim or HTTP dispatch |
| RUNNING | An executor or HTTP dispatcher holds a live claim, or HTTP callback is awaited |
| SUCCEEDED / FAILED / SKIPPED | Terminal result; no further attempts |

| Outbox state | Meaning |
|---|---|
| HELD | Not publishable |
| READY | Available or waiting for retry time |
| SENDING | MQ publisher or HTTP dispatcher lease acquired |
| SENT | Confirmed MQ publication or HTTP response/acceptance recorded; not necessarily business success |
| CANCELLED | Held occurrence dropped or HTTP dispatch refused/uncertain without retry |

MQ tenant RETRY completes the current attempt, releases the claim to PENDING and
keeps the same execution ID; tenant chooses timing. The reference executor
confirms publication to the group's durable retry queue, acknowledges the
original delivery and frees the slot. Queue TTL and a dead-letter exchange
return the ID to the execution queue. The scheduler does not create another
occurrence. The [broker guide](BROKER.md) describes topology and reliability.

## 8. HA, scaling and operational failure modes

| Scenario | Behavior |
|---|---|
| One scheduler process stops | Surviving DB-connected nodes continue; CAS prevents competing version commits |
| All schedulers down | On restart, misfire grace and configured recovery policy decide missed occurrences |
| Database unavailable | Scheduler/publisher cannot safely advance; retry polling when DB returns |
| Broker unavailable | Outbox retains work and retries publishing |
| Publisher dies after broker confirm | Expired lease causes redelivery; same ID permits deduplication |
| Tenant executor stops | Broker redelivers unacknowledged work; claim lease expires; attempt audit records outcome uncertainty |
| HTTP endpoint unavailable | Bounded retry only if idempotency is enabled and attempts remain; otherwise FAILED with uncertainty where appropriate |
| Callback lost | Retry identical token/attempt request; terminal result is fenced and idempotent |

Scale scheduler, publisher and HTTP dispatcher nodes independently against shared DB;
scale tenant workers by queue and local slots. Active-active uses the database,
not distributed computing infrastructure. For production use HA database and
broker infrastructure (MQ deployments only) with appropriate backups, TLS, authentication and tenant
ACLs. Active/passive is also possible by disabling the runtime roles on standby.
No central job priority or execution-group concurrency. Per-job overlap is optional.

Monitor outbox backlog, last scheduler success, publisher failures, calendar expiry
and executor heartbeats. The 1000-logical-queue simulation is not a broker load
certification. Local single-node RabbitMQ tests and executable smoke passed; live Oracle/PostgreSQL, broker cluster failover and production sizing remain unverified.
Management REST and Swagger must be restricted to authorized operators; tenant
bearer tokens protect callback endpoints, not management endpoints.

## Deadline alert runtime

The job policy is snapshotted on execution creation. The indexed deadline monitor acquires only due execution rows using a conditional update; it persists the breach and alert together. Terminal completion resolves the deadline in the same execution transaction, including late completions when the monitor is offline. The independent alert publisher claims alert rows with expiring tokens, sends email or HTTP outside the transaction and records accepted delivery or a bounded retry. The notification outbox does not modify job execution state. See [Deadline alerts](DEADLINE-ALERTS.md).

## Observability

All modules use the SLF4J facade; the deployable server and reference executor use Logback. Logs are correlated with execution IDs, schedule IDs, queues and attempts, not credentials or payloads. See [Logging architecture and operator guide](LOGGING.md). Database audit remains authoritative.

## Dependency-aware dispatch gate

The existing scheduler cycle reconciles due dependency gates through DependencyStore. Fire creation and prerequisite snapshots are atomic; evaluation releases or cancels the existing outbox in the same transaction as the execution status. See [design and data model](JOB-DEPENDENCIES.md).

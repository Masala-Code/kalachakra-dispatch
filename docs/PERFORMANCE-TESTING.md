# Performance and functional testing

Kalachakra Dispatch 0.22.0 — maintainer-reported local test results, 30 December 2026.
The objective is to validate timely scheduling, durable dispatch, routing isolation
and distributed acquisition. Tenant workload execution is deliberately outside this
benchmark.

## Environment

- MacBook Air M1; local PostgreSQL and local RabbitMQ.
- Java/Spring Boot scheduler application, using the standard scheduling and outbox loops.
- One scheduler and one outbox publisher in the same JVM for timed runs.
- One tenant, one execution group, no consuming executors; all 10,000 schedules
  are due at the same minute. The second timed run changes only batch size.
- UNIX five-field cron in UTC, `FIRE_ONCE` misfire policy, one attempt per job.
  Times in the results table are displayed in IST (UTC+05:30).
- Database/broker versions, resource utilization and exact runtime pool sizes were
  not recorded for these runs.

## Performance results

| Metric | A: default batch | B: tuned batch |
|---|---:|---:|
| Scheduled jobs | 10,000 | 10,000 |
| Batch size | 100 | 500 |
| Polling delay | 1,000 ms | 1,000 ms |
| Scheduled time (IST) | 14:46:00 | 15:46:00 |
| First fire recorded (IST) | 14:46:00.323 | 15:46:00.780 |
| Last fire recorded (IST) | 14:47:48.548 | 15:46:26.715 |
| First fire latency | 323 ms | 780 ms |
| Mean fire latency | 54,651.59 ms | 13,299.50 ms |
| P95 fire latency | Not recorded | 25,204.50 ms |
| Maximum latency | 108,548 ms | 26,715 ms |
| Total scheduling time | 108.548 s | 26.715 s |
| Effective scheduling throughput | 92.1 jobs/s | 374.3 jobs/s |
| Fires / executions / SENT outbox events | 10,000 each | 10,000 each |
| RabbitMQ ready messages | 10,000 | 10,000 |
| Duplicate scheduled fires | 0 | 0 |
| Outcome | PASS | PASS |

The tuned batch delivered **4.06× effective scheduling throughput** and reduced
mean latency by **75.7%**. A larger batch does not guarantee lower latency for
every individual job (the first recorded fire was later in run B).
This result establishes a useful tuning option, not a universal default or capacity
limit. The remaining settings (batch 1,000 and shorter polling intervals) were
not tested and are deferred.

### Metric definitions

- Fire latency = `fires.recorded_at - fires.scheduled_at` (milliseconds).
- Total scheduling time = last recorded fire minus the common scheduled time.
- Effective scheduling throughput = number of fires / total scheduling seconds.
- P95 = 95th percentile of individual fire latencies.
- SENT outbox counts and RabbitMQ ready counts establish eventual dispatch at the
  verification point, **not** time-to-publish or message-delivery latency. No
  consumer ran during these tests; therefore these are not job completion metrics.
- Registration time is separate from scheduling time.

Each timed configuration was measured once, not a statistical repeat-run benchmark.
In particular, the result does not imply exactly-once messaging or execution.

## Functional and resilience results

The following acceptance criteria were confirmed by the maintainer on the local
PostgreSQL/RabbitMQ setup. Earlier smaller registration runs (100 and 1,000 jobs)
also passed.

| ID | Scenario | Acceptance criteria / observed result | Status |
|---|---|---|---|
| P1.1 | Simultaneous scheduling: 10,000 jobs, one tenant/group | 10,000 fires, executions, SENT outbox events and ready messages; zero unpublished events and duplicate fires | PASS |
| P1.2 | Group routing: 1,000 jobs, one tenant, 100 groups | 100 execution queues and 100 DLQs; 10 messages per execution queue; 1,000 total ready messages; no duplicate fires | PASS |
| P1.3 | RabbitMQ unavailable when 1,000 schedules become due | Scheduling persists despite broker outage; publication recovers after broker restart without application restart; 1,000 SENT and ready messages; no duplicate scheduled fires | PASS |
| P1.4 | Two active scheduler JVMs sharing PostgreSQL, one publisher; 10,000 simultaneous jobs | All acceptance criteria confirmed, including 10,000 fires, executions, SENT events and ready messages; zero duplicate scheduled fires | PASS |
| P2-A | Batch 100, poll 1,000 ms | All counts reconciled; baseline timing captured | PASS |
| P2-B | Batch 500, poll 1,000 ms | All counts reconciled; timing captured; zero duplicate fires | PASS |

P1.4 validates competing scheduler acquisition; no two-JVM throughput comparison
was captured. Abrupt peer termination on PostgreSQL was not part of this local run.

### Existing automated functional verification

See [verification results](../verification/RESULTS.md) for the separate automated
test campaign on 29 December 2026 and its reproducible commands. That campaign
covered cron and schedule policies, calendar composition/revisions, forecasting,
transaction rollback, concurrent acquisition and outbox claims, REST operations,
logging, executable broker dispatch and tenant execution/retry outcomes, and H2
TCP two-JVM peer termination. These tests complement the local PostgreSQL results;
they are not all native PostgreSQL or Oracle integration tests.

## Reproduce the tests

Use a disposable local database/schema and RabbitMQ vhost, not a production
environment. Management APIs must be restricted to a test network or localhost.
Install the [PostgreSQL schema](../scheduler-persistence/src/main/resources/db/postgresql.sql)
in an empty test schema, configure PostgreSQL and RabbitMQ, and build with `mvn clean verify`. Enable the RabbitMQ
management plugin for queue inspection and cleanup. Install Python 3 (3.8+)
and the PostgreSQL client `psql` for cleanup; no third-party Python dependencies.

### 1. Start one scheduler and publisher

Retain the PostgreSQL datasource and broker connection settings appropriate to
your test environment (see [broker guide](BROKER.md)). Disable automatic H2 schema
setup for PostgreSQL.

```bash
INITIALIZE_H2=false \
SERVER_PORT=8080 \
SCHEDULER_ENABLED=true \
PUBLISHER_ENABLED=true \
SCHEDULER_BATCH_SIZE=100 \
SCHEDULER_POLL_MS=1000 \
java -jar scheduler-app/target/scheduler-app-0.22.0.jar
```

Ensure no tenant executor is consuming the generated queues.

### 2. Register simultaneous schedules

```bash
python3 scripts/kalachakra-load-test.py --jobs 10000 --groups 1 --lead-minutes 5
```

The load generator registers a unique `loadtest-<20 UTC timestamp digits>` tenant,
creates groups, then creates jobs concurrently (eight registration workers by
default). It prints the tenant ID, future UTC trigger minute, cron expression and
registration duration, and verifies each returned next fire time. Allow extra
lead time on slower systems. If registration fails or misses the target minute,
clean that tenant and rerun with a fresh future target. The cron repeats annually;
do not leave the test jobs installed.

The repository script reconstructs the load-generation procedure used for these
manual benchmarks with equivalent workload parameters; naming and diagnostics
may differ from the earlier inline script.

### 3. Verify the results

Run the read-only queries in
[scripts/kalachakra-performance.sql](../scripts/kalachakra-performance.sql)
in pgAdmin or psql, replacing `YOUR-TEST-TENANT` with the exact generated ID.
After the scheduled time and outbox drainage:

- Jobs, fires, executions, PENDING executions and SENT outbox events must each
  equal the intended job count; unpublished events must equal zero.
- Duplicate query must return zero rows.
- RabbitMQ execution queues must contain the expected total ready messages and
  each DLQ must be empty; verify no consumers or unacknowledged messages.
- Capture scheduling latency before cleanup.

For an outage test, also capture the database counts while the broker is down:
fires and executions should reach the expected count while publication remains
incomplete; after restart wait until the reconciliation criteria are satisfied.

### 4. Stop and clean between runs

Stop **all** scheduler/publisher JVMs and tenant executors; keep PostgreSQL and
RabbitMQ running. The cleanup script only targets generated test tenant IDs and
their routes. Review its dry-run inventory first, then explicitly confirm deletion.

```bash
python3 scripts/kalachakra-cleanup.py --tenant YOUR-TEST-TENANT
python3 scripts/kalachakra-cleanup.py --tenant YOUR-TEST-TENANT --apply
```

Type `CLEAN LOADTESTS` only after verifying the database, schema, vhost and tenant
scope. Use `--help` for database and RabbitMQ options. Set `PGPASSWORD` (or a
protected PostgreSQL password file) and `RABBITMQ_PASSWORD` privately when needed.
The cleanup is non-atomic across PostgreSQL and RabbitMQ; if partially unsuccessful,
keep all application processes stopped and rerun the same scope. Never use this
script on production infrastructure.

### 5. Run the remaining validated configurations

| Scenario | Procedure |
|---|---|
| Tuned batch | After cleanup, repeat the 10,000-job test with `SCHEDULER_BATCH_SIZE=500`; retain 1,000 ms polling. |
| Routing | Use `--jobs 1000 --groups 100 --lead-minutes 5`; check 10 ready messages per execution queue and empty DLQs. |
| Broker outage | Register 1,000 jobs, stop the disposable broker before the trigger minute, keep the scheduler running. Verify persistence after the trigger; restart RabbitMQ and verify full dispatch. |
| Active-active acquisition | Start two JVMs sharing the same PostgreSQL database and schema, with distinct ports (8080/8081), scheduling enabled on both and publishing enabled on just one. Register 10,000 jobs on port 8080; validate reconciliation and absence of duplicate scheduled fires. |

## Scope and next validation priorities

These passed tests are a practical local baseline for the pre-1.0 release. They
do not establish a production SLA, maximum capacity, exactly-once delivery,
database/broker cluster HA, or tenant execution throughput.

Further testing can be driven by deployment requirements: sustained scheduling
load, repeated latency measurements, 100,000+ simultaneous jobs if required,
multiple active publishers, process interruption during acquisition/publication,
native Oracle integration, RabbitMQ multi-node quorum failover and production
security/deployment validation. Scheduler downtime and misfire-policy behavior
are covered by existing automated tests; repeating the full policy matrix on
the target production-like infrastructure remains useful.

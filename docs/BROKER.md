# RabbitMQ integration — 0.22.0

Kalachakra is a scheduler and dispatcher, not a centralized job execution engine.
Spring AMQP replaces the previous short-lived channel/polling adapter. The
scheduling transaction, outbox, fencing tokens and execution history are retained.
Tenant executors are optional and independently deployable; no database access is needed.

## Topology

For tenant `finance`, group `linux`:

| Object | Name | Purpose |
|---|---|---|
| Durable direct exchange | kalachakra.finance.dispatch | Tenant-scoped routing, exact routing keys |
| Durable execution queue | kalachakra.finance.linux | Ready executions |
| Durable retry queue | kalachakra.finance.linux.retry | Holds IDs until the configured queue TTL expires; DLX routes back to execution |
| Durable dead-letter queue | kalachakra.finance.linux.dlq | Failed, rejected and unknown execution IDs for operational investigation |

The routing key is the full destination queue name. All messages are persistent;
the body and message ID contain only the execution ID. Kafka, Quartz and a
scheduler-side job worker are not required. RabbitAdmin creates execution/DLQ
on first publisher use (or executor startup); only the executor declares the
retry queue because it owns the timing. Multiple instances can declare the same
matching topology. There is no queue per job: 1,000 active groups with reference
executors imply 3,000 durable queues and one direct exchange per tenant.

```mermaid
flowchart LR
    S[Scheduler] -->|atomic fire and outbox| DB[(Database)]
    DB --> P[OutboxPublisher]
    P -->|mandatory publish + confirm| X[Direct exchange]
    X --> Q[Execution queue]
    Q --> W[Reference tenant listener]
    W -->|claim / renew / complete| API[Execution API]
    API --> DB
    W -->|confirmed defer, then ack| R[Retry queue]
    R -->|TTL + dead lettering| X
    W -->|confirmed final failure, then ack| D[DLQ]
```

## Configuration

| Variable | Default | Applies to |
|---|---|---|
| AMQP_URI | server local guest URI (root vhost encoded as %2F); required on executor | Publisher and executor |
| RABBIT_QUORUM | true | Publisher and executor; must match existing topology |
| EXECUTOR_QUEUE | required | Exactly one tenant/group execution queue per executor process |
| EXECUTOR_SLOTS | 2 | 1–64 fixed push consumers; prefetch 1 |
| EXECUTOR_RETRY_DELAY_SECONDS | 5 | 1–86400 seconds, fixed per group |

Use the same retry delay for every executor instance consuming a group. This
is a **queue-level TTL**, not a per-message retry timer or a hard deadline;
broker load and outages may delay availability. Different groups may have
different TTLs. Changing TTL requires coordinated queue recreation (or an
explicit operator-controlled migration), not merely changing one JVM's setting.
RabbitMQ 4.x with quorum queues is recommended. Quorum routes use
at-least-once dead-lettering and reject-publish overflow semantics; the
execution queue disables the broker delivery limit so infrastructure requeues
cannot silently exhaust a database attempt budget. Monitor repeated failures.
Classic queues can be selected consistently with `RABBIT_QUORUM=false`, but
classic broker-side TTL dead-lettering has weaker delivery guarantees.

## Acknowledgment and failure behavior

| Result | Reference executor action |
|---|---|
| SUCCEEDED / SKIPPED | Ack after authoritative terminal database status |
| RETRY committed | Confirm persistent publication to retry queue, then ack |
| FAILED committed or already FAILED | Confirm publication to DLQ, then ack |
| BUSY (live lease/overlap) | Confirm transfer to retry queue, then ack; no new attempt |
| REJECTED / unknown execution | Confirm transfer to DLQ, then ack |
| Uncertain claim or completion / lost lease | Defer; server fencing decides next ownership |
| Retry or DLQ transfer fails | Do not ack; nack/requeue after brief exception-only backoff |
| Process/channel failure | Broker returns unacknowledged deliveries |

The outbox publisher checks both the correlated publisher confirm and any
mandatory return before marking SENT. A confirmed publication followed by a
crash before ack or database commit can duplicate an ID. The execution API
guards ledger state; handlers must be idempotent for external side effects.
DLQ records can also be duplicated. DLQ is an operational holding area, not a
new job state or an automatic replay facility. Replaying a terminal FAILED
message will not rerun the job. An operator may explicitly trigger a new
occurrence after investigating the cause.

The retry wait is broker-managed: no executor slot is occupied while an ID
waits. Spring's listener container recovers established consumers after
connection loss. Initial executor startup fails if broker topology cannot
be provisioned; configure the service supervisor to restart with backoff.
Outbox publication continues retrying database READY rows independently.

## Operations / HA

Deploy publishers active-active against the same database. Existing outbox
leases prevent competing commits; publish/commit ambiguity remains at-least-once.
Executor JVMs can independently scale per group; consumers share that group's
queue. Use an HA RabbitMQ cluster with quorum queue replicas and appropriate
disk/network capacity, not merely multiple scheduler JVMs. A single broker
is not broker HA. Size queues and connections using real traffic/backlogs;
1,000 groups in the DB regression is not proof of 3,000-queue broker capacity.

Use TLS/AMQPS, authenticated execution API and tenant-specific broker users.
Restrict configure/write/read to that tenant's exchange and queues (publisher
needs cross-tenant routing permission or appropriate scoped credentials).
A tenant exchange permits tenant-level publication separation; group-specific
read access can be further restricted. Use separate vhosts/deployments if
requiring a stronger trust boundary. Never permit arbitrary users to publish
execution IDs. Monitor READY age, publisher failures/returns, consumer count,
unacknowledged/ready/retry/DLQ depth, lease timeouts and broker disk alarms.
A queue administrator deleting/purging persisted messages can lose work;
database SENT is not proof that an execution was completed.

## Upgrade from before 0.21.0 / fresh installation

Fresh installations use the same complete database DDL (no ALTER statements).
No new database tables or migrations in 0.22.0; 0.21.0 topology is unchanged. Existing queues created in 0.20.0 may
have immutable arguments that differ (DLX, overflow, delivery limit, queue type).
A broker rejects inconsistent declarations rather than silently changing them.
Do not purge queues or mix old/new consumers during migration. Stop old
publishers and workers; drain/reconcile outstanding IDs and terminal results;
coordinate queue export/recovery with broker operators if needed; recreate
the affected empty queues with the new declarations, then start the new
publisher/executor. Keep the database. Test broker and API compatibility before
rolling upgrades. The optional `terminalStatus` claim field is additive; deploy
the matching server and executor versions.

## Verification

Run `mvn clean verify`. To enable the real RabbitMQ integration test:
`NATIVECRON_TEST_AMQP_URI=amqp://guest:guest@localhost:5672/%2F mvn verify`.
The tests use isolated random groups, exercise push delivery, broker TTL,
redelivery on unsettled close, confirmed DLQ transfer, mandatory returns and
route recreation after deletion. They delete their test queues. Set `RABBIT_QUORUM=false` to test classic mode explicitly. See
[verification/RESULTS.md](../verification/RESULTS.md) for what actually ran.

For an end-to-end smoke test of the packaged server and executor JARs, use a
**disposable** RabbitMQ broker or vhost and run
`NATIVECRON_TEST_AMQP_URI=amqp://guest:guest@localhost:5672/%2F python3 scripts/broker-smoke.py`.
It creates random tenant/group queues (clean up the disposable vhost after
the test), verifies outbox dispatch, group isolation, callback results and
delayed retries through the real processes.

For log events, safe diagnostic configuration, and troubleshooting, see [LOGGING.md](LOGGING.md).

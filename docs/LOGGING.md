# Operational logging — Kalachakra Dispatch 0.22.0

## Assessment and design

Logging is for support and diagnosis, not the authoritative job history. The
database (FIRES, MISFIRE_AUDIT, EXECUTIONS, EXECUTION_ATTEMPTS, EVENT_OUTBOX)
remains the source of truth. Metrics are better than logs for repeated polling,
backlog, latency, throughput and health. Logs are deliberately placed at
service boundaries or state transitions, not in getters, cron iteration,
calendar date calculation, SQL row mapping or busy loops.

All six modules use the SLF4J API (managed by the Spring Boot BOM); only the
deployable applications provide Logback. The scheduling core remains independent
of Spring/JDBC/Logback. No custom logger abstraction, AOP, mandatory logging
server, additional database table or dependency on a cloud logging product.

| Module | Where and why | Default level |
|---|---|---|
| scheduler-core | Schedule/policy changes, manual trigger, committed misfire recovery; fire, contention and forecasts on demand | INFO; DEBUG for per-fire and read-only diagnostics |
| scheduler-persistence | Schema initialization, tenant/group/job creation, calendar revisions, held release/drop, worker registration, lease expiry and accepted completion (including replay); transaction and claim details | INFO/WARN; DEBUG for persistence detail |
| scheduler-runtime | Non-empty scheduler and successful dispatch batch summaries, publish retries and lost publisher claims | INFO/WARN; DEBUG for individual sends/repeated failures |
| Event API / PlatformStore | Auth rejection, committed event receipt counts, duplicate status, database failures; never bearer secrets | INFO/WARN/ERROR |
| scheduler-runtime (HTTP) | HTTP acceptance, execution outcomes and lost claims; execution IDs and attempts without response bodies or credentials | INFO/WARN |
| dispatch-transport | Broker adapter lifecycle, topology, listeners, confirmed DLQ transfer; confirms, ACK/retry/requeue details and unsettled deliveries | INFO/WARN; DEBUG for message-level transport |
| scheduler-app | Service roles, lifecycle, polling failure/recovery, calendar import, handled API errors, rejected auth/claims | INFO/WARN/ERROR; DEBUG for expected invalid/conflicting requests |
| tenant-executor | Startup/shutdown, heartbeat failure/recovery, handler exception, lease loss, outcome and elapsed time; claims and command exit/timeout details | INFO/WARN; DEBUG for execution start, duplicate/BUSY and HTTP retry |

### Log levels

- **INFO**: non-empty work batches, lifecycle, configuration and business
  execution outcomes (including RETRY and FAILED). Not emitted for empty polls.
- **WARN**: recoverable but actionable failures (publish retry, claim/lease lost,
  handler failure, failed transfer, authorization rejection, stale completion).
  Outbox warnings are emitted at attempt 1 and every tenth attempt thereafter;
  intermediate attempts can be seen at DEBUG. A repeated runtime-loop exception
  logs the first failure and at most once per minute while failures continue,
  then logs recovery. Every loop failure is still counted in metrics.
  Heartbeat failures log once per outage and on recovery.
- **ERROR**: handled management/calendar database errors and listener startup
  failure. Exceptions beyond these application boundaries are handled by the
  framework/runtime.
- **DEBUG**: individual committed fires, schedule contention, SQL transaction
  outcome (not SQL text), claims, completion rejection, publisher
  confirm/return, per-message ack and retry transfers, forecast summaries,
  POST retry and command exit status. Normal heartbeat and lease renewal
  successes are intentionally silent. BUSY is expected under overlap rules.
- **TRACE**: not used by application code.

### Correlation and semantics

Stable key/value fields appear in the log message, such as:
`scheduleId` (tenant.job), `executionId` (same UUID as the fire and outbox),
`queue`, `attempt`, `workerId`, `outcome`, `elapsedMs`.
Timestamp, level, logger and thread are supplied by Logback. Log formats are
plain text, not JSON; a platform log collector can parse the explicit fields.
No MDC propagation or distributed tracing backend is required.

Examples (illustrative, not test receipts):

```text
INFO  manual_trigger_committed scheduleId=finance.report executionId=abc-123
WARN  outbox_publish_retry executionId=abc-123 queue=kalachakra.finance.linux attempt=1 errorType=AmqpConnectException
DEBUG outbox_sent executionId=abc-123 queue=kalachakra.finance.linux attempt=2
DEBUG execution_started executionId=abc-123 scheduleId=finance.report queue=kalachakra.finance.linux attempt=1 workerId=worker-1
INFO  execution_outcome_committed executionId=abc-123 scheduleId=finance.report queue=kalachakra.finance.linux attempt=1 outcome=SUCCEEDED elapsedMs=15
```

A normal scheduled fire is logged at DEBUG after repository success; manual
triggers are INFO. Outbox SENT is logged only after publisher confirmation,
mandatory return validation and fenced database update. Executor outcome is
logged only after the callback accepts completion, before broker settlement;
a subsequent transport failure can still cause redelivery. Completion acceptance
may be an idempotent replay, not an additional execution. A staged skip or
detected lease expiry is explicitly labelled as such, since a surrounding
database transaction could still roll back. A DLQ transfer log indicates
confirmed transfer and acknowledgement attempt, not proof of exactly-once delivery.

## Configuration

Default application level INFO for both deployables. Console logging is the
default, suitable for systemd, containers and centralized collectors.

Scheduler:
```sh
export KALACHAKRA_LOG_LEVEL=DEBUG
java -jar scheduler-app/target/scheduler-app-0.22.0.jar
```

Or configure only one package using Spring Boot in external YAML:
```yaml
logging:
  level:
    io.kalachakra.dispatch: INFO
    io.kalachakra.dispatch.runtime.publishing: DEBUG
```

For server file logging set the standard Boot variable
`LOGGING_FILE_NAME=/var/log/kalachakra/scheduler.log` (ensure directory permissions;
configure rolling policy and retention appropriate for the environment).

Reference executor:
```sh
export KALACHAKRA_LOG_LEVEL=DEBUG
# Supply all normal executor settings first.
java -jar tenant-executor/target/tenant-executor-0.22.0-exec.jar
```

The executor's bundled `logback.xml` controls console logging, with UTC
timestamps; it is not a Spring Boot application context and therefore does
not read server application.yml or LOGGING_FILE_NAME. Use systemd/container
stdout collection, or a local Logback config via
`java -Dlogback.configurationFile=/etc/kalachakra/executor-logback.xml -jar ...`
to configure rolling files and package-specific levels. No log files are
automatically created in the project directory.

## Sensitive information

Application log statements deliberately do not log job payloads, result data,
command arguments, uploaded calendar contents, claim tokens, executor bearer
tokens, connection strings, passwords, or raw exception messages/stack traces.
Exception class is recorded instead. Rejected invalid broker bodies are
represented by an invalid-ID marker rather than printed. IDs and queue names
are operational metadata; protect access to logs. Successful execution results
and attempt history remain in the secured database/API. Third-party libraries
and framework diagnostics use their own loggers and can emit additional details;
review their settings and access/retention policies before enabling DEBUG
outside the application namespace. Do not enable verbose HTTP wire logs, raw
SQL parameter tracing, or broker credential logging in production.

## Operator playbook

| Symptom | Check |
|---|---|
| Jobs not firing | scheduler role flag, runtime_cycle_failed/recovered, scheduler_cycle_completed, schedule state and audit |
| Publishing stuck | outbox_publish_retry, outbox_confirmed_but_claim_lost, outbox backlog and publisher metrics; broker connection logs |
| Missing queue | broker_route_provisioned; inspect exchange/bindings and permissions |
| Executor offline | worker startup/heartbeat logs, consumer count and executor last_seen |
| Job failed or deferred | execution_handler_failed, outcome, broker_retry_transfer_confirmed (DEBUG), broker_dlq_transfer_confirmed, attempt audit |
| Duplicate/stale callback | execution_terminal_redelivery or claim busy at DEBUG, lease loss, completion rejection; use the execution ID |
| Calendar not firing | calendar revision/assignment changes, forecast and misfire audit |

See [operational scenarios](OPERATIONAL-BEHAVIOUR.md), [broker guide](BROKER.md),
and [verification results](../verification/RESULTS.md).

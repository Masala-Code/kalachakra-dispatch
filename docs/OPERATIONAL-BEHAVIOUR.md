# Kalachakra Dispatch — Operational behaviour

**Applies to v0.24.0.** This is an operator's scenario guide, describing the
current scheduling policies, configuration and runtime behaviour rather than
proposed capabilities. For the complete REST contract see
[API-REFERENCE.md](API-REFERENCE.md), and for internal design see
[ARCHITECTURE.md](ARCHITECTURE.md). Operational log events, levels and
troubleshooting are documented in [LOGGING.md](LOGGING.md).

## 1. Normal operation and deployment roles

The Spring Boot application can start three independent periodic runtimes when
enabled. The scheduler uses database time and acquires eligible schedules with
a version-based compare-and-set (CAS). The outbox publisher acquires publishable
events with a lease and token. Tenant executors consume their assigned queues,
claim execution ownership through REST, run business logic and report results.
They do not access the scheduler database. HTTP jobs are acquired by the independent HTTP dispatcher and invoke approved tenant endpoints directly; RabbitMQ is not required. HTTP dispatch is a source-build capability.

```mermaid
flowchart LR
  E[External event producer] --> EV[Event API]
  EV --> DB
  API[Management / Calendar APIs] --> DB[(Shared database)]
  SL[SchedulerLifecycle] --> SC[SchedulerCycle / Scheduler]
  SC --> DB
  PL[OutboxPublisherLifecycle] --> OP[OutboxPublisher]
  DB -->|MQ| OP
  OP --> Q[RabbitMQ tenant/group queues]
  Q --> W[Tenant executors]
  W --> EA[Execution API]
  HL[HttpDispatcherLifecycle] --> HD[HttpDispatcher]
  DB -->|HTTP| HD
  HD -->|Request| H[Tenant microservices]
  H -->|Response| HD
  HD -->|Record outcome| DB
  H -. Optional completion callback .-> EA
  EA --> DB
```

| Role | SCHEDULER_ENABLED | PUBLISHER_ENABLED | HTTP_DISPATCH_ENABLED |
|---|---|---|---|
| Management/API-only server | false | false | false |
| Scheduler | true | false | false |
| MQ publisher | false | true | false |
| HTTP dispatcher | false | false | true |
| Combined server (both modes) | true | true | true |

All five are configurations of the same server JAR. REST endpoints remain
available on each server; restrict access using deployment infrastructure.
The optional executor has its own executable JAR.

| Scenario | Behaviour |
|---|---|
| Job becomes due | Scheduler creates a fire, execution and outbox entry, and advances next_fire in one transaction. |
| No eligible schedule | Poll returns without creating work. |
| Many jobs due simultaneously | Due schedules are acquired chronologically, with ID as tie-breaker, within batch limits. Independent schedules progress without a global table lock or priority. |
| Multiple scheduler nodes | Competing nodes may read the same candidate; only the winning version update commits its fire and associated records. |
| Publisher runs ahead of scheduler | Publisher sees only committed outbox entries; it does not calculate schedules. |
| Different tenant or execution group (MQ) | Each tenant/group receives its own queue, named kalachakra.<tenant>.<group>. Tenant executors own execution capacity. |
| HTTP job | HTTP dispatcher claims only HTTP records, invokes a tenant-approved service, records outcome or waits for an authenticated callback. |

## 2. Scheduler downtime and misfires

Example: a recurring hourly job fires at 09:00, the scheduler stops at 09:30
and returns at 12:30 in the job's timezone. Due occurrences at 10:00, 11:00
and 12:00 are now overdue. Assume unrestricted calendar/window, no
maximum-lateness cutoff, and normal processing capacity.

| Recovery policy | Outcome on restart | Following regular fire |
|---|---|---|
| SKIP | No recovery fire; record skipped interval. | 13:00 |
| FIRE_ONCE | One late fire representing the oldest eligible missed time (10:00); remaining overdue times coalesced. | 13:00 |
| CATCH_UP, limit 5 | Three separate late fires, with original scheduled times and unique execution IDs. | 13:00 |
| CATCH_UP, limit 2 | Fire 10:00 and 11:00; discard the remaining overdue slot and audit the limit. | 13:00 |
| HOLD, limit 5 | Three HELD executions and HELD outbox records; no publication until released. | 13:00 |
| HOLD, limit 2 | Hold the first two; remaining overdue times are discarded and audited. | 13:00 |

### Controls and boundary conditions

| Situation | Current behaviour |
|---|---|
| Late by less than or equal to grace | Ordinary SCHEDULED fire, not misfire. Default grace is 30 seconds. |
| Oldest due slot is beyond grace | Its configured misfire policy processes the overdue interval through the database timestamp sampled for that cycle. |
| Maximum lateness is zero | No age cutoff (default). Catch-up limit still applies. |
| Maximum lateness is nonzero | Discard opportunities older than the cutoff before applying recovery. Example: 90 minutes at 12:30 admits 11:00 and 12:00, not 10:00. Exactly at the cutoff is eligible. |
| Catch-up limit reached | Remaining due slots are skipped, not retried on the next cycle. Limit is per job and applies to CATCH_UP and HOLD (1–1000). |
| Regular slot reaches its time during recovery | If it falls at or before the sampled recovery time, it can be included, coalesced or skipped by the same recovery decision. If later, it is evaluated in a subsequent cycle. |
| Regular slot becomes due while recovered execution is running | CRON and FIXED_RATE still create the next occurrence. Admission at executor claim depends on overlap settings (section 3). |
| Publisher is down but scheduler is running | Not a scheduler misfire: the occurrence is already recorded; READY outbox work waits for publishing. |
| Job is paused while scheduler is down | Paused jobs are not selected as due. Resume recomputes future eligibility rather than replaying elapsed pause times. |

A misfire is about a missed scheduling opportunity, not a failed business
execution. The scheduler does not wait for a tenant to complete CRON or
FIXED_RATE work before calculating the next occurrence.

Audit actions emitted during recovery include SKIPPED, FIRED_LATE, COALESCED,
CATCH_UP_LIMIT, TOO_LATE and HELD. Release/drop adds RELEASED or DROPPED.
Skipped ranges are summarized from the first omitted candidate through the
observed cutoff; they are not exact occurrence counts or necessarily one audit
row per missed slot. Scheduling recovery audit is recorded in the same
transaction as schedule advancement and fire creation; release/drop audit is
atomic with the outbox outcome. Window/overlap skips at claim are recorded in
execution history.
PAUSED_SKIPPED is defined in the enum but the current resume implementation
does not emit that audit action.

### Held work

| Operator action | Execution | Outbox | Schedule |
|---|---|---|---|
| Leave on hold | HELD | HELD, not publishable | CRON/fixed-rate continue normally. |
| Release | PENDING | READY, eligible for publish | Recurring next fire unchanged. |
| Drop | SKIPPED | CANCELLED | Recurring next fire unchanged. |

An outstanding held FIXED_DELAY occurrence is an exception: it blocks its
next recurring occurrence until released and completed, or dropped. Held
records are handled individually; there is no automatic bulk-release API.
Maximum lateness applies at scheduling/recovery, not again after broker delays;
the execution window is checked at claim.

## 3. Next occurrence and overlap

Example: a job is scheduled hourly. Its 12:00 execution is still running
when the 13:00 occurrence is delivered to a tenant executor.

| Overlap policy | Admission of 13:00 occurrence |
|---|---|
| ALLOW, concurrency 0 (default) | May claim and run concurrently. Tenant chooses actual threads/capacity. |
| ALLOW, positive concurrency | Claim while running leases are below the job-level limit; otherwise BUSY and defer. |
| WAIT | One live execution lease per job; return BUSY and defer until lease capacity opens. |
| SKIP | One live lease per job; excess pending/expired-lease occurrence is marked SKIPPED on claim. |

These rules operate at claim time, not fire creation. A database transaction
locks the schedule and execution rows before counting live leases and claiming,
including retry claims across separate tenant executors. A blocked occurrence
may be delivered again; requeue order is not guaranteed FIFO. A lease expiry
is not a guarantee that an old process has physically stopped. No central
group-level concurrency or priority is implemented.

### Trigger type

| Trigger | Following occurrence | Downtime implications |
|---|---|---|
| CRON | Next eligible five-field UNIX cron time | Recovery policy handles overdue times. |
| ONCE | No further recurring fire after its one opportunity is consumed or skipped | Misfire policy applies to that opportunity. |
| FIXED_RATE | Anchored elapsed interval, independent of completion | Recovery can catch up multiple overdue slots. |
| EVENT | Wait for next named tenant event | No time-based misfire; producer retries if ingress unavailable. |
| FIXED_DELAY | Terminal timestamp + interval, then eligible time | At most one recurring occurrence outstanding; runtime reconciles terminal records after restart. RETRY is not terminal. |

For FIXED_DELAY, the persisted nextFire is a far-future sentinel while waiting
for its specific execution ID. The same sentinel can mean a consumed ONCE
trigger or calendar dormancy; inspect trigger settings and waitingFire.
Manually triggered work does not satisfy the fixed-delay waiting condition.
Calendar and window constraints also apply to non-cron triggers. All intervals
are in milliseconds; FIXED_RATE and FIXED_DELAY accept 1,000–31,536,000,000.
ONCE uses a specified UTC instant and interval 0; CRON uses a null start and
interval 0. Each job has exactly one trigger. Initial job creation accepts a cron expression or EVENT with eventName and no cron; use the trigger-type API to replace the time or event trigger. The ordinary schedule
PUT resets the trigger to CRON.

### Event receipt and recovery

EVENT does not run on the clock scheduler loop. Authenticated requests durably record a receipt and atomically fire all matching eligible jobs (maximum 1,000). Identical retries never repeat a committed firing. Paused or calendar-excluded jobs are counted as skipped and are not replayed. Existing window and overlap policies apply at execution acquisition. API or database outage requires the producer to retain/retry the same event ID; dispatcher outage leaves work safely in the outbox. See [event triggers](EVENT-TRIGGERS.md).

## 4. User actions, calendars and execution windows

| Scenario | Behaviour |
|---|---|
| Create normal job | Validate cron and zone; compute next future occurrence using database time. |
| Create startPaused=true | Persist definition without acquiring recurring fires until resume. Useful for configuring calendars/policies first. |
| Pause | Stop future recurring acquisition; existing fires, outbox events and running work are not cancelled. |
| Resume | Recalculate next eligible time from current database time, preserving the NEVER sentinel; do not backfill paused time. |
| Update cron or trigger | Recalculate schedule; previous fires and attempts are unchanged. Changing a waiting fixed-delay trigger is rejected. |
| Change recovery or overlap policy | Preserve next_fire; future scheduling/claim decisions use updated settings. |
| Change calendar or execution window | Recalculate future eligibility (except certain waiting/consumed sentinel states); existing fire history is unchanged. |
| Ad-hoc trigger | Create a MANUAL fire and outbox entry even while paused. Does not move recurring next_fire and bypasses calendar. Window and overlap still apply at claim. |
| Repeat manual trigger request | Creates a new logical occurrence if accepted; the endpoint does not implement a client idempotency key. |
| Calendar holiday/weekend | Excluded by the assigned rule; not a misfire. |
| Explicit working-day exception | Can override the normal weekday pattern for that revision. |
| Multiple calendars: AND | Every included revision must cover and allow the date. |
| Multiple calendars: OR | At least one included revision must cover and allow the date. |
| Exclusion calendar | Explicit non-working dates veto eligibility; exclusion calendars must cover the date (fail closed outside validity). |
| First/last business day or fiscal quarter | Rule applies to the effective combined business calendar; fiscal-quarter rules require compatible fiscal starts. |
| Preceding/following business day | Adjustment searches within the supported 31-day bounds and cron restrictions, then applies execution windows. |
| New calendar revision | No automatic switch; operators preview impact and explicitly reassign. |
| Expired calendar or no eligible date | May become dormant (NEVER sentinel); some impossible single-calendar configurations are rejected by bounded search. Reassign/reconfigure. |
| Recurring candidate outside execution window | Candidate excluded before fire creation. |
| Fire arrives at executor after window closes | Mark eligible pending/expired-lease work SKIPPED on claim; does not defer to tomorrow. |
| Job already running when window closes | Does not forcibly terminate execution. |
| DST spring-forward nonexistent local time | Skip that cron wall-clock occurrence. |
| DST fall-back repeated local time | Use earlier offset; one occurrence for that repeated local time. |
| Forecast | Read-only; no fire/outbox rows. Predicts eligible schedule times, not guaranteed actual executor capacity or start times. |

### Business calendar configuration

Calendar revisions are named, immutable and tenant-scoped at the REST boundary.
Define working weekdays, holiday exceptions, forced working days and the fiscal
start month using JSON, CSV or Excel. Calendar rules evaluate dates in the job's
timezone. Use a daily cron, such as `0 9 * * *`, for LAST_BUSINESS_DAY, or
PRECEDING_BUSINESS_DAY / FOLLOWING_BUSINESS_DAY for explicit adjustment of a
fixed-hour/minute cron occurrence. A single-calendar configuration without an
eligible candidate can be rejected after the bounded search (10 years or 36,600
candidate iterations). See [Business calendars](CALENDARS.md) and
[Composition and forecast](COMPOSITION-AND-FORECAST.md) for details.

### Execution window configuration

The local-time window is start-inclusive and end-exclusive (`[start, end)`),
including overnight windows. Setting both start and end to null clears the
constraint. Claim-time checks use the current time in the job timezone.

## 5. Outbox and broker scenarios

These scenarios describe MQ jobs. HTTP jobs are dispatched directly from the same durable outbox, using independent acquisition, bounded invocation and token-fenced outcome recording. For HTTP success/failure, retries, uncertain outcomes and callback timeouts, see the [HTTP outcome contract](HTTP-DISPATCH.md#outcome-contract).

| Scenario | Behaviour |
|---|---|
| Publisher disabled | READY entries remain persisted; enable the publisher when ready. |
| Publisher crashes before claiming | Another publisher can acquire READY work. |
| Publisher claims then crashes before send | SENDING lease expires; another publisher can acquire it. Default publisher lease: 60 seconds. |
| Broker unavailable or confirmation fails | Return claimed event to READY with bounded backoff (up to 60 seconds); retry. |
| Broker confirms, but publisher crashes before marking SENT | Event can be published again after lease expiry with the same execution ID. |
| Broker confirms and SENT update commits | Outbox is no longer eligible for normal publication. SENT is not proof of successful business execution. |
| Duplicate queue delivery | Terminal occurrence never executes again (FAILED goes to DLQ, SUCCEEDED/SKIPPED ack); a live claim with a different token is BUSY and deferred; an expired claim may be acquired again. |
| No executor listening | Messages wait in durable broker queues, subject to broker durability/retention, availability and administrative policies. |
| Wrong queue/group | Execution API rejects the claim; reference executor confirms transfer to the group DLQ before ack. |
| Executor starts before publisher | Executor provisions its route and retry queue; publisher uses the same execution queue and DLQ. |
| Retry destination unavailable | Original delivery remains unacknowledged until retry transfer succeeds; a failed transfer is requeued. Quorum retry queues retain expired messages until the destination confirms. |
| Dead-letter transfer interrupted | Redelivery reads the terminal status and retries the confirmed DLQ transfer without running the handler again. |
| Many execution groups | Three queues per active group when the reference executor starts; publisher alone creates execution and DLQ. |
| Numerous queues | Routes and execution capacity remain tenant/group-specific. Queue count and throughput require actual broker sizing; the local 1,000-group simulation is not RabbitMQ load certification. |

Queue publication is **at least once**, not exactly once. Durable publication
and publisher confirmation do not provide exactly-once external effects.

## 6. Executor outcomes, retry and incomplete execution

| Scenario | Stored execution/attempt outcome | Recovery |
|---|---|---|
| Claim accepted | RUNNING; new attempt and unique claim token, lease expiry | Worker runs local handler. |
| Claim response lost | Ownership may already exist | Client should resend the same token; repeated live claim returns same attempt. |
| Job succeeds | SUCCEEDED; attempt result persisted | Acknowledge message after durable completion confirmation. |
| Job fails and tenant requests RETRY within limit | Current attempt RETRY; execution PENDING | Reference executor confirms same ID into retry queue, then acks; tenant chooses delay. |
| Job fails and tenant requests FAILED | FAILED; terminal attempt | Reference executor transfers ID to DLQ; no automatic new occurrence to retry it. |
| RETRY requested after maxAttempts | Rejected (409) | Tenant should report final FAILED outcome if it still owns the lease. |
| Completion callback times out | Outcome may already be committed | Retry identical token, attempt, outcome and result; duplicate accepted completion is idempotent. |
| Executor dies mid-job | Execution can remain RUNNING until subsequent claim | On redelivery after lease expiry, old attempt becomes EXPIRED; another attempt may start. |
| Final attempt expires | Subsequent claim records FAILED, outcome unknown | No more attempts; investigate business-side effects. |
| Old worker reports after new claim | Stale token or attempt rejected | Cannot overwrite newer result. Old external effects may still have occurred. |
| Old lease expires without another claim | No independent background lease sweeper in current implementation | State may remain RUNNING; examine broker delivery and executor availability. |
| Executor heartbeat stops | Last-seen time becomes stale | Monitoring signal only; not proof of business job failure. |

The reference executor uses tenant-configured durable retry queues
(see [broker guide](BROKER.md)). BUSY or uncertain API/lease results defer
without blocking the listener slot during the configured wait. The group TTL
is fixed at queue creation (default 5 seconds); all instances of a group must
agree. If confirmed transfer fails, the original delivery is requeued; an
exception-only local backoff avoids a tight loop. For ambiguous callbacks,
use the idempotent request pattern in the tenant client.
Use the execution ID as a business idempotency key. Lease fencing protects
the ledger, not arbitrary external transactions or side effects.

## 7. Infrastructure outages and HA

| Failure | Behaviour | Operator check |
|---|---|---|
| One scheduler JVM down | Other active instances continue against same DB. No leader election. | Last successful scheduler cycle and surviving instance. |
| All schedulers down | Persistent next_fire survives; configured recovery applies on restart. | Earliest due time, misfire audit, recovery settings. |
| Database unavailable during schedule change | Transaction cannot commit safely; runtime retries polling when DB returns. | DB health and loop errors. |
| Database unavailable during publishing | Cannot claim or mark publication safely; broker confirmation without SENT commit may lead to duplicate delivery. | DB connectivity, outbox lease/state. |
| Execution API unavailable | Reference executor cannot safely claim or complete; unacknowledged work can redeliver. | API health, tokens, live leases, pending queue. |
| RabbitMQ outage | Scheduling can continue with DB available; outbox accumulates and retries. | Publisher failures, outbox backlog, broker connectivity. |
| API-only instance down | Other configured API instances can serve requests if routing permits. Scheduling and publisher roles run independently. | Load balancer, role configuration. |
| All service instances down | Durable database and broker state survive subject to infrastructure durability. Restart the relevant roles and tenant consumers. | Database, broker, schedules, outbox, attempts. |
| Active/passive | Disable scheduler/publisher on passive instance until failover; no automatic promotion mechanism. | Standby activation procedure. |

Use an HA database and broker for production. Restarting a crashed process is
not equivalent to recovering from database loss or broker data loss.
No promise of zero data loss after infrastructure corruption, and no cross-site
DR orchestration is implemented.

## 8. Configuration quick reference

| Configuration | Default / allowed values | Effect |
|---|---|---|
| SCHEDULER_ENABLED | true | Enables scheduler runtime |
| PUBLISHER_ENABLED | false | Enables outbox runtime |
| SCHEDULER_POLL_MS | 1000; minimum 100 ms | Each runtime's fixed delay after a pass |
| SCHEDULER_BATCH_SIZE | 100; 1–1000 | Each loop's acquisition batch bound |
| MISFIRE_GRACE_SECONDS | 30 | Distinguishes normal lateness from misfire |
| catchUpLimit | 1–1000, supplied with job/recovery | Maximum catch-up/held fires per recovery |
| maxLatenessMs | 0; up to 365 days | Age cutoff, before recovery policy |
| overlap / concurrency | ALLOW / 0 | Job-level lease admission |
| maxAttempts | 1–10, supplied with job | Total execution attempts, including first |
| execution leaseSeconds | 3–3600 | Tenant claim ownership duration |

Scheduler and publisher instances may use different poll and batch environment
values when deployed separately. Batch size is not a strict dispatch
rate limit, and the scheduler batch limits schedules, not total recovered fires.

## 9. Operator checks and example API calls

Use the actual tenant/job IDs. Management endpoints require deployment-level
authentication; executor callbacks use tenant bearer credentials. Create the
tenant, execution group and job first (see [Quick start](QUICKSTART.md)). Use
`startPaused: true` to configure policies before enabling a job; resume when
ready. Policy updates are separate versioned atomic requests; reread on a
conflict before retrying.

```bash
BASE=http://127.0.0.1:8080/api/tenants/finance
curl "$BASE/jobs/report"                         # nextFire, policies
curl "$BASE/jobs/report/misfires?limit=100"      # recovery decisions
curl "$BASE/jobs/report/executions?limit=100"    # execution history
curl "$BASE/jobs/report/executions/EXECUTION_ID/attempts"
curl "$BASE/executors"                          # last-seen signals

# Define and assign a simple calendar
curl -X POST "$BASE/calendars" -H 'Content-Type: application/json' \
  -d '{"id":"india-2027","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"holidays":["2027-01-26"],"workingOverrides":[],"fiscalYearStartMonth":4}'
curl -X PUT "$BASE/jobs/report/calendar" -H 'Content-Type: application/json' \
  -d '{"id":"india-2027","rule":"LAST_BUSINESS_DAY"}'
# Clear simple calendar assignment with {"id":null,"rule":null}.
# Use the calendar and composition guides for the versioned API.

# Set execution window and trigger type (independent examples)
curl -X PUT "$BASE/jobs/report/window" -H 'Content-Type: application/json' \
  -d '{"start":"08:00","end":"18:00"}'
curl -X PUT "$BASE/jobs/report/trigger-type" -H 'Content-Type: application/json' \
  -d '{"type":"FIXED_RATE","start":"2027-01-04T03:30:00Z","intervalMs":3600000}'

curl -X PUT "$BASE/jobs/report/recovery" -H 'Content-Type: application/json' \
  -d '{"policy":"CATCH_UP","catchUpLimit":2,"maxLatenessMs":5400000}'
curl -X PUT "$BASE/jobs/report/overlap" -H 'Content-Type: application/json' \
  -d '{"policy":"WAIT","concurrency":1}'
# Alternative recovery policy: hold overdue work for operator review
curl -X PUT "$BASE/jobs/report/recovery" -H 'Content-Type: application/json' \
  -d '{"policy":"HOLD","catchUpLimit":5,"maxLatenessMs":86400000}'
# Release or drop an actual HELD execution ID:
curl -X POST "$BASE/jobs/report/executions/EXECUTION_ID/release"
# Alternatively drop the held occurrence:
# curl -X POST "$BASE/jobs/report/executions/EXECUTION_ID/drop"
```

Inspect /actuator/health, /actuator/metrics and /actuator/prometheus as
authorized. Relevant metrics include kalachakra.scheduler.last.success.epoch.seconds,
kalachakra.fires, kalachakra.published, kalachakra.publish.failures,
kalachakra.loop.errors, kalachakra.outbox.pending and
kalachakra.calendars.expiring.assigned. The outbox pending gauge includes HELD
and SENDING work as well as READY, rather than only immediately publishable rows.

| What to inspect | Primary table(s) |
|---|---|
| Next expected fire, pause and policies | SCHEDULES |
| Original scheduled time and actual recording time | FIRES |
| Recovery reason and audit interval | MISFIRE_AUDIT |
| Dispatch state and publishing attempts | EVENT_OUTBOX |
| Event receipt and matching/firing/skip counts | EVENT_RECEIPTS |
| Business execution and lease status | EXECUTIONS |
| Individual attempts and outcomes | EXECUTION_ATTEMPTS |
| Calendar eligibility and revision assignment | BUSINESS_CALENDARS, CALENDAR_DATES, SCHEDULE_CALENDAR_MEMBERS |
| Last seen | EXECUTORS |

## Deadline alerts

Optional per-execution completion deadlines may start at the scheduled time, persisted trigger time or first claim. Overdue executions are recorded once even if the monitor or notifier is down; a late terminal callback records the breach atomically. An alert does not alter job state or retries. Notification delivery has its own bounded retry and recovery. See [Deadline alerts](DEADLINE-ALERTS.md) for the detailed scenario table, configuration and migration.

## 10. Verification and known limitations

The scenario guide explains the current release implementation; it is not
production infrastructure certification. For current test results, coverage
of failure paths, and remaining live infrastructure checks see
[verification/RESULTS.md](../verification/RESULTS.md).

Important boundaries: no exactly-once business execution guarantee, no
durable central execution retry timer, no automatic standby promotion,
no global job priority or group concurrency limit, no complete per-occurrence
audit for discarded ranges, and no resume-specific PAUSED_SKIPPED audit
emission. Do not interpret these limitations as features.

## Dependency-aware scheduling

An occurrence with prerequisites waits durably in `WAITING_DEPENDENCY`; its outbox is `BLOCKED`. On all qualifying successes it becomes `PENDING` and the existing outbox becomes `READY`. If the wait cutoff expires unsatisfied it becomes `SKIPPED` and the outbox is cancelled. See [operational scenarios and matching rules](JOB-DEPENDENCIES.md).

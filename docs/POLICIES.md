# Scheduling policies (Kalachakra Dispatch 0.22.0)

The Java architecture separates the framework-free scheduling core, persistence, runtime, transport, central application and optional standalone tenant executor. Use Java 21 and Maven 3.9+. Executor callbacks require tenant-scoped bearer tokens; management API authentication must be supplied by the deployment.

Base API: `http://127.0.0.1:8080/api/tenants/finance`. First create a tenant and execution group (see README). Create jobs with optional `"startPaused":true` to configure their policies before activation, and resume after configuring. Cron is required on initial creation; non-cron trigger type replaces it with a separate request. The original schedule PUT resets the trigger to CRON. Separate policy requests are versioned atomic updates; conflicts require reread/retry.

## 06. Business calendars
- Named immutable calendars are scoped by tenant at REST boundary. Create a named revision using the versioned API and reassign explicitly. See CALENDARS.md for Excel/CSV and JSON input.
- Working weekday set, holiday exceptions, forced working day overrides, fiscal year start month.
- Rules: BUSINESS_DAY, FIRST_BUSINESS_DAY, LAST_BUSINESS_DAY, LAST_FISCAL_QUARTER_DAY.
- Calendar filters candidate dates in the job timezone. Use a daily expression (e.g. `0 9 * * *`) for last-business-day execution. Use PRECEDING_BUSINESS_DAY or FOLLOWING_BUSINESS_DAY for explicit adjustment of fixed-hour/minute cron occurrences. A schedule without eligible candidates is rejected after a bounded search (10 years or 36,600 candidate iterations).
- Ad-hoc triggering bypasses calendar by design; execution window still enforced.

```sh
BASE=http://127.0.0.1:8080/api/tenants/finance
curl -X POST "$BASE/calendars" -H 'Content-Type: application/json' -d '{
 "id":"india-2027","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
 "holidays":["2027-01-26"],"workingOverrides":[],"fiscalYearStartMonth":4
}'
curl -X PUT "$BASE/jobs/report/calendar" -H 'Content-Type: application/json' -d '{"id":"india-2027","rule":"LAST_BUSINESS_DAY"}'
# GET /calendars/india-2027 ; clear with {"id":null,"rule":null}
```

## 07. Execution windows
Local time interval [start, end), including overnight windows. Excludes scheduled candidates outside the window. The scheduler service also checks current window when a tenant requests an execution claim: a delayed request arriving outside the window is recorded SKIPPED; it is not deferred to next opening. A running process is not forcibly terminated at closing time. Null/null clears the constraint.

```sh
curl -X PUT "$BASE/jobs/report/window" -H 'Content-Type: application/json' -d '{"start":"08:00","end":"18:00"}'
```

## 08. Overlap policies
- ALLOW: concurrent starts, optionally a numeric limit (0 unlimited).
- WAIT: one active lease per job; excess messages requeue until capacity opens.
- SKIP: one active lease per job; excess occurrences become terminal SKIPPED.
- A database transaction locks the schedule and execution rows before counting live leases and claiming. This coordinates separate tenant executors through the callback API, including retry claims. A lease expired process may still perform external side effects: strict business exclusivity requires cooperative fencing/idempotency in the handler. Requeue order is not FIFO guaranteed.

```sh
curl -X PUT "$BASE/jobs/report/overlap" -H 'Content-Type: application/json' -d '{"policy":"WAIT","concurrency":1}'
```

## 09. Additional triggers
| Type | Semantics |
|---|---|
| CRON | Native five-field UNIX cron |
| ONCE | Single specified UTC instant; never recurs |
| FIXED_RATE | UTC anchor and fixed elapsed interval, not completion dependent |
| FIXED_DELAY | First anchor; subsequent fire at terminal scheduled execution timestamp + interval, then next eligible time |

Intervals are milliseconds, 1000..31,536,000,000. Calendar/window constraints also apply to non-cron triggers. Fixed delay, unlike fixed rate, creates at most one outstanding scheduled occurrence. It waits for terminal status, including skipped or failed; runtime scheduler reconciles terminal records with version CAS after restart. Ad-hoc triggers do not resume the waiting recurring schedule. Changing a waiting fixed-delay trigger is rejected. If a fixed-delay execution is held, release/drop before it can move forward. One-time completion and fixed-delay waiting use an internal far-future sentinel (API nextFire may show a far-future date); inspect settings.trigger and settings.waitingFire. Resume recalculates next eligibility from current database time (preserving the NEVER sentinel); it does not backfill elapsed pause times.

```sh
curl -X PUT "$BASE/jobs/report/trigger-type" -H 'Content-Type: application/json' -d '{"type":"FIXED_RATE","start":"2027-01-04T03:30:00Z","intervalMs":3600000}'
# ONCE: intervalMs 0; FIXED_DELAY: positive interval; CRON: start null, intervalMs 0
```

## 10. Misfire audit
In the same transaction as advancing next fire and creating fires, record SKIPPED, FIRED_LATE, COALESCED, CATCH_UP_LIMIT, TOO_LATE, HELD; PAUSED_SKIPPED exists in the enum but is not emitted by the current resume path. Release/drop records are atomic with their outbox outcome. A bounded range represents skipped scheduling opportunities from first omitted candidate through observed cutoff; it is not an exact count or one row per missed occurrence. Executions skipped by worker window or overlap are recorded in execution history. A calendar-filtered date is intentionally not a fire and not a misfire.

```sh
curl "$BASE/jobs/report/misfires?limit=100"
```

## 11. Controlled recovery
- Existing SKIP, FIRE_ONCE and CATCH_UP remain; HOLD creates up to catchUpLimit overdue execution records and outbox entries in HELD state.
- Held outbox rows are not publishable. Release makes execution PENDING and outbox READY; drop makes SKIPPED and CANCELLED; both actions are tenant/job scoped, atomic and audited.
- Maximum lateness in milliseconds filters outdated scheduling opportunities. 0 unlimited; max 365 days. Age limit is checked at scheduling/recovery, not again after broker delays; window is checked at claim.
- Catch-up per job is bounded; scheduler and publisher acquisition batch settings bound each pass. The existing publisher poll interval and batch limit throttle average dispatch; not a global strict rate limiter across nodes. No bulk release API; release held executions individually.

```sh
curl -X PUT "$BASE/jobs/report/recovery" -H 'Content-Type: application/json' -d '{"policy":"HOLD","catchUpLimit":5,"maxLatenessMs":86400000}'
curl "$BASE/jobs/report/executions"
curl -X POST "$BASE/jobs/report/executions/EXECUTION_ID/release"
# or POST .../drop
```

## Dispatch ordering and tenant capacity

Due schedules and outbox rows are acquired chronologically, with no centralized job priorities or execution-group concurrency limit. Execution groups route to tenant-owned queues. Tenant executors control their own thread counts and retry decisions. Optional job-level overlap is retained to avoid multiple active leases for a job.

## Deployment and verification

- Fresh schema only: PostgreSQL, Oracle and H2 scripts are included. No automatic migration from Native Cron; drain and back up the previous system before re-creating definitions.
- See EXECUTION-API.md for claims, completion, retries and execution attempt audit.
- Single-node RabbitMQ 4.0.5 transport and end-to-end smoke checks passed; real Oracle and PostgreSQL checks and broker cluster HA/capacity remain unverified.

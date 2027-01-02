# Dependency-aware job scheduling

## Scope and requirements

A dependency is a dispatch gate, not a new trigger. A job keeps its single
configured trigger and existing MQ or HTTP dispatch route. An occurrence is
created on schedule, on demand, or from an accepted event. It can dispatch
only after **all** configured prerequisite jobs have a successful occurrence
in the matching period. The scheduler never executes or retries prerequisites.

Initial scope: same tenant (different execution groups are allowed), up to
100 distinct prerequisites per job, SUCCESS-only (the execution ledger calls
this SUCCEEDED), AND semantics, bounded waiting, and durable evidence.
Chains are supported; cycles and self-links are rejected. There is no
cross-tenant, OR/conditional branch, workflow run, parent output passing,
automatic prerequisite trigger, forced dependency bypass, or workflow retry.

## Management API

Create both jobs first (create the dependent job paused if configuring it
before its first occurrence). Configure using the existing management API
access control. All IDs are tenant-local job IDs, not schedule IDs.

```http
PUT /api/tenants/finance/jobs/report/dependencies
Content-Type: application/json

{"prerequisiteJobIds":["ledger","reconciliation"],"maxWaitSeconds":3600}
```

GET the same URL to inspect the configuration. PUT replaces the entire
configuration; `{"prerequisiteJobIds":[],"maxWaitSeconds":0}` clears it.
Wait is 1–604800 seconds when dependencies exist. Missing jobs return 404;
invalid values, duplicate IDs, self-links or cycles return 400. Existing
occurrences retain their original dependency snapshots when the configuration
changes. Concurrent graph updates for a tenant are serialized by a database
row lock.

```http
GET /api/tenants/finance/jobs/report/executions/{execution}/dependencies
```

Returns status, wait deadline (UTC epoch milliseconds), and each prerequisite's
matching bounds and matched execution ID (null until satisfied). Existing
execution history includes WAITING_DEPENDENCY or SKIPPED and the timeout reason.
No new executor API is required; existing authenticated callbacks remain the
source of execution outcomes.

## Matching and time semantics

Use the dependent occurrence's **scheduled date in its schedule time zone**.
Compute the start of that local day and the start of the next local day as
UTC epoch milliseconds; DST days may be 23 or 25 hours. A prerequisite matches
if its scheduled occurrence lies in this half-open interval and its ledger
status is SUCCEEDED with completion no later than the dependency timeout.
Any successful occurrence in that period is sufficient; the matched execution
ID is retained. This intentionally supports daily batch gates, not one-to-one
matching of multiple intraday runs or event correlation IDs. Manual and event
occurrences use their recorded trigger instant as their scheduled instant.
A successful manual prerequisite run can satisfy the gate. Historical executions
without a recorded completion time are not evidence.

Waiting begins at actual fire recording, or at explicit release of a HOLD
misfire. Recovery may dispatch after the wait deadline if all prerequisites
actually completed by that deadline; late success does not qualify. Failed,
paused, skipped or retried prerequisites do not satisfy the gate unless a
qualifying success exists. Each occurrence has its own independent wait.

## Persistence and acquisition

| Table / columns | Purpose |
|---|---|
| jobs.dependency_wait_seconds | Nullable opt-in policy, per job |
| job_dependencies | Current dependent-to-prerequisite job edges |
| executions.dependency_wait_seconds, dependency_timeout_at, dependency_check_at | Snapshot wait duration and indexed reconciliation state |
| execution_dependencies | Immutable per-occurrence prerequisite and matching bounds; matched_execution_id records evidence |
| event_outbox | Existing row; BLOCKED while waiting, READY on satisfaction, CANCELLED on timeout |

Fire creation, snapshot and BLOCKED outbox insertion share the existing
schedule CAS transaction. The existing scheduler cycle polls only indexed
due waiting executions in bounded batches; no separate service/queue is needed.
Evaluation locks the execution row, records qualifying successes, then transitions
execution and outbox in one transaction. On timeout the execution becomes
SKIPPED with a dependency timeout reason, outbox CANCELLED; the existing deadline
policy can separately alert if its completion deadline is breached. Dependency
timeout does not create a second notification type.

No distributed cache, workflow engine, additional broker, or cluster leader is
required. Multiple active scheduler nodes may evaluate the same candidate;
a row lock and status recheck ensure one transition. Dispatch retains the
existing outbox at-least-once delivery contract.

## Operational cases

| Case | Expected behaviour |
|---|---|
| All prerequisites already succeeded | Release at the first evaluation |
| Partial success, failed attempt, or retry | Wait; remember each qualifying success |
| No success by cutoff | Skip and cancel outbox; no late resurrection |
| Scheduler offline | Reconcile on restart using persisted completion times |
| Concurrent scheduler nodes | One release/skip transaction; no duplicate outbox |
| Job paused after fire | Existing committed occurrence keeps waiting; pause affects future scheduled firing |
| Misfire HOLD | No evaluation until explicit release; drop remains terminal |
| Fixed delay | Next occurrence waits for this occurrence's terminal status, including timeout |
| Another scheduled occurrence arrives | Independently snapshot and evaluate; existing execution overlap/window policies still apply at claim |
| Dependency configuration changes | Future occurrences only |
| Forecast | Predicts scheduled occurrences, not dependency satisfaction or actual dispatch time |
| HTTP 202 | Acceptance is not success; wait for valid terminal callback |
| Prerequisite on different local schedule zone | Compare its scheduled instant in the dependent's frozen date bounds |

### Upgrade

For existing 0.24.0 databases apply the appropriate script in
`scheduler-persistence/src/main/resources/db/upgrade-dependency/` after the
deadline migration. Fresh installations use the consolidated schema. Stop
scheduler instances during schema upgrades. Existing jobs remain independent.

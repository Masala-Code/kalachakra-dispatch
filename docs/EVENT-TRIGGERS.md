# Event-driven scheduling

Event triggers are available starting with v0.23.0. An EVENT job has exactly one named trigger and no clock-based occurrence. A tenant notification can match multiple jobs, regardless of their MQ/HTTP dispatch type. The event API works even when the scheduling loop is disabled.

## Configuration

Register a separate tenant-scoped event bearer secret (at least 32 characters) using protected external Spring configuration:

```yaml
kalachakra:
  event-tokens:
    finance: ${FINANCE_EVENT_TOKEN}
```

Set FINANCE_EVENT_TOKEN outside source control, and start the application with that configuration. No event tokens are configured by default; the event API denies unauthenticated requests. Use HTTPS and restrict management access. Event credentials are not execution callback credentials or HTTP outbound authentication credentials. Each tenant's event token permits that tenant's event submission and receipt history.

## Register an event job

Create the tenant and execution group first as shown in [Quick start](QUICKSTART.md). Event-only jobs do not require a dummy cron, start time, interval or misfire policy.

```sh
BASE=http://127.0.0.1:8080/api/tenants/finance
curl -fsS -X POST -H 'Content-Type: application/json' \
  -d '{"id":"reconcile","groupId":"linux","handler":"echo","payload":"reconcile","maxAttempts":1,"triggerType":"EVENT","eventName":"DAILY_FILE_RECEIVED","zone":"Asia/Kolkata"}' "$BASE/jobs"
```

For HTTP jobs use dispatchType=HTTP and http settings instead of groupId/handler; see [HTTP dispatch](HTTP-DISPATCH.md). Change an existing job to EVENT:

```sh
curl -fsS -X PUT -H 'Content-Type: application/json' \
  -d '{"type":"EVENT","eventName":"DAILY_FILE_RECEIVED"}' "$BASE/jobs/reconcile/trigger-type"
```

This replaces the prior recurring trigger and clears cron. Restore cron with the ordinary schedule replacement PUT including a valid cron expression. Changing an outstanding fixed-delay execution's trigger is rejected. Event names, source names and producer event IDs are case-sensitive identifiers of 1–63 letters, digits, hyphens or underscores. Every event ID must be unique within its tenant, independent of source and event name.

## Submit and inspect an event

```sh
curl -fsS -X POST -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" -H 'Content-Type: application/json' \
  -d '{"eventId":"FILE-20261230-001","eventName":"DAILY_FILE_RECEIVED","source":"file-transfer-service"}' "$BASE/events"
curl -fsS -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" "$BASE/events?limit=100"
curl -fsS -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" "$BASE/events/FILE-20261230-001"
```

POST returns HTTP 202 after the receipt, fires, executions and outbox rows have committed. The response has a receipt with matchedJobs, triggeredJobs and skippedJobs, and duplicate=false. Repeating the same event ID, name and source returns the original receipt with duplicate=true; no new fire is created. Reusing an ID with different name/source returns 409. GET detail returns the receipt and associated execution IDs, schedule IDs, dispatch modes and current execution outcomes. A receipt counts firings, not successful business execution.

## Event processing and safeguards

```mermaid
flowchart LR
  E[External event producer] --> A[Authenticated Event API]
  A --> T[Single database transaction]
  T --> R[Event receipt]
  T --> S[Match tenant and event name / schedule CAS]
  S --> F[Fires and executions]
  F --> O[Transactional outbox]
  O -->|MQ| P[MQ Publisher]
  O -->|HTTP| H[HTTP Dispatcher]
```

The matching query is index-assisted and bounded to 1,000 jobs per receipt. It considers both paused and active matches. More than 1,000 returns 400 without committing. The unique tenant/event ID protects concurrent submissions and the existing schedule CAS protects eligible job firing from concurrent edits. A failed CAS or database transaction rolls back the entire receipt and batch; retry the identical notification. Retain receipt history for at least the producer retry horizon: deleting receipts removes duplicate protection.

| Situation | Outcome |
|---|---|
| Name not matched | Receipt recorded, zero fires |
| Paused or receipt date excluded by assigned calendar | Counted as skipped; no fire, no automatic replay |
| Calendar rule | Business-day filters apply at database receipt time in job timezone. Preceding/following day adjustments require CRON and are rejected for EVENT. |
| Window closed or overlap | Existing execution claim policies apply; the resulting execution may be SKIPPED or wait according to existing rules |
| Event API unavailable or DB failure | Producer retains the notification and retries the same ID; no implicit recovery of an unreceived event |
| MQ/HTTP dispatcher unavailable | Committed outbox work waits for the appropriate dispatcher |
| Manual trigger | Existing ad-hoc semantics remain; does not consume an event or change its trigger |
| Forecast and misfire | No future time forecast or cron misfire; forecast reports WAITING_FOR_EVENT (PAUSED if paused) |

The event is a notification only. Job payload, retry and dispatch settings are unchanged; no dynamic payload substitution, event filtering, file watchers, or inbound broker listener in this version. Skip counts are aggregated; individual skipped jobs do not have fire records. One event can create multiple fires for different jobs, never multiple triggers for one job.

## Data model and upgrade

A fourteenth table, event_receipts, holds the receipt and counts. schedules.event_name indexes event matches; EVENT is encoded in schedule settings with next_fire set to the existing NEVER sentinel. The fires.event_receipt_id foreign key links event fires to their receipt. Ordinary scheduled or manual fires have a null receipt reference.

Fresh PostgreSQL, Oracle and H2 scripts remain complete CREATE scripts. Existing deployments must stop all instances/executors and back up before applying migrations. If still on the original MQ-only v0.22.0 schema, apply [HTTP upgrade](HTTP-DISPATCH.md#existing-installations) first, then the following event upgrade exactly once. Already HTTP-enabled schema: apply the event upgrade if not already applied. For v0.24.0, also apply the [deadline migration](DEADLINE-ALERTS.md#database-upgrade) after the event upgrade.

- [PostgreSQL](../scheduler-persistence/src/main/resources/db/upgrade-event/postgresql.sql)
- [Oracle](../scheduler-persistence/src/main/resources/db/upgrade-event/oracle.sql)
- [H2](../scheduler-persistence/src/main/resources/db/upgrade-event/h2.sql)

Do not run on fresh schemas or mix old/new application instances. Validate upgrades on a database clone; Oracle/H2 DDL can commit implicitly. Native PostgreSQL/Oracle upgrade validation is deployment-specific. No new infrastructure or queues are required.

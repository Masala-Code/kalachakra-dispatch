# REST API reference — Kalachakra Dispatch v0.24.0

50 application REST operations. Swagger provides the actual generated request and response schemas; the examples below show how to call every endpoint.

## Interactive API documentation (Swagger UI)

Springdoc OpenAPI is integrated only in `scheduler-app`. It generates the OpenAPI
spec from the actual Spring REST controllers and enriches it with operation
descriptions, request examples, file upload/download schemas and executor bearer
authentication. No Springdoc dependency is added to the scheduling core or tenant executor.

### Access the documentation

1. Start the server using the [quick start](QUICKSTART.md) or [deployment guide](DEPLOYMENT.md). No RabbitMQ is needed for
   API exploration; the publisher defaults to disabled.
2. In a browser open **http://localhost:8080/swagger-ui.html** (redirects to Swagger UI).
   The direct page is http://localhost:8080/swagger-ui/index.html.
3. Expand **Tenant and job management** → **Create tenant** → **Try it out**.
   Use the example JSON with ID finance and press **Execute**. Expect HTTP 201.
4. Create execution group linux, create job report, then list/get the job (use fresh IDs if you already ran the quick start).
   Try **Trigger manually** and inspect execution history. HTTP 202 means a fire
   was accepted; if publishing is disabled it remains pending in the database.
5. Under **Business calendars**, download the Excel template or create calendar
   versions through JSON. Under **Scheduling policies and forecast**, set policies
   and query forecast (adjust UTC dates to a future interval).
6. For **Executor callbacks**, configure a tenant secret on the server (see
   [Execution API](EXECUTION-API.md)). Click **Authorize**, choose tenantBearer,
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
A verified portable copy is included at [openapi.json](openapi.json).
For multipart CSV imports, use the documented curl example with the JSON definition
part explicitly typed as application/json if the client does not set the part media type.

Swagger UI and spec are enabled by default for local development. Set
`SWAGGER_UI_ENABLED=false` and `OPENAPI_ENABLED=false` in production unless you
intentionally expose both behind authenticated access. Do not publish management
endpoints or real tenant tokens. Swagger documentation is not an authentication layer.


## Preparation

```bash
BASE=http://127.0.0.1:8080
EXECUTION_ID=replace-with-real-execution-id
HELD_EXECUTION_ID=replace-with-real-held-execution-id
```

Create tenant, group and job first. Use the ID from manual trigger or execution history. For executor callbacks, set FINANCE_EXECUTOR_TOKEN to the server's tenant secret (see [Execution API](EXECUTION-API.md)). Generate a fresh random claim token per new claim; reuse it for renew/complete and uncertain retries. Manually claim only in a sandbox without live workers. Release/drop require an actual HELD execution. Calendar composition requires india-v1 and uk-v1; create india-v2 before revision impact. Adjust example dates to future forecast windows and calendar validity. For Excel, fill the downloaded template and save calendar.xlsx; CSV needs header Date,Day Type,Description. The examples are independent; duplicate creation returns a conflict.

## Status and response conventions

200 JSON (except downloads); 201 creates resource; 202 accepts manual firing, not completion; 204 no body. Management/calendar errors: 400 invalid input, 404 missing, 409 duplicate/conflict, 503 database error where handled. Executor callbacks: 401 missing/incorrect bearer, 404 missing/outside tenant, 409 stale claim or conflicting outcome; unexpected database failures may return 500. Malformed bodies may also be rejected by Spring. Management APIs have no built-in authentication; restrict to localhost or secured gateway.

## Tenant and job management

### Create tenant

`POST /api/tenants` — **201**; documented errors: 400, 409, 503

Creates a tenant namespace. IDs: 1–63 letters, digits, underscore or hyphen.

```bash
curl -i -X POST -H 'Content-Type: application/json' -d '{"id":"finance"}' "$BASE/api/tenants"
```

### Create execution group

`POST /api/tenants/{tenant}/groups` — **201**; documented errors: 400, 409, 503

Creates tenant/group queue routing metadata; no central concurrency limit.

```bash
curl -i -X POST -H 'Content-Type: application/json' -d '{"id":"linux"}' "$BASE/api/tenants/finance/groups"
```

### List execution groups

`GET /api/tenants/{tenant}/groups` — **200**; documented errors: 400, 503

List routing groups and queue names.

```bash
curl -i "$BASE/api/tenants/finance/groups"
```

### Create job and schedule

`POST /api/tenants/{tenant}/jobs` — **201**; documented errors: 400, 409, 503

Creates job and one schedule atomically. UNIX five-field cron; maxAttempts 1–10; catchUpLimit 1–1000; startPaused optional. `dispatchType` defaults to `MQ` (requires groupId and handler). `HTTP` requires `http` configuration rather than groupId or handler; see the [HTTP job example and defaults](HTTP-DISPATCH.md#register-and-trigger-an-http-job). For an event-only job, supply triggerType=EVENT and eventName instead of cron; omit recovery settings. See [Event triggers](EVENT-TRIGGERS.md#register-an-event-job).

```bash
curl -i -X POST -H 'Content-Type: application/json' -d '{"id":"report","groupId":"linux","handler":"echo","payload":"hello","maxAttempts":3,"cron":"0 9 * * MON-FRI","zone":"Asia/Kolkata","policy":"FIRE_ONCE","catchUpLimit":5,"startPaused":false}' "$BASE/api/tenants/finance/jobs"
```

### List jobs

`GET /api/tenants/{tenant}/jobs` — **200**; documented errors: 400, 503

Returns schedules for the tenant.

```bash
curl -i "$BASE/api/tenants/finance/jobs"
```

### Get job schedule

`GET /api/tenants/{tenant}/jobs/{job}` — **200**; documented errors: 400, 404, 503

Returns schedule, next fire, calendar and settings.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report"
```

### Get job dispatch configuration

`GET /api/tenants/{tenant}/jobs/{job}/dispatch` — **200**; documented errors: 400, 404, 503

Returns MQ or HTTP configuration without credential values. Execution history includes `dispatchType`.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report/dispatch"
```

### Replace job schedule

`PUT /api/tenants/{tenant}/jobs/{job}` — **200**; documented errors: 400, 404, 409, 503

Replaces expression, timezone and recovery policy; resets trigger to CRON. Preserves fire history. Rejects pending fixed-delay run.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"cron":"30 9 * * MON-FRI","zone":"Asia/Kolkata","policy":"FIRE_ONCE","catchUpLimit":5}' "$BASE/api/tenants/finance/jobs/report"
```

### Pause schedule

`POST /api/tenants/{tenant}/jobs/{job}/pause` — **204**; documented errors: 400, 404, 409, 503

Stops recurring scheduling. Manual triggers remain possible; existing executions are not cancelled.

```bash
curl -i -X POST "$BASE/api/tenants/finance/jobs/report/pause"
```

### Resume schedule

`POST /api/tenants/{tenant}/jobs/{job}/resume` — **204**; documented errors: 400, 404, 409, 503

Reactivates schedule; skips elapsed pause occurrences.

```bash
curl -i -X POST "$BASE/api/tenants/finance/jobs/report/resume"
```

### Trigger manually

`POST /api/tenants/{tenant}/jobs/{job}/trigger` — **202**; documented errors: 400, 404, 409, 503

Creates an ad-hoc fire, execution and outbox entry without moving recurring next fire. Bypasses calendar; execution window still checked.

```bash
curl -i -X POST "$BASE/api/tenants/finance/jobs/report/trigger"
```

### List execution history

`GET /api/tenants/{tenant}/jobs/{job}/executions` — **200**; documented errors: 400, 503

Returns status, attempt count and result; no claim token.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report/executions?limit=100"
```

### List execution attempts

`GET /api/tenants/{tenant}/jobs/{job}/executions/{id}/attempts` — **200**; documented errors: 400, 404, 503

Per-attempt status, start/end timestamps and result. Execution ID must belong to job.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report/executions/$EXECUTION_ID/attempts"
```

### List executor heartbeats

`GET /api/tenants/{tenant}/executors` — **200**; documented errors: 400, 503

Returns executor ID, queue and last-seen epoch milliseconds.

```bash
curl -i "$BASE/api/tenants/finance/executors"
```

## Scheduling policies and forecast

### Assign one calendar

`PUT /api/tenants/{tenant}/jobs/{job}/calendar` — **200**; documented errors: 400, 404, 409, 503

Assign existing calendar and rule. Set id and rule null to clear.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"id":"india-v1","rule":"BUSINESS_DAY"}' "$BASE/api/tenants/finance/jobs/report/calendar"
```

### Assign calendar composition

`PUT /api/tenants/{tenant}/jobs/{job}/calendars` — **200**; documented errors: 400, 404, 409, 503

AND/OR included calendars, exclusion holidays and rule. Null mode/rule and empty members clears composition.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"mode":"AND","include":["india-v1","uk-v1"],"exclude":[],"rule":"BUSINESS_DAY"}' "$BASE/api/tenants/finance/jobs/report/calendars"
```

### Forecast one job

`GET /api/tenants/{tenant}/jobs/{job}/forecast` — **200**; documented errors: 400, 404, 503

Read-only future occurrences. from defaults to DB now; end must be future; range <=366 days; limit 1–10000.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report/forecast?from=2027-01-01T00:00:00Z&to=2027-01-08T00:00:00Z&limit=100"
```

### Forecast tenant jobs

`GET /api/tenants/{tenant}/forecast` — **200**; documented errors: 400, 404, 503

Forecast up to 1000 jobs; ordered by scheduled time with counts and notes.

```bash
curl -i "$BASE/api/tenants/finance/forecast?from=2027-01-01T00:00:00Z&to=2027-01-08T00:00:00Z&limit=100"
```

### Set execution window

`PUT /api/tenants/{tenant}/jobs/{job}/window` — **200**; documented errors: 400, 404, 409, 503

Local job timezone; start inclusive/end exclusive; overnight supported; null/null clears. Outside-window execution is skipped at claim.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"start":"08:00","end":"18:00"}' "$BASE/api/tenants/finance/jobs/report/window"
```

### Set job overlap policy

`PUT /api/tenants/{tenant}/jobs/{job}/overlap` — **200**; documented errors: 400, 404, 409, 503

ALLOW, WAIT or SKIP. ALLOW with concurrency 0 is unlimited. WAIT/SKIP coordinate leases for this job only.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"policy":"WAIT","concurrency":1}' "$BASE/api/tenants/finance/jobs/report/overlap"
```

### Set trigger type

`PUT /api/tenants/{tenant}/jobs/{job}/trigger-type` — **200**; documented errors: 400, 404, 409, 503

Replaces single trigger: CRON, ONCE, FIXED_RATE, FIXED_DELAY, EVENT. EVENT requires eventName and no start/interval. Use the schedule replacement PUT with a cron expression to revert. UTC start; intervalMs 1000–31536000000 for rate/delay. ONCE uses 0; CRON null start and 0 interval.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"type":"FIXED_RATE","start":"2027-01-04T03:30:00Z","intervalMs":3600000}' "$BASE/api/tenants/finance/jobs/report/trigger-type"
```

### List misfire audit

`GET /api/tenants/{tenant}/jobs/{job}/misfires` — **200**; documented errors: 400, 503

Lists bounded recovery audit ranges and fire references; calendar-filtered dates are not misfires.

```bash
curl -i "$BASE/api/tenants/finance/jobs/report/misfires?limit=100"
```

### Set misfire recovery

`PUT /api/tenants/{tenant}/jobs/{job}/recovery` — **200**; documented errors: 400, 404, 409, 503

SKIP, FIRE_ONCE, CATCH_UP or HOLD; catchUpLimit 1–1000; maxLatenessMs 0 unlimited, up to 365 days.

```bash
curl -i -X PUT -H 'Content-Type: application/json' -d '{"policy":"HOLD","catchUpLimit":5,"maxLatenessMs":86400000}' "$BASE/api/tenants/finance/jobs/report/recovery"
```

### Release held execution

`POST /api/tenants/{tenant}/jobs/{job}/executions/{execution}/release` — **204**; documented errors: 400, 409, 503

Changes HELD execution to PENDING and outbox to READY. Requires actual held ID.

```bash
curl -i -X POST "$BASE/api/tenants/finance/jobs/report/executions/$HELD_EXECUTION_ID/release"
```

### Drop held execution

`POST /api/tenants/{tenant}/jobs/{job}/executions/{execution}/drop` — **204**; documented errors: 400, 409, 503

Changes HELD execution to SKIPPED and outbox to CANCELLED; audit retained.

```bash
curl -i -X POST "$BASE/api/tenants/finance/jobs/report/executions/$HELD_EXECUTION_ID/drop"
```

## Business calendars

### Create simple calendar

`POST /api/tenants/{tenant}/calendars` — **201**; documented errors: 400, 404, 409, 503

Creates immutable calendar; weekdays, holidays, working overrides.

```bash
curl -i -X POST -H 'Content-Type: application/json' -d '{"id":"india","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"holidays":["2027-01-26"],"workingOverrides":[],"fiscalYearStartMonth":4}' "$BASE/api/tenants/finance/calendars"
```

### Get calendar

`GET /api/tenants/{tenant}/calendars/{calendar}` — **200**; documented errors: 400, 404, 503

Returns stored calendar by exact revision or simple calendar key.

```bash
curl -i "$BASE/api/tenants/finance/calendars/india-v1"
```

### Create versioned calendar

`POST /api/tenants/{tenant}/calendars/versions` — **201**; documented errors: 400, 404, 409, 503

Creates immutable revision, key id-vN. Effective dates bound coverage; existing assignments do not switch automatically.

```bash
curl -i -X POST -H 'Content-Type: application/json' -d '{"id":"india","version":1,"name":"India 2027","effectiveFrom":"2027-01-01","effectiveTo":"2027-12-31","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"fiscalYearStartMonth":4,"exceptions":[{"date":"2027-01-26","type":"NON_WORKING","description":"Republic Day"}]}' "$BASE/api/tenants/finance/calendars/versions"
```

### List calendars

`GET /api/tenants/{tenant}/calendars` — **200**; documented errors: 400, 404, 503

Returns all tenant calendar revisions.

```bash
curl -i "$BASE/api/tenants/finance/calendars"
```

### Download Excel calendar template

`GET /api/tenants/{tenant}/calendars/template.xlsx` — **200**; documented errors: 400, 404, 503

Download two-sheet template with tenant prefilled.

```bash
curl -fS -o calendar-template.xlsx "$BASE/api/tenants/finance/calendars/template.xlsx"
```

### Import Excel calendar

`POST /api/tenants/{tenant}/calendars/import/xlsx` — **201**; documented errors: 400, 404, 409, 503

Multipart file part with completed workbook. Tenant must match; literal cells only; max 2 MiB.

```bash
curl -i -X POST -F "file=@calendar.xlsx" "$BASE/api/tenants/finance/calendars/import/xlsx"
```

### Import CSV calendar exceptions

`POST /api/tenants/{tenant}/calendars/import/csv` — **201**; documented errors: 400, 404, 409, 503

Multipart definition part is JSON CalendarInput with empty exceptions; file part is UTF-8 CSV with Date,Day Type,Description headers. Max 2 MiB.

```bash
curl -i -X POST -F 'definition={"id":"uk","version":1,"name":"UK 2027","effectiveFrom":"2027-01-01","effectiveTo":"2027-12-31","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"fiscalYearStartMonth":4,"exceptions":[]};type=application/json' -F "file=@calendar.csv" "$BASE/api/tenants/finance/calendars/import/csv"
```

### Export Excel calendar

`GET /api/tenants/{tenant}/calendars/{calendar}/xlsx` — **200**; documented errors: 400, 404, 503

Downloads full calendar in two-sheet workbook.

```bash
curl -fS -o india-v1.xlsx "$BASE/api/tenants/finance/calendars/india-v1/xlsx"
```

### Export CSV exceptions

`GET /api/tenants/{tenant}/calendars/{calendar}/csv` — **200**; documented errors: 400, 404, 503

Downloads exception dates and descriptions; definition metadata not included.

```bash
curl -fS -o india-v1.csv "$BASE/api/tenants/finance/calendars/india-v1/csv"
```

### Preview calendar year

`GET /api/tenants/{tenant}/calendars/{calendar}/preview` — **200**; documented errors: 400, 404, 503

Returns each date, coverage, business-day status and exception type.

```bash
curl -i "$BASE/api/tenants/finance/calendars/india-v1/preview?year=2027"
```

### Preview revision impact

`GET /api/tenants/{tenant}/calendars/{calendar}/impact` — **200**; documented errors: 400, 404, 503

Read-only potential next-fire changes for assigned jobs when replacing calendar with candidate revision of same logical calendar.

```bash
curl -i "$BASE/api/tenants/finance/calendars/india-v1/impact?candidate=india-v2"
```

### List expiring calendars

`GET /api/tenants/{tenant}/calendars/expiry` — **200**; documented errors: 400, 404, 503

Returns validity ends on or before cutoff, including expired calendars; withinDays 0–366.

```bash
curl -i "$BASE/api/tenants/finance/calendars/expiry?withinDays=30"
```

## Event triggers

Event routes use the separate tenant-scoped bearer secret configured under kalachakra.event-tokens, not the executor secret. See [Event triggers](EVENT-TRIGGERS.md).

### Submit event

`POST /api/tenants/{tenant}/events` — **202**; errors: 400, 401, 404, 409, 503.

The receipt, fires, executions and outbox records commit atomically. Identical duplicate submissions return the prior receipt with duplicate=true. A conflicting name/source for the same ID returns 409.

```bash
curl -i -X POST -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" -H 'Content-Type: application/json' -d '{"eventId":"FILE-001","eventName":"DAILY_FILE_RECEIVED","source":"file-transfer"}' "$BASE/api/tenants/finance/events"
```

### List event receipts

`GET /api/tenants/{tenant}/events?limit=100` — **200**; errors: 400, 401, 404, 503. Limit 1–1000.

```bash
curl -i -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" "$BASE/api/tenants/finance/events?limit=100"
```

### Get event details

`GET /api/tenants/{tenant}/events/{eventId}` — **200**; errors: 400, 401, 404, 503.

Returns receipt and associated execution IDs, schedules, dispatch type and current status.

```bash
curl -i -H "Authorization: Bearer $FINANCE_EVENT_TOKEN" "$BASE/api/tenants/finance/events/FILE-001"
```

## Executor callbacks

### Claim execution

`POST /api/tenants/{tenant}/executions/{id}/claim` — **200**; documented errors: 400, 401, 404

Acquire fenced lease. CLAIMED permits execution; BUSY defer; TERMINAL includes optional `terminalStatus` (SUCCEEDED, FAILED, SKIPPED) and must not execute again; REJECTED wrong group. The reference executor transfers FAILED and REJECTED deliveries to its DLQ before ack. Reuse same token on uncertain retry. Lease 3–3600 seconds.

```bash
curl -i -X POST -H "Authorization: Bearer $FINANCE_EXECUTOR_TOKEN" -H 'Content-Type: application/json' -d '{"groupId":"linux","token":"12345678-1234-4abc-8abc-1234567890ab","leaseSeconds":60}' "$BASE/api/tenants/finance/executions/$EXECUTION_ID/claim"
```

### Renew execution lease

`POST /api/tenants/{tenant}/executions/{id}/renew` — **204**; documented errors: 400, 401, 404, 409

Extend live lease with claim token. 409 means lost or expired claim.

```bash
curl -i -X POST -H "Authorization: Bearer $FINANCE_EXECUTOR_TOKEN" -H 'Content-Type: application/json' -d '{"token":"12345678-1234-4abc-8abc-1234567890ab","leaseSeconds":60}' "$BASE/api/tenants/finance/executions/$EXECUTION_ID/renew"
```

### Report execution outcome

`POST /api/tenants/{tenant}/executions/{id}/complete` — **204**; documented errors: 400, 401, 404, 409

SUCCEEDED, FAILED or RETRY for MQ; only SUCCEEDED or FAILED for HTTP callbacks. HTTP jobs with asynchronous completion receive the token and attempt in the outbound request headers, and cannot be claimed or renewed through the MQ executor APIs. Matching token and attempt required. Identical completion idempotent. RETRY returns PENDING; tenant must retain or confirm transfer to its retry queue. 409 stale/conflicting outcome.

```bash
curl -i -X POST -H "Authorization: Bearer $FINANCE_EXECUTOR_TOKEN" -H 'Content-Type: application/json' -d '{"token":"12345678-1234-4abc-8abc-1234567890ab","attempt":1,"outcome":"SUCCEEDED","result":"done"}' "$BASE/api/tenants/finance/executions/$EXECUTION_ID/complete"
```

### Register executor heartbeat

`POST /api/tenants/{tenant}/executions/heartbeat` — **204**; documented errors: 400, 401, 404

Record worker liveness for existing tenant/group. Worker IDs should be unique across platform.

```bash
curl -i -X POST -H "Authorization: Bearer $FINANCE_EXECUTOR_TOKEN" -H 'Content-Type: application/json' -d '{"workerId":"finance-worker-1","groupId":"linux"}' "$BASE/api/tenants/finance/executions/heartbeat"
```

## Operational endpoints (Actuator)

Excluded from scheduler OpenAPI. Secure independently.

| Endpoint | Example | Purpose |
|---|---|---|
| GET /actuator | `curl "$BASE/actuator"` | Discovery |
| GET /actuator/health | `curl "$BASE/actuator/health"` | Health |
| GET /actuator/info | `curl "$BASE/actuator/info"` | Application information |
| GET /actuator/metrics | `curl "$BASE/actuator/metrics"` | Meter names |
| GET /actuator/metrics/kalachakra.outbox.pending | `curl "$BASE/actuator/metrics/kalachakra.outbox.pending"` | Meter detail |
| GET /actuator/prometheus | `curl "$BASE/actuator/prometheus"` | Prometheus scrape |

See [README](../README.md) for Swagger and OpenAPI URLs.


## Deadline alerts

Optional `deadline` in the create-job body uses the same policy as the PUT example.

### Get deadline configuration

```sh
curl "$BASE/api/tenants/finance/jobs/report/deadline"
```

### Set or clear deadline configuration

```sh
curl -X PUT "$BASE/api/tenants/finance/jobs/report/deadline" -H 'Content-Type: application/json' \
  -d '{"deadline":{"reference":"SCHEDULED_TIME","intervalSeconds":1800,"alertType":"EMAIL","alertDestination":"ops@example.com"}}'
```

Send `{"deadline":null}` to clear the policy for future executions only.

### List deadline alerts

```sh
curl "$BASE/api/tenants/finance/jobs/report/deadline-alerts?limit=100"
```

History includes deadline, detection time, execution state and notification delivery status. The execution-history response includes `deadlineAt`, `deadlineStatus` and `completedAt` (epoch milliseconds; nullable timestamps). See [Deadline alerts](DEADLINE-ALERTS.md).

### Dependency-aware scheduling

Configure or inspect a job with `PUT/GET /api/tenants/{tenant}/jobs/{job}/dependencies`. Inspect one occurrence via `GET /api/tenants/{tenant}/jobs/{job}/executions/{execution}/dependencies`. See [job dependencies](JOB-DEPENDENCIES.md) for request examples and semantics.

# Deadline alerts (main — unreleased)

A job owner defines when an execution should finish. Deadline monitoring and
notifications do not change the schedule, dispatch, execution result or tenant retries.
This is completion tracking, not an SLA or execution timeout.

## Configure a job

Include an optional `deadline` object when creating a job, or configure a registered job:

```sh
BASE=http://localhost:8080/api/tenants/finance/jobs/report
curl -X PUT "$BASE/deadline" -H 'Content-Type: application/json' -d '{
  "deadline": {
    "reference":"SCHEDULED_TIME",
    "intervalSeconds":1800,
    "alertType":"EMAIL",
    "alertDestination":"ops@example.com"
  }
}'
curl "$BASE/deadline"
```

| Reference | Calculation |
|---|---|
| SCHEDULED_TIME | Original fire's scheduled instant + interval (includes recovery lateness) |
| TRIGGER_TIME | Fire recording instant + interval (manual, event or scheduled) |
| EXECUTION_START_TIME | First successful execution claim + interval (no alert before first claim) |

Manual/event scheduled instants are their trigger instants. Intervals are elapsed
seconds (1 to 31,536,000); use the job's named timezone to choose the cron time.
UTC epoch timestamps are persisted. A finish at or after the deadline counts
as a breach. No wall-clock absolute deadline or recurring reminders in this version.
A policy is copied to each fire's execution; changes and disabling via
`{"deadline":null}` only affect future executions.

## Enable the runtime

| Environment variable | Default |
|---|---|
| DEADLINE_MONITOR_ENABLED | false |
| DEADLINE_POLL_MS | 5000 |
| DEADLINE_BATCH_SIZE | 100 |
| ALERT_PUBLISHER_ENABLED | false |
| ALERT_POLL_MS | 1000 |

Enable both roles for live notifications, on the same server or independently.
Each monitor queries only indexed due PENDING deadline rows in bounded batches.
Breaching the deadline and inserting its unique alert record are one transaction.
The publisher claims one notification per pass with a 120-second lease; SMTP/HTTP
I/O runs outside the database transaction. No broker or leader service required.

### EMAIL

The recipient is one plain email address. SMTP is configured centrally, not in
job data. For example, configure the following environment variables in your
protected deployment configuration:

```sh
export DEADLINE_MONITOR_ENABLED=true
export ALERT_PUBLISHER_ENABLED=true
export ALERT_MAIL_FROM=scheduler@example.com
export SPRING_MAIL_HOST=smtp.example.com
export SPRING_MAIL_PORT=587
export SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH=true
export SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE=true
export SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED=true
# Supply SPRING_MAIL_USERNAME and SPRING_MAIL_PASSWORD through your secret store.
```

The generated subject identifies tenant/job. The fixed plain text body includes
tenant, job, execution ID, deadline, detection time (UTC) and execution state.
SMTP acceptance is recorded as SENT, not proof of inbox delivery. SMTP is optional;
no mail server is needed for webhook-only deployments. Use the infrastructure's
authorized recipient and sender policies to prevent mail abuse.

### WEBHOOK

```sh
curl -X PUT "$BASE/deadline" -H 'Content-Type: application/json' -d '{
 "deadline":{"reference":"TRIGGER_TIME","intervalSeconds":1800,
 "alertType":"WEBHOOK","alertDestination":"https://ops.example.com/alerts",
 "authenticationRef":"alerts"}
}'
```

Configure `HTTP_ALLOWED_ORIGINS=finance=https://ops.example.com` and the
existing `kalachakra.http-auth.finance.alerts` secret reference as described in
[HTTP dispatch](HTTP-DISPATCH.md). Webhook credentials are optional, never stored
in job data. Use HTTPS in production. Redirects and URL query strings are rejected;
do not embed secrets in the URI. Restrict outbound network access. Job-level
HTTP dispatch does not need to be enabled to use webhook alerts.

The endpoint accepts POST JSON, for example:

```json
{"eventType":"DEADLINE_BREACHED","alertId":"execution-id","executionId":"execution-id",
 "tenantId":"finance","jobId":"report","deadlineAt":"2027-01-01T04:00:00Z",
 "breachedAt":"2027-01-01T04:00:02Z","executionStatus":"RUNNING"}
```

Expect HTTP 2xx for acceptance. Requests carry `Idempotency-Key: deadline-<execution-id>`
and `X-Kalachakra-Alert-Id`; no execution claim token. Retry on network failures,
408, 429, 5xx, and SMTP send errors (up to five attempts with backoff).
Other HTTP status codes and unavailable destination configuration fail the notification.
Crash/timeout after remote acceptance can duplicate a notification; webhook receivers
should deduplicate by alert ID. SENT means the remote endpoint accepted the alert.

## Operational behaviour

| Scenario | Outcome |
|---|---|
| Job finishes before deadline, whether successful or failed | COMPLETED_ON_TIME; execution outcome is separate |
| Waiting for dispatch, held, running or retrying after deadline | BREACHED, one alert |
| First-claim deadline, job not yet claimed | WAITING_START |
| Tenant retries | Original deadline retained |
| Skipped or dropped before deadline | CANCELLED |
| Skipped/dropped or completed at/after deadline | BREACHED retained, even if monitoring was down |
| Scheduler downtime | Recovered fires follow misfire policy; discarded occurrences have no execution to track |
| Monitor down | Restart detects overdue persisted executions; terminal transition itself records a late breach |
| Alert publisher down | Pending alerts persist; expired leases can be reclaimed |
| Concurrent instances | Conditional update + unique execution-ID alert record; delivery lease fencing |
| Failed delivery | Independent FAILED audit; execution status unchanged |

`GET /api/tenants/{tenant}/jobs/{job}/deadline-alerts?limit=100` lists breach
and notification history. Execution history exposes deadlineAt, deadlineStatus and
completedAt. Protect management endpoints using the existing deployment access
controls; credentials and job payloads are excluded from messages and logs.

## Database upgrade

Main has 15 tables. Use consolidated DDL on a fresh installation. For a database
already on v0.23.0, **back up, stop all server/executor instances, and apply the
matching script once** before starting the new binaries. Older schemas require HTTP
and event migrations first. Existing jobs and executions retain their state with
deadlines disabled; legacy completed_at remains null. No mixed-version rolling upgrade.

- [PostgreSQL](../scheduler-persistence/src/main/resources/db/upgrade-deadline/postgresql.sql)
- [Oracle](../scheduler-persistence/src/main/resources/db/upgrade-deadline/oracle.sql)
- [H2](../scheduler-persistence/src/main/resources/db/upgrade-deadline/h2.sql)

Native database and real SMTP validation are deployment-specific; H2 dialect
simulation is not a substitute for native database upgrade testing.

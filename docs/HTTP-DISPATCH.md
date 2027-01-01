# HTTP dispatch (MQ or HTTP per job)

Direct HTTP dispatch is available starting with v0.23.0.
A job still has one trigger. The core scheduler creates its fire, execution
and outbox intent in one transaction; it never calls a remote service.

- **MQ** (default): existing tenant/execution-group queue and executor.
- **HTTP**: a separate bounded HTTP dispatcher invokes an approved endpoint
  directly from the durable outbox. No RabbitMQ or tenant executor is required.
  Mixed deployments can enable both independent dispatchers.

## Start an HTTP-only instance

Build with `mvn clean verify`. Initialize a fresh schema or apply the optional
[existing-installation upgrade](#existing-installations) first. For a local
H2 demo, run a test HTTP service on port 9000, then:

```sh
export PUBLISHER_ENABLED=false
export HTTP_DISPATCH_ENABLED=true
export HTTP_ALLOWED_ORIGINS=finance=http://127.0.0.1:9000
export HTTP_DISPATCH_WORKERS=4
export HTTP_DISPATCH_POLL_MS=1000
java -jar scheduler-app/target/scheduler-app-0.24.0.jar
```

| Setting | Default | Purpose |
|---|---|---|
| HTTP_DISPATCH_ENABLED | false | Independent HTTP runtime |
| HTTP_ALLOWED_ORIGINS | empty (deny all) | Comma-separated `tenant=https://host:port` entries |
| HTTP_DISPATCH_WORKERS | 4 | 1–16 concurrent requests per instance |
| HTTP_DISPATCH_POLL_MS | 1000 | Delay between cycles, minimum 100 ms |

Use exact origins (scheme, host and port); no wildcard or path patterns.
Each tenant must have its own permitted origins. HTTPS is recommended for
production; HTTP is useful for local tests or explicitly approved internal
networks. Each worker claims a single execution at a time. HTTP never blocks
the scheduler or MQ publisher. Scale workers or HTTP-enabled instances
independently, while sharing the scheduling database.

## Register and trigger an HTTP job

The management API remains unauthenticated and binds to localhost by default; protect it with a secured gateway for remote access.
A tenant is required; an execution group and handler are not.

```sh
BASE=http://127.0.0.1:8080/api/tenants
curl -fsS -X POST -H 'Content-Type: application/json' \
  -d '{"id":"finance"}' "$BASE"
curl -fsS -X POST -H 'Content-Type: application/json' \
  -d '{
    "id":"daily-reconcile",
    "dispatchType":"HTTP",
    "http":{
      "url":"http://127.0.0.1:9000/reconcile",
      "method":"POST",
      "timeoutSeconds":30,
      "idempotent":false,
      "callbackTimeoutSeconds":0
    },
    "payload":"{\"date\":\"2027-01-01\"}",
    "maxAttempts":1,
    "cron":"0 6 * * *",
    "zone":"Asia/Kolkata",
    "policy":"FIRE_ONCE",
    "catchUpLimit":1
  }' "$BASE/finance/jobs"
curl -fsS -X POST "$BASE/finance/jobs/daily-reconcile/trigger"
curl -fsS "$BASE/finance/jobs/daily-reconcile/dispatch"
curl -fsS "$BASE/finance/jobs/daily-reconcile/executions"
```

The caller supplies a JSON-text payload (default `{}` for HTTP; up to 2,000
characters). GET and HEAD send no request body. Supported methods: GET, HEAD,
POST, PUT, PATCH, DELETE. Timeout 1–60 seconds (default 30). Idempotency is false by default; callback timeout defaults to 0. For a credential reference
such as `"authenticationRef":"reports"`, set the tenant-scoped bearer secret
via external Spring configuration, for example through a protected
`kalachakra.http-auth.finance.reports` property. Credentials are not stored in
jobs/executions, returned in management responses, or written to application
logs. Keep secret values outside checked-in config.

## Outcome contract

| Event | Ledger and outbox behaviour |
|---|---|
| HTTP 2xx except 202 | SUCCEEDED / SENT. Endpoint contract must mean work completed. |
| HTTP 202 with callback configured | RUNNING / SENT. Await authenticated completion. |
| HTTP 202 without callback | FAILED / SENT; result explicitly says completion unconfirmed. |
| 3xx, other terminal 4xx | FAILED / SENT; redirects never followed. |
| HTTP 408, 429, 5xx | RETRY / READY only with explicit idempotency and attempts remaining; otherwise FAILED / SENT. |
| Timeout or network I/O error | Outcome unknown; retry only if idempotent and attempts remain. Otherwise FAILED / CANCELLED. |
| Disallowed endpoint or missing credential | FAILED / CANCELLED; no HTTP invocation. |
| Crash before recording response | Expired attempt audited; retry only if idempotent and budget remains, otherwise FAILED / CANCELLED. |
| Callback timeout | FAILED with expired attempt; already accepted request is not retransmitted. |

The HTTP result stores only response status or a bounded diagnostic, not the
response body. `SENT` means the transport returned a response or an authenticated
callback proved acceptance; it does not itself mean business success. HTTP
uses an internal routing label `http.<tenant>.<job>` in the existing `queue_name`
column; this is not a RabbitMQ queue. `dispatchType` in execution history
distinguishes the transport. Management schedule responses remain compatible.

### Asynchronous completion (202)

Specify `callbackTimeoutSeconds` (1–3600) if the endpoint returns 202 and
later reports the actual outcome. The service receives these headers:

- `Idempotency-Key` and `X-Kalachakra-Execution-Id`: stable execution ID.
- `X-Kalachakra-Attempt`: attempt number.
- `X-Kalachakra-Claim-Token`: only when callbacks are configured; treat as secret.

Configure the tenant executor bearer token on the Kalachakra server and on the
trusted endpoint separately. The callback uses the existing
`POST /api/tenants/{tenant}/executions/{id}/complete` API with tenant bearer
authentication and the received claim token and attempt:

```json
{"token":"<received-claim-token>","attempt":1,"outcome":"SUCCEEDED","result":"Completed"}
```

Only terminal SUCCEEDED / FAILED callbacks are accepted for HTTP. MQ claim
and renew APIs are not available to HTTP jobs. Stale/expired claims are rejected.
If the completion callback arrives before the 202 response is recorded,
the dispatcher preserves the committed outcome. A callback timeout is tracked
separately from the planned deadline-monitoring capability.

## Retries and safety

Use `maxAttempts: 1` unless the endpoint can reliably deduplicate by
`Idempotency-Key`. Explicit `idempotent:true` enables bounded retry with the
existing durable outbox backoff (up to 10 attempts). A lost response does not
prove no external side effect occurred. No exactly-once external guarantee.

The HTTP client follows no redirects, validates the URL and exact tenant
origin, and does not read arbitrary response bodies. User info and fragments
in URLs are rejected. Avoid query-string secrets. Operators must restrict
outbound egress to approved addresses/services (including DNS changes and
private infrastructure), protect management endpoints, use trusted TLS
endpoints and scope credentials to each tenant. The allowlist is not a
substitute for network access controls. Do not expose arbitrary URL dispatch
to untrusted tenants.

## Existing installations

Fresh H2/PostgreSQL/Oracle schema files remain complete CREATE scripts without
ALTER statements. For an existing **original 0.22.0 MQ-only schema**, stop
all Kalachakra applications/executors and take a recoverable backup. Apply the
matching optional one-time upgrade below in the existing dedicated schema.
Do not apply it to fresh installations or already upgraded databases. Test on
a clone first; Oracle/H2 DDL can commit implicitly.

- [PostgreSQL upgrade](../scheduler-persistence/src/main/resources/db/upgrade-http/postgresql.sql)
- [Oracle upgrade](../scheduler-persistence/src/main/resources/db/upgrade-http/oracle.sql)
- [H2 upgrade](../scheduler-persistence/src/main/resources/db/upgrade-http/h2.sql)

Existing jobs/executions/outbox records default to MQ. For v0.23.0 or later, also apply the subsequent [event upgrade](EVENT-TRIGGERS.md#data-model-and-upgrade) if not already applied. For v0.24.0, apply the [deadline migration](DEADLINE-ALERTS.md#database-upgrade) after the event upgrade. Mixed-version rolling
upgrades are not supported. These native upgrade scripts need validation in the
target database before production use. The HTTP upgrade itself adds no tables.

## Validation

Run `mvn clean verify` and `python3 scripts/http-smoke.py` from the project
root. The smoke starts the real application with MQ disabled and a disposable
local HTTP endpoint. Existing broker/HA smoke tests exercise the original path.

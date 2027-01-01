# Execution and result reporting

Central server owns durable execution and attempt state. Tenant executors own
the actual job, thread capacity, resource consumption and retry decision.
The outbox publishes the execution ID (plain text, durable message), not
business logic or credentials, to kalachakra.<tenant>.<group>.

## Tenant API authentication

Configure a strong random tenant secret on every API server in protected
external YAML. Example structure (replace placeholder with a secret >=32
characters; never commit real secrets):

```yaml
kalachakra:
  executor-tokens:
    finance: "${FINANCE_EXECUTOR_TOKEN}"
```

Start with --spring.config.additional-location=file:./executor-api.yml.
All calls below use Authorization: Bearer <tenant-secret>. Missing tenant
secret or incorrect authorization returns 401. Cross-tenant execution IDs
return 404. The example secret is per tenant; operators should implement
enterprise identity, group-level authorization if required, rotating secrets,
TLS and broker ACLs before production. Management routes and Actuator must be
restricted separately (localhost by default, use an authenticated gateway).
Do not give tenant executors direct database access.

## Protocol

For tenant finance, base /api/tenants/finance/executions:

1. POST /{executionId}/claim with
   {"groupId":"linux","token":"<random UUID>","leaseSeconds":60}.
   Returns decision CLAIMED (payload, handler, scheduleId, attempt, maxAttempts,
   token), BUSY (defer rather than execute), TERMINAL (with terminalStatus:
   SUCCEEDED, FAILED or SKIPPED; no handler rerun), or REJECTED (wrong group).
   Unknown execution: 404. The reference executor confirms transfer of FAILED,
   REJECTED and unknown execution deliveries to the group DLQ before ack.
   Store the random token in the local delivery context. Retry an uncertain
   claim request with the **same** token. Repeated live claims with the same
   token return the same attempt; a new token cannot take an unexpired claim.
2. POST /{executionId}/renew with {"token":"...","leaseSeconds":60}.
   204 means heartbeat accepted; 409 means stale/expired claim. Renew well
   before expiration. Do not continue side effects if ownership is lost.
3. POST /{executionId}/complete with
   {"token":"...","attempt":1,"outcome":"RETRY","result":"transient failure"}.
   Outcomes: SUCCEEDED / FAILED / RETRY. The client may terminate early, or
   retry when it has attempts remaining. 204 commits state and audit; 409
   rejects stale claims, conflicting results or a RETRY beyond configured
   maximum. Identical completion for a prior accepted attempt is idempotent.
   Only after durable confirmation may a terminal delivery be acknowledged.
   RETRY releases the claim to PENDING; the tenant chooses retry timing and
   must retain the delivery or confirm its transfer to a retry queue. No new scheduling occurrence is created.
4. Optional POST /heartbeat with {"workerId":"<uuid>","groupId":"linux"}.
   Registers liveness, not a guarantee of broker or handler availability.

The administrator can inspect GET /api/tenants/finance/jobs/report/executions
and GET /api/tenants/finance/jobs/report/executions/{id}/attempts.
Ownership tokens are not exposed by management history endpoints.

Execution attempts have a unique claim token, attempt number, start/end
timestamps, status and bounded result. Expired RUNNING attempts are marked
EXPIRED on a subsequent claim; if final attempt expired, the execution is
marked FAILED with unknown outcome. Old owners cannot overwrite newer results.
One logical execution retains the same ID across attempts.

## Optional reference executor

A separate executable, with no JDBC driver or scheduler DB credentials:

```sh
export EXECUTION_API_URL=http://127.0.0.1:8080
export TENANT_ID=finance
export EXECUTOR_TOKEN="$FINANCE_EXECUTOR_TOKEN"
export EXECUTOR_QUEUE=kalachakra.finance.linux
export AMQP_URI=amqp://guest:guest@localhost:5672/%2F
export EXECUTOR_SLOTS=2
export EXECUTOR_RETRY_DELAY_SECONDS=5
export RABBIT_QUORUM=true
java -jar tenant-executor/target/tenant-executor-0.24.0-exec.jar
```

Use HTTPS for a non-local execution API. Use AMQPS and broker tenant ACLs
across trust boundaries. The tenant chooses worker JVMs and slots. The
reference executor reports RETRY, publishes the same execution ID to the durable
group retry queue with confirmation, then acknowledges the original delivery.
RabbitMQ expires messages after the group TTL and routes them back. No worker
slot sleeps during normal retry. BUSY and uncertain API results also defer,
without increasing attempts until a new claim succeeds. Read [broker guide](BROKER.md)
for TTL configuration, DLQ, migration and reliability boundaries.

Local trusted handlers noop and echo are present for demonstration. For a
fixed script, set EXECUTOR_COMMAND_FILE to a JSON file:

```json
{"daily-report":{"argv":["/opt/jobs/daily-report.sh","--daily"],"timeoutSeconds":300}}
```

Only locally configured commands execute; never arbitrary API-provided shell
text. Output is discarded; nonzero exit or timeout reports failure. Process
termination is best effort; use OS permissions, isolation and resource controls.

## Reliability boundary

Broker redelivery and lost callbacks are expected. Claims and completion
reports are fenced; duplicate terminal deliveries never rerun handlers.
FAILED deliveries are transferred to the DLQ before acknowledgement. The central server does not promise exactly-once external
side effects; tenant business operations should be idempotent using execution
ID. The reference executor cannot forcibly stop arbitrary Java handler code
after losing a lease. Use cooperative interruption or tenant-specific isolation.

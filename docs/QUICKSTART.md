# Five-minute quick start

Try the scheduler and its REST API without Maven, RabbitMQ or an external database.
This local development demo uses the released v0.24.0 executable, Java 21, curl,
and the automatically initialized H2 database. Allow time for downloading the JAR.

## 1. Download and start

In a new directory (so there is no previously created demo data):

```sh
mkdir -p kalachakra-demo
cd kalachakra-demo
curl -fL -o scheduler-app-0.24.0.jar \
  https://github.com/Masala-Code/kalachakra-dispatch/releases/download/v0.24.0/scheduler-app-0.24.0.jar
java -jar scheduler-app-0.24.0.jar
```

Keep the server running. It binds to 127.0.0.1:8080 by default; the scheduler
is enabled and the publisher is disabled. In another terminal:

```sh
curl -fsS http://127.0.0.1:8080/actuator/health
```

Expect `UP`. Open [Swagger UI](http://localhost:8080/swagger-ui.html) for
interactive API documentation, or use the commands below.

## 2. Register a tenant and execution group

```sh
BASE=http://127.0.0.1:8080/api/tenants
curl -fsS -X POST "$BASE" \
  -H 'Content-Type: application/json' -d '{"id":"finance"}'
curl -fsS -X POST "$BASE/finance/groups" \
  -H 'Content-Type: application/json' -d '{"id":"linux"}'
```

The finance/linux group routes to `kalachakra.finance.linux` when publishing is enabled.

## 3. Register a job

```sh
curl -fsS -X POST "$BASE/finance/jobs" \
  -H 'Content-Type: application/json' -d '{
    "id":"daily-report","groupId":"linux","handler":"echo","payload":"hello",
    "maxAttempts":3,"cron":"0 9 * * MON-FRI","zone":"Asia/Kolkata",
    "policy":"FIRE_ONCE","catchUpLimit":10
  }'
```

This is a five-field UNIX Cron Styled schedule for 9 AM on weekdays in India.
FIRE_ONCE coalesces missed occurrences according to misfire rules.

## 4. Trigger without waiting for the cron time

```sh
curl -fsS -X POST "$BASE/finance/jobs/daily-report/trigger"
curl -fsS "$BASE/finance/jobs/daily-report/executions"
```

The API accepts the manual trigger (HTTP 202) and returns an execution history.
A manual occurrence has been persisted with a PENDING execution and a durable
outbox record; no actual business job runs in this demonstration. The recurring
schedule is not advanced by the manual trigger.

## 5. Explore or run end-to-end

- Use Swagger to inspect jobs, calendars, forecast, pause/resume and history.
- To execute the job, configure RabbitMQ and tenant authentication, enable the
  publisher, and start the optional reference executor using the
  [deployment guide's broker setup](DEPLOYMENT.md#enable-rabbitmq-dispatch-and-start-an-executor)
  and [execution API](EXECUTION-API.md).
- See [operational behavior](OPERATIONAL-BEHAVIOUR.md) for recovery scenarios.

Stop the server with Ctrl+C. The local H2 data remains in the demo directory;
use a fresh directory or different IDs for another demonstration.
This walkthrough is for local development, not a production security configuration.

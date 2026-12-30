-- Read-only PostgreSQL checks. Replace YOUR-TEST-TENANT in each query.
-- In pgAdmin, execute individually after the scheduled minute.
-- Wait for the outbox to drain before evaluating published-event counts.

-- Job, fire, execution and outbox reconciliation.
SELECT COUNT(DISTINCT j.schedule_id) AS total_jobs,
       COUNT(DISTINCT f.id) AS total_fires,
       COUNT(DISTINCT e.id) AS total_executions,
       COUNT(DISTINCT e.id) FILTER (WHERE e.status = 'PENDING') AS pending_executions,
       COUNT(DISTINCT o.id) FILTER (WHERE o.state = 'SENT') AS published_events,
       COUNT(DISTINCT o.id) FILTER (WHERE o.state <> 'SENT') AS unpublished_events
FROM jobs j
LEFT JOIN fires f ON f.schedule_id = j.schedule_id
LEFT JOIN executions e ON e.id = f.id
LEFT JOIN event_outbox o ON o.id = e.id
WHERE j.tenant_id = 'YOUR-TEST-TENANT';

-- Scheduler recording latency, not broker delivery or tenant execution time.
SELECT COUNT(*) AS total_fires,
       TO_TIMESTAMP(MIN(f.scheduled_at)/1000.0) AT TIME ZONE 'Asia/Kolkata' AS scheduled_time,
       TO_TIMESTAMP(MIN(f.recorded_at)/1000.0) AT TIME ZONE 'Asia/Kolkata' AS first_fire_time,
       TO_TIMESTAMP(MAX(f.recorded_at)/1000.0) AT TIME ZONE 'Asia/Kolkata' AS last_fire_time,
       ROUND(AVG(f.recorded_at-f.scheduled_at), 2) AS avg_latency_ms,
       MIN(f.recorded_at-f.scheduled_at) AS min_latency_ms,
       MAX(f.recorded_at-f.scheduled_at) AS max_latency_ms,
       ROUND((PERCENTILE_CONT(0.95) WITHIN GROUP
              (ORDER BY f.recorded_at-f.scheduled_at))::numeric, 2) AS p95_latency_ms,
       ROUND((MAX(f.recorded_at)-MIN(f.scheduled_at))/1000.0, 2) AS total_scheduling_seconds
FROM fires f JOIN jobs j ON f.schedule_id = j.schedule_id
WHERE j.tenant_id = 'YOUR-TEST-TENANT';

-- Duplicate scheduled occurrences: expected zero rows.
SELECT f.schedule_id, f.scheduled_at, COUNT(*) AS fire_count
FROM fires f JOIN jobs j ON j.schedule_id = f.schedule_id
WHERE j.tenant_id = 'YOUR-TEST-TENANT'
GROUP BY f.schedule_id, f.scheduled_at
HAVING COUNT(*) > 1;

-- Routes: compare with ready-message counts in RabbitMQ management UI.
SELECT g.group_id, g.queue_name,
       COUNT(DISTINCT j.schedule_id) AS jobs,
       COUNT(DISTINCT e.id) AS executions,
       COUNT(DISTINCT o.id) FILTER (WHERE o.state = 'SENT') AS published_events
FROM execution_groups g
LEFT JOIN jobs j ON j.tenant_id = g.tenant_id AND j.group_id = g.group_id
LEFT JOIN executions e ON e.schedule_id = j.schedule_id
LEFT JOIN event_outbox o ON o.id = e.id
WHERE g.tenant_id = 'YOUR-TEST-TENANT'
GROUP BY g.group_id, g.queue_name
ORDER BY g.group_id;

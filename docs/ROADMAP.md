# Kalachakra Dispatch — Development Roadmap

Kalachakra continues to evolve as a UNIX Cron Styled, lightweight scheduling
and reliable dispatch platform, with job execution owned by tenants and their
executors. The aim is to extend its enterprise scheduling capabilities without
introducing unnecessary complexity or becoming a general-purpose workflow engine.

This is an indicative roadmap, not a release commitment. Priorities and scope may
change based on design assessments, practical requirements and feedback.

## Upcoming capabilities

| Capability | Priority | Status | Focus |
|---|---|---|---|
| Job dependency management | P1 | Under Design | Outcome-based job dependencies, occurrence matching, circular dependency detection and durable dependency waiting; no workflow orchestration. |
| Web-based management console | P2 | Planned | Tenant and job management, calendars, schedules, execution history, forecasts and operational visibility. |
| Deadline Alerts Implementation and Tracking | P2 | Planned | Tenant/job-owner-defined completion deadlines; detect and alert on overdue executions, including those not started or still running, and retain deadline history. |
| Extended performance and resilience testing | P3 | Planned | Deployment-driven capacity, sustained load and failure-recovery validation beyond the existing local benchmark. |
| Advanced operational metrics | — | Under Consideration | Assess additional metrics that offer meaningful operational value beyond existing logs, health and metrics endpoints. |

**Priority:** P1 = high, P2 = next, P3 = subsequent. Items under consideration
are not committed for implementation.

**Status:** Under Design = being assessed and designed; Planned = intended for
future development; Under Consideration = subject to further evaluation;
Delivered = implemented and available.

## Delivered capabilities

The following capabilities are available in the current release (v0.22.0).

| Capability | Status | Highlights |
|---|---|---|
| UNIX Cron Styled scheduling | Delivered | Five-field cron validation, next execution calculation, time zones and daylight saving handling. |
| Additional trigger types and job controls | Delivered | Cron, one-time, fixed-rate and fixed-delay triggers; one trigger per job, job-level pause/resume and ad-hoc triggering. |
| Database-backed scheduling | Delivered | Spring JDBC persistence, PostgreSQL and Oracle schema scripts, H2 for local development/testing. |
| Distributed scheduling | Delivered | Active-active schedule acquisition and transactional schedule advancement. |
| Reliable message-driven dispatch | Delivered | Transactional outbox, publisher leasing, RabbitMQ confirmation and tenant/execution-group routing. |
| Business calendars | Delivered | Versioned calendars, JSON/CSV/XLSX input, multi-calendar composition, holiday and business-day rules. |
| Execution policies | Delivered | Execution windows, overlap policies, misfire handling, controlled recovery and audit trail. |
| Scheduling forecasts | Delivered | Read-only future schedule forecasts for a job or tenant. |
| Execution tracking and audit | Delivered | Tenant-reported execution outcomes, retry attempt history and optional reference executor. |
| APIs and operational diagnostics | Delivered | REST APIs, Swagger UI, application logging, health and metrics endpoints. |
| Performance and resilience validation | Delivered | Local PostgreSQL/RabbitMQ tests for 10,000 simultaneous schedules, 100-group routing, broker outage recovery and competing scheduler acquisition. |

See [performance and functional testing](PERFORMANCE-TESTING.md) and
[verification results](../verification/RESULTS.md) for measured results,
test scope and remaining validation. Delivered capabilities do not imply that
every production deployment scenario has been certified.

[Back to Kalachakra Dispatch](../README.md)

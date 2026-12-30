# Enterprise use cases

Kalachakra is designed for independently owned recurring jobs. The platform
decides when to fire, reliably dispatches execution references, and records
outcomes; tenant infrastructure performs the business work. The examples
below are prospective integration patterns, not bundled business applications
or claims of enterprise production certification.

| Domain | Representative job | Relevant capability |
|---|---|---|
| Cyber hygiene | Schedule approved vulnerability scans, patch posture checks, certificate expiry checks and credential rotation | Tenant-owned execution, execution windows, traceable outcomes |
| Banking and payments | Dispatch settlement/reconciliation and end-of-day jobs | Business calendars, timezone, misfire policies |
| Regulatory reporting | Trigger evidence collection and scheduled report generation | Calendar composition, forecast, execution history |
| Data engineering | Dispatch independent imports, exports and refreshes | Cron, reliable outbox, tenant/group routing |
| Infrastructure | Trigger backup checks, housekeeping and inventory refresh | On-demand triggers, recoverable dispatch |
| Disaster recovery | Schedule authorized backup restoration checks and DR readiness tests | Controlled recovery, execution audit |
| Cloud operations | Inventory, scheduled cleanup and cost allocation exports | Tenant-specific executors, execution windows |
| Multi-tenant services | Run customer-specific operational jobs on separate executor groups | Per-tenant/group queues, independent executor scaling |

## Cyber hygiene — a practical example

A security operations team registers an approved daily posture-check job.
It uses its own tenant/group queue and runs a locally configured handler
within the authorized environment. The job is fired on schedule, the outbox
publisher confirms delivery, and the executor claims work through the Execution
API, runs its approved check, and reports the result. The execution ledger
tracks attempts and outcomes; detailed scan evidence remains in the tenant's
security tools. A broker outage delays dispatch rather than losing the committed
outbox intent. Missed schedule recovery follows the configured misfire policy.

The scheduler does not scan, remediate, rotate credentials or certify compliance
itself. Tenant teams must implement, authorize and secure those operations.
See [Cyber hygiene and deployment responsibilities](CYBER_HYGIENE.md).

## Where it fits

Suitable for independently scheduled workloads that can be triggered through a
message and claimed using an API. For dependent multi-step workflows, complex
DAGs or centralized remote command orchestration, use a suitable execution or
workflow platform alongside Kalachakra. Tenants remain responsible for their
business execution, retry decisions, idempotency, detailed results and SLAs.

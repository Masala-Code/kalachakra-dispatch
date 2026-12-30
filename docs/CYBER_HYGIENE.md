# Cyber hygiene by architecture

Cyber hygiene is both an architectural design principle and a workload use
case for Kalachakra. Separation of scheduling, dispatch and execution can
reduce centralized access to tenant credentials and privileged business code.
It does not establish a certified security boundary or make the system secure
by default.

![Security and trust boundaries](../assets/security-architecture.png)

| Design property | Intended benefit |
|---|---|
| Tenant-owned execution | Business code runs in its own environment; MQ executors use local access and HTTP dispatch is restricted to approved tenant endpoints. |
| Execution ID-only broker messages | Queue messages do not carry scripts, business payloads or database credentials. |
| Tenant/group routing | Supports segregation when appropriate broker ACLs and network restrictions are deployed. |
| Tenant bearer authentication and fenced claims | Scoped execution callbacks, claim ownership and recorded attempts. |
| No tenant executor database credentials | Access the execution ledger via the API instead of granting direct database access. |
| Event ingestion (source build) | Tenant-specific producer bearer tokens, unique event IDs and auditable receipt-to-fire linkage. |
| Direct HTTP dispatch (source build) | Tenant origin allowlists, scoped authentication references, no redirects and optional authenticated completion callbacks. Operators must restrict outbound network access. |
| Transactional outbox and execution history | Traceable dispatch intent, durable recovery and recorded execution outcomes. |
| Local command allowlists in the optional reference executor | Only locally registered commands are invoked; custom executors must enforce their own controls. |

## Production responsibilities

- Protect **management REST APIs** behind authenticated, authorized
  infrastructure; tenant bearer tokens authenticate execution callbacks,
  not management APIs. Restrict Swagger, OpenAPI and Actuator endpoints.
- Use HTTPS and AMQPS with trusted certificates, network segmentation, broker
  ACLs, dedicated least-privilege identities and protected secrets; choose queue
  permissions appropriate to each runtime role. Never use guest credentials remotely.
- For HTTP dispatch, configure narrow tenant-specific origins, protected authentication references, trusted TLS and approved network egress; do not expose arbitrary URL invocation to untrusted tenants. See [HTTP dispatch](HTTP-DISPATCH.md).
- Apply database least privilege, patching, backup procedures, controlled
  log access and monitoring. Avoid storing secrets in job payloads or enabling
  verbose framework wire/SQL logging. Payloads are stored in the database and
  returned to authorized executors, not intended as a secrets vault.
- Tenant executors must validate handler input, implement idempotent external
  effects and protect local credentials. At-least-once dispatch is not
  exactly-once execution; a lease cannot stop an already-running process.
- Keep security operations within authorized scopes. Compliance evidence,
  scan content, remediation approvals and SLAs remain tenant responsibilities.

The design supports good cyber hygiene but does not replace IAM, a secrets
manager, vulnerability management, endpoint security or independent security
assessment. See the [security policy](../SECURITY.md), [broker guide](BROKER.md),
[execution protocol](EXECUTION-API.md) and [verification results](../verification/RESULTS.md)
for the implemented behavior and known limits.

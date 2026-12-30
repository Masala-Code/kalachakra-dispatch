# Security policy

## Supported versions
The current development version is 0.22.0. This is a pre-1.0 project; no formal
security support SLA, certification or guarantee is provided.

## Reporting a vulnerability
Please report security issues privately to the repository owner through
GitHub private vulnerability reporting if enabled. If it is not enabled,
contact the owner privately through an established channel to arrange secure
disclosure. Do not post exploit details, operational secrets, or sensitive
tenant information in public issues or pull requests.

## Deployment security
The default server binds to loopback for local development. Before remote or
production exposure, enforce authenticated and authorized management endpoints
through deployment infrastructure, TLS for API and broker connections,
tenant-specific execution API secrets and RabbitMQ ACLs, and least-privilege
database credentials. Disable Swagger/OpenAPI and restrict Actuator unless
intentionally exposed behind authentication. The reference executor runs only
locally configured trusted handlers; do not register untrusted commands.

Keep external effects idempotent using the execution ID. Protect the database,
broker and logs and configure retention and monitoring. Framework DEBUG/wire
logging can expose additional information. See [operational behavior](docs/OPERATIONAL-BEHAVIOUR.md)
and [logging](docs/LOGGING.md). Review dependency vulnerabilities and perform
environment-specific security testing before production deployment.

## Direct HTTP dispatch (source builds)

Disabled by default. Configure explicit tenant origins and restrict outbound network access to approved services. Redirects are disabled; use scoped bearer references in external secret configuration, protect management APIs, and avoid secrets in URLs or payloads. Callback tokens and tenant bearer credentials must be protected independently. See [HTTP dispatch security](docs/HTTP-DISPATCH.md#retries-and-safety).

## Event ingress (source builds)

Event routes deny requests by default. Configure dedicated tenant event tokens of at least 32 characters, distinct from executor/outbound credentials, protect secrets outside source control and use trusted TLS. Restrict ingress to authorized producers and rate-limit at the gateway. A token permits event submission and receipt history within its tenant. See [event triggers](docs/EVENT-TRIGGERS.md).

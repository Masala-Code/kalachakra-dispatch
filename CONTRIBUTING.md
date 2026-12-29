# Contributing to Kalachakra Dispatch

Thank you for helping improve this focused scheduling and dispatch platform.

## Development
- Install JDK 21 and Maven 3.9 or newer.
- Clone the repository and create a branch from the latest `main`.
- Run `mvn clean verify` before and after making changes.
- For transport changes, use a disposable RabbitMQ broker and run the real
  broker tests and smoke tests described in [verification/RESULTS.md](verification/RESULTS.md).
- For persistence changes, test all affected database dialects; H2 compatibility
  mode alone does not establish Oracle or PostgreSQL support.

## Design principles
Keep scheduling separate from tenant execution, preserve one schedule per job,
and avoid unnecessary framework abstractions or workflow orchestration.
Preserve atomic scheduling/outbox transactions, execution fencing, queue routing,
and tenant isolation. Never treat at-least-once messaging as exactly-once effects.

## Pull requests
Use a focused change with tests, reproducible steps and clear documentation.
Describe API, schema, queue topology, and backward-compatibility implications
where applicable. Do not include secrets, operational logs, generated JARs,
database files or personal data. Contributions are offered under the
[Apache License 2.0](LICENSE). Report security concerns privately as described
in [SECURITY.md](SECURITY.md).

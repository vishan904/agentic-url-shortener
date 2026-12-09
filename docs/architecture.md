# Architecture

```mermaid
flowchart LR
  UI[React dashboard] --> API[Spring MVC orchestration API]
  UI --> URL[Spring MVC URL API]
  API --> ED[(Engineering database)]
  URL --> UD[(URL database)]
  API --> W[Versioned isolated checkouts]
  API --> CLI[Read-only Codex with selected stdin]
  W --> Q[Build request and evidence directory]
  Q --> C[Offline Docker worker]
  C --> DB[(Disposable PostgreSQL per build)]
```

```mermaid
flowchart TD
  A[Analyze] --> C{Clarification required}
  C -->|Ambiguous| H[Human clarification]
  C -->|Defined| N[Normalize]
  H --> N
  N --> P[Plan]
  P --> AR[Architecture]
  P --> IM[Impact]
  AR --> PR[Propose]
  IM --> PR
  PR --> HA[Review patch]
  HA --> AP[Apply]
  AP --> T[Test]
  AP --> S[Security validation]
  AP --> D[Documentation]
  T --> R[Release evidence]
  S --> R
  D --> R
  R --> HR[Review release]
  HR --> F[Engineering summary]
```

PostgreSQL stores workflows, task versions and states, explicit dependency edges, immutable artifacts, decisions, and audit events. A scheduler claims ready tasks with row locks and executes up to four on virtual threads. Dependency joins require all upstream nodes to be done. Independent steps carry their own timestamps. An advisory lock allows one scheduler per engineering database. External operations and user decisions run outside the claim transaction.

A workflow starts active. Tasks move from pending to running, then to done, waiting, or failed. A transient failure returns to pending with backoff. The workflow completes after the final summary. Failure, rejection, or cancellation requests restoration before a terminal state. Failed restoration leaves the workflow in intervention. Restart resets interrupted task claims. Immutable candidate directories isolate build and apply attempts.

The review hash covers the complete artifact text, including the baseline digest and proposed diff or release evidence. The authenticated reviewer must have a different subject from the submitter. A requirement revision invalidates its descendants. An architecture or impact revision retains the unaffected sibling and increments downstream task versions. Old artifact and decision rows remain readable. Each apply reconstructs the candidate from the preserved baseline, so superseded work never becomes the basis for a replacement patch.

The worker receives candidate source and a POM, runs Maven offline as a dedicated non-root UID, and starts a disposable PostgreSQL cluster for the test run. Compose assigns a private root-only queue mount, no network, a read-only image, and CPU, PID, memory and scratch limits. The worker stores Maven output, JUnit XML, and the JAR digest with the build result. The target Git policy rejects traversal, binary patches, symlinks, submodules and generated build configuration. The deterministic greenfield fixture is the fixed, trusted exception for baseline build files.

The local JWT mode shares a signing secret between applications. A production setup needs a separately managed issuer and audience validation, TLS, managed secrets, role mapping, stronger per-job containment, and restricted artifact retention. A future AWS layout can use ECS services behind an ALB, RDS PostgreSQL with separate database roles, S3-backed artifact exchange, and disposable isolated build tasks.

The metrics endpoint calculates counts from persisted rows. Success rate divides completed workflows by terminal workflows including failed, rejected, cancelled and intervention outcomes. Mean terminal latency uses creation to completion timestamps. Mean recovery measures restore request to verified restoration and remains null until observed. Individual task duration comes from start and end timestamps. The shortener uses PostgreSQL uniqueness and a single atomic count/timestamp update.

# Agentic engineering workspace

The prototype takes an engineering requirement through planning, isolated change proposal and application, PostgreSQL-backed validation, and human release review. The URL shortener is the target application.

**Assessment handoff.** The shortener passed its PostgreSQL suite, including the 64-request concurrency case. Both APIs started and the dashboard built. The isolated worker retest and the three human-approved releases remain open. See the [verified results and limitations](docs/engineering-summary.md) and [assessment traceability](docs/requirement-traceability.md).

Two Java 21 and Spring Boot 4.2.0 services run independently. The orchestration service persists its dependency graph, decisions and evidence in PostgreSQL. A React 19 dashboard consumes authenticated REST APIs. An offline Docker worker runs candidate builds and writes Maven, JUnit and artifact evidence. See [architecture](docs/architecture.md), [scenarios](docs/scenarios.md), and the [interview demo guide](docs/demo-guide.md).

## Start on Windows

Use PowerShell 7, Temurin 21, Docker Desktop, Node 24, Python 3, and Git. Start Docker Desktop, then run:

~~~powershell
.\demo\bootstrap.ps1
.\phase2-env.ps1
docker compose up -d --build
~~~

| Service | URL |
|---|---|
| Dashboard | http://localhost:5173 |
| Orchestrator Swagger | http://localhost:8081/swagger-ui/index.html |
| Shortener Swagger | http://localhost:8080/swagger-ui/index.html |
| Health | http://localhost:8081/actuator/health and http://localhost:8080/actuator/health |

Bootstrap writes local random credentials to ignored .env and provisions separate engineering and integration databases on the Compose PostgreSQL instance. Keep the local demo signing key private. The local PostgreSQL bootstrap role remains privileged. The application listeners are loopback-published.

Generate short-lived demo tokens with distinct subjects. Paste only the token into the dashboard's Connect form:

~~~powershell
python demo/token.py ENGINEER demo-engineer
python demo/token.py REVIEWER demo-reviewer
python demo/token.py ADMIN demo-admin
~~~

The orchestrator and shortener accept an OIDC issuer through OIDC_ISSUER when starting the host apps. Production issuer validation and role mapping require environment-specific testing. Tokens are kept in dashboard memory. For demonstrations created by the agent, the original submitter is demo-submitter. Use that subject to revise or clarify, and a distinct reviewer subject for approvals.

## Build and run from source

~~~powershell
.\demo\bootstrap.ps1
.\phase2-env.ps1
.\mvnw.cmd clean verify
docker compose up -d --build worker
# Run the following in separate sessions after loading phase2-env.ps1 in each.
java -jar orchestrator/target/orchestrator-0.1.0.jar
java -jar url-shortener/target/url-shortener-0.1.0.jar
# In frontend/
npm ci
npm run build
npm run dev
~~~

Run either the Compose backends or host backends for the same ports and engineering database. If Java or npm encounters an enterprise certificate chain, use the trusted Windows root store for that session with JAVA_TOOL_OPTIONS set to '-Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NONE' or NODE_USE_SYSTEM_CA set to '1'. Docker builds have their own trust configuration.

## Execution modes

Deterministic mode reads the preserved source, validates a reproducible patch, waits for human review, applies it, and invokes the offline worker. The ambiguous fixture implements the agreed 64-request total-count test. Other clarifications need a matching live or deterministic proposal.

For live Codex, run the orchestrator on the authenticated Windows host. Set ENGINEERING_AI_ENABLED=true and CODEX_EXECUTABLE to the native Codex executable's absolute path, then restart the API. The adapter uses read-only, ephemeral Codex exec with explicit target content on stdin. Use non-sensitive, approved demonstration requirements and sources. The Compose configuration uses deterministic execution by default. A failed live proposal may fall back to the fixture and records that decision in audit history.

## APIs

Use Authorization: Bearer <token> for protected endpoints. The [Postman collection](demo/postman.json) contains sample requests. For the shortener, POST /api/urls accepts destination, optional alias, and optional UTC expiresAt. GET /{code} is public. GET /api/urls/{code}/analytics returns counts and link timestamps.

Submit a scenario to POST /api/workflows. Retrieve its graph, audit, artifacts and summary under /api/workflows/{id}. Only a distinct reviewer subject can submit an exact-version approval. See the scenario guide for the manual decisions required during a demonstration.

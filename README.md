# URL shortener greenfield baseline

This Spring Boot application creates short links, redirects clients, and exposes redirect counts. PostgreSQL enforces code uniqueness and increments the count in a single SQL update. The service accepts HTTP and HTTPS URLs with a host and rejects embedded credentials. It never fetches the destination.

## Run locally on Windows

Install JDK 21 and start Docker Desktop in Linux container mode. From the project directory in PowerShell, run:

```powershell
if (!(Test-Path .env)) {
    "POSTGRES_PASSWORD=$([guid]::NewGuid().ToString('N'))" | Set-Content .env
}
.\phase2-env.ps1
docker compose up -d --wait
.\mvnw.cmd clean verify
java -jar target/url-shortener-0.1.0.jar
```

`phase2-env.ps1` selects JDK 21 from `~/.jdks` and loads the local database credentials into the current process. Pass `-JdkHome C:\path\to\jdk-21` for a different location. Compose provides the application database `shortener` and the integration-test database `shortener_test` at `127.0.0.1:55432`. Both receive the Flyway migration independently. Set `SHORTENER_DB_URL` or `SHORTENER_BASE_URL` to override the application defaults. Keep this Phase 2 service on loopback for local use.

If Maven reports a certificate trust error on a Windows network whose root certificate is installed in Windows, run `$env:JAVA_TOOL_OPTIONS = '-Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NONE'` in the current PowerShell session before retrying.

## API

| Request | Success response |
|---|---|
| `POST /api/urls` with JSON body `{"destination":"https://example.com/path"}` | `201 Created`, a `Location` header, and JSON containing `code` and `shortUrl` |
| `GET /{code}` | `302 Found` with the destination in `Location` |
| `GET /api/urls/{code}/analytics` | `200 OK` with `code` and `redirectCount` |

Invalid destinations return `400`. Missing links return `404`. Five consecutive code collisions return `503`. Swagger UI is available at `/swagger-ui/index.html` and the OpenAPI document at `/v3/api-docs`.

## Demo snapshots

The local Git tree tags `phase2-seed` and `phase2-greenfield` preserve a minimal Spring Boot starter and this baseline. Export either with `git archive --format=zip -o snapshot.zip <tag>`. The later deterministic adapter can use `git diff --binary phase2-seed phase2-greenfield` as a reproducible patch. The brownfield scenario starts from `phase2-greenfield`.

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
Push-Location -LiteralPath $project
try {
    if (!(Test-Path .env)) { New-Item .env -ItemType File | Out-Null }
    foreach ($name in @('POSTGRES_PASSWORD','ORCHESTRATOR_DB_PASSWORD','DEMO_JWT_SECRET')) {
        $line = Get-Content .env | Where-Object { $_.StartsWith("$name=") } | Select-Object -First 1
        if (!$line) {
            $value = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
            Add-Content -LiteralPath .env -Value "$name=$value"
        } else {
            $value = $line.Substring($name.Length + 1)
        }
        [Environment]::SetEnvironmentVariable($name, $value, 'Process')
    }
    if ($env:ORCHESTRATOR_DB_PASSWORD -notmatch '^[a-f0-9]{64}$') {
        throw 'Use a generated hexadecimal ORCHESTRATOR_DB_PASSWORD for this local bootstrap.'
    }
    docker compose up -d --wait postgres
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $admin = if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { 'shortener' }
    @"
SELECT 'CREATE ROLE engineering LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='engineering') \gexec
ALTER ROLE engineering PASSWORD '$env:ORCHESTRATOR_DB_PASSWORD';
SELECT 'CREATE DATABASE engineering OWNER engineering' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname='engineering') \gexec
SELECT 'CREATE DATABASE engineering_test OWNER engineering' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname='engineering_test') \gexec
REVOKE CONNECT ON DATABASE engineering FROM PUBLIC;
REVOKE CONNECT ON DATABASE engineering_test FROM PUBLIC;
"@ | docker compose exec -T postgres psql -qX -U $admin -d postgres -v ON_ERROR_STOP=1
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
    Pop-Location
}

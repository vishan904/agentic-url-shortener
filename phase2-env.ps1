param([string]$JdkHome)

if (!$JdkHome) {
    $JdkHome = Get-ChildItem -LiteralPath (Join-Path $HOME '.jdks') -Directory -Filter 'jdk-21*' |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin/javac.exe') } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}
if (!$JdkHome -or !(Test-Path -LiteralPath (Join-Path $JdkHome 'bin/javac.exe'))) {
    throw 'Set -JdkHome to the extracted JDK 21 directory.'
}
$release = Get-Content -LiteralPath (Join-Path $JdkHome 'release') -Raw
if ($release -notmatch '(?m)^JAVA_VERSION="21(?:[."])') {
    throw 'The selected JDK must be Java 21.'
}
$env:JAVA_HOME = $JdkHome
$env:PATH = "$(Join-Path $JdkHome 'bin');$env:PATH"

$envFile = Join-Path $PSScriptRoot '.env'
if (Test-Path -LiteralPath $envFile) {
    foreach ($line in Get-Content -LiteralPath $envFile) {
        if ($line -match '^(POSTGRES_PASSWORD|POSTGRES_USER|ORCHESTRATOR_DB_PASSWORD|DEMO_JWT_SECRET)=(.+)$') {
            [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
        }
    }
}

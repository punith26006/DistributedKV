[CmdletBinding()]
param(
    [string]$Project = "distributed-kv-test-$([Guid]::NewGuid().ToString('N').Substring(0, 8))",
    [int]$Port = 17411,
    [int]$MetricsPort = 17413,
    [int]$PrometheusPort = 19090,
    [int]$GrafanaPort = 13000,
    [switch]$Monitoring,
    [switch]$Keep,
    [string]$TlsDirectory,
    [string]$Jar = (Join-Path (Split-Path $PSScriptRoot) 'target/distributed-kv-0.1.0.jar')
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repo = Split-Path $PSScriptRoot
$env:KV_PUBLISH_PORT = "$Port"
$env:KV_METRICS_PUBLISH_PORT = "$MetricsPort"
$env:PROMETHEUS_PORT = "$PrometheusPort"
$env:GRAFANA_PORT = "$GrafanaPort"
if (-not $env:KV_PEER_TOKEN) { $env:KV_PEER_TOKEN = [Guid]::NewGuid().ToString('N') }
$compose = @('compose', '--project-name', $Project, '-f', (Join-Path $repo 'infra/docker/compose.yaml'))
if ($Monitoring) { $compose += @('--profile', 'monitoring') }
$jar = (Resolve-Path -LiteralPath $Jar).Path
$previousTlsDirectory = $env:KV_TLS_DIR
$previousClientTls = $env:KV_CLIENT_TLS
$previousClientCa = $env:KV_CLIENT_TLS_CA_FILE

function Invoke-Compose {
    docker @compose @args
    if ($LASTEXITCODE -ne 0) { throw "Compose command failed: $($args[0])" }
}

function Invoke-Kv([string]$Expected, [string[]]$Command) {
    $result = java -jar $jar client 127.0.0.1 $Port @Command
    $observed = $result | Where-Object { $_ -like "status=$Expected *" }
    if (-not $observed) { throw "Expected $Expected for $($Command[0]); got $($result -join ' ')" }
    $observed
}

function Wait-Until([string]$Label, [scriptblock]$Condition) {
    for ($attempt = 0; $attempt -lt 70; $attempt++) {
        try { if (& $Condition) { return } } catch { }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out waiting for $Label"
}

function Test-Endpoint([string]$Path, [int]$Status) {
    $response = Invoke-WebRequest -Uri "http://127.0.0.1:$MetricsPort/$Path" -SkipHttpErrorCheck -TimeoutSec 2
    $response.StatusCode -eq $Status
}

function Read-Prometheus([string]$Expression) {
    $query = [uri]::EscapeDataString($Expression)
    $body = Invoke-RestMethod -Uri "http://127.0.0.1:$PrometheusPort/api/v1/query?query=$query" -TimeoutSec 3
    if ($body.status -ne 'success') { throw "Prometheus query failed: $Expression" }
    $body.data
}

function Read-WriteMetric([string]$Expression) {
    $body = Read-Prometheus $Expression
    if ($body.result.Count -ne 1) { return -1 }
    [double]$body.result[0].value[1]
}

try {
    if ($TlsDirectory) {
        $env:KV_TLS_DIR = (Resolve-Path -LiteralPath $TlsDirectory).Path
        $env:KV_CLIENT_TLS = 'required'
        $env:KV_CLIENT_TLS_CA_FILE = Join-Path $env:KV_TLS_DIR 'ca.pem'
        $compose += @('-f', (Join-Path $repo 'infra/docker/compose.tls.yaml'))
    }
    Invoke-Compose config --quiet
    Invoke-Compose up -d --no-build --wait --wait-timeout 100
    Wait-Until 'leader readiness' { Test-Endpoint ready 200 }
    $runKey = "fault-$([Guid]::NewGuid().ToString('N'))"
    $requestId = [Guid]::NewGuid().ToString()
    $original = Invoke-Kv OK @('SET', $runKey, 'durable', '0', $requestId)
    Invoke-Compose stop distributed-kv-1
    Invoke-Kv OK @('SET', "$runKey-secondary", 'quorum')
    Invoke-Compose stop distributed-kv-2
    Wait-Until 'quorum loss' { Test-Endpoint ready 503 }
    if (-not (Test-Endpoint live 200)) { throw 'Leader must remain live without quorum' }
    $pendingId = [Guid]::NewGuid().ToString()
    Invoke-Kv UNKNOWN @('SET', "$runKey-pending", 'pending', '0', $pendingId)
    Invoke-Kv MISSING @('GET', "$runKey-pending")
    Invoke-Kv OK @('GET', $runKey)
    Invoke-Compose start distributed-kv-1
    Wait-Until 'recovered quorum' { Test-Endpoint ready 200 }
    Wait-Until 'original pending operation' {
        (Invoke-Kv OK @('SET', "$runKey-pending", 'pending', '0', $pendingId)) -like 'status=OK*'
    }
    Invoke-Compose start distributed-kv-2
    Invoke-Compose up -d --no-deps --no-build --force-recreate distributed-kv-0
    Wait-Until 'recreated leader readiness' { Test-Endpoint ready 200 }
    Invoke-Kv OK @('GET', $runKey)
    Invoke-Kv OK @('GET', "$runKey-secondary")
    Invoke-Kv OK @('GET', "$runKey-pending")
    if ((Invoke-Kv OK @('SET', $runKey, 'durable', '0', $requestId)) -ne $original) {
        throw 'Retry committed index changed after recreation'
    }
    'COMPOSE PASS: independent WAL volumes, one-follower majority, quorum loss, recovery, leader recreation and retry.'
    if ($Monitoring) {
        Wait-Until 'three Prometheus targets' {
            $targets = Invoke-RestMethod -Uri "http://127.0.0.1:$PrometheusPort/api/v1/targets" -TimeoutSec 3
            @($targets.data.activeTargets | Where-Object { $_.health -eq 'up' }).Count -eq 3
        }
        # Wait for a leader sample collected after its recreation, using the scraper's clock.
        $fence = (Read-Prometheus 'time()').result[1]
        $metric = 'kv_requests_total{instance="distributed-kv-0:7413",op="set",code="ok"}'
        $freshWriteMetric = "$metric and (timestamp($metric) > $fence)"
        Wait-Until 'post-recreation leader write counter' { (Read-WriteMetric $freshWriteMetric) -ge 0 }
        $baseline = Read-WriteMetric $freshWriteMetric
        Invoke-Kv OK @('SET', "$runKey-observed", 'metric')
        Wait-Until 'write metric advances' { (Read-WriteMetric $freshWriteMetric) -gt $baseline }
        Wait-Until 'six provisioned Grafana dashboards' {
            $dashboards = Invoke-RestMethod -Uri "http://127.0.0.1:$GrafanaPort/api/search?type=dash-db" -TimeoutSec 3
            @($dashboards | Where-Object { $_.uid -like 'kv-*' }).Count -eq 6
        }
        "MONITORING PASS: three live targets, post-recreation leader write count $baseline -> $(Read-WriteMetric $freshWriteMetric), six dashboards."
    }
} finally {
    try { if (-not $Keep) { Invoke-Compose down } }
    finally {
        $env:KV_TLS_DIR = $previousTlsDirectory
        $env:KV_CLIENT_TLS = $previousClientTls
        $env:KV_CLIENT_TLS_CA_FILE = $previousClientCa
    }
}

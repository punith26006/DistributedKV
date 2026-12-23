[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('cache', 'durable', 'majority', 'kubernetes')][string]$Mode,
    [Parameter(Mandatory)][string]$Output,
    [int]$Port = 17411,
    [int]$MetricsPort = 17413,
    [int[]]$Clients = @(1, 8, 32, 64),
    [int[]]$ReadPercent = @(95, 80, 20),
    [int]$Repetitions = 3,
    [int]$WarmMs = 600,
    [int]$SampleMs = 1200,
    [int]$Keys = 256,
    [int]$ValueBytes = 256,
    [long]$Seed = 20261223
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$root = Split-Path $PSScriptRoot
$jar = Join-Path $root 'target/distributed-kv-0.1.0.jar'
$outputFile = [System.IO.Path]::GetFullPath($Output)
$outputDir = Split-Path $outputFile
New-Item -ItemType Directory -Force $outputDir | Out-Null
if (Test-Path $outputFile) { throw 'Choose a new output file to keep previous raw results intact' }
$header = 'mode,repeat,clients,read_percent,warm_ms,sample_ms,keys,value_bytes,seed,seconds,ok,errors,timeouts,ok_per_second,p50_us,p95_us,p99_us,server_heap_used_bytes,server_cpu_seconds_delta,server_wal_bytes'
Set-Content -LiteralPath $outputFile -Encoding utf8NoBOM -Value $header
$process = $null

function Read-Stats {
    $response = Invoke-WebRequest -Uri "http://127.0.0.1:$MetricsPort/metrics" -TimeoutSec 3
    $result = @{}
    foreach ($line in ($response.Content -split '\r?\n')) {
        if ($line -match '^kv_(jvm_heap_used_bytes|process_cpu_seconds_total|wal_bytes) ([0-9.Ee+-]+)$') {
            $result[$Matches[1]] = [double]::Parse($Matches[2], [Globalization.CultureInfo]::InvariantCulture)
        }
    }
    $result
}

try {
    if ($Mode -in @('cache', 'durable')) {
        $sandbox = Join-Path $root ".local/benchmark-$([Guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Force $sandbox | Out-Null
        $start = [Diagnostics.ProcessStartInfo]::new('java')
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $settings = @{
            KV_MODE = $Mode; KV_BIND = '127.0.0.1'; KV_CLIENT_PORT = "$Port"; KV_HTTP_PORT = "$MetricsPort"
            KV_WAL = (Join-Path $sandbox 'node.wal'); KV_WAL_MIB = '512'; KV_WAL_ENTRIES = '600000'
            KV_MAX_CONNECTIONS = '128'; KV_CLIENT_WORKERS = '12'; KV_EVICTION = $(if ($Mode -eq 'cache') {'LRU'} else {'KEEP'})
        }
        foreach ($entry in $settings.GetEnumerator()) { $start.Environment[$entry.Key] = $entry.Value }
        foreach ($item in @('-Xms32m', '-Xmx192m', '-jar', $jar, 'server')) { $start.ArgumentList.Add($item) }
        $process = [Diagnostics.Process]::Start($start)
    }
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        try {
            $ready = (Invoke-WebRequest -Uri "http://127.0.0.1:$MetricsPort/ready" -TimeoutSec 2).StatusCode -eq 200
            if ($ready) { break }
        } catch { Start-Sleep -Milliseconds 250 }
    }
    if (-not $ready -or ($process -and $process.HasExited)) { throw 'Benchmark target did not become ready' }
    $reuse = @()
    for ($repeat = 1; $repeat -le $Repetitions; $repeat++) {
        foreach ($count in $Clients) {
            foreach ($mix in $ReadPercent) {
                $before = Read-Stats
                $row = java -Xms32m -Xmx192m -cp $jar com.distributedkv.client.Benchmark 127.0.0.1 $Port $count $mix $WarmMs $SampleMs $Keys $ValueBytes $Seed @reuse
                if ($LASTEXITCODE -ne 0 -or (-not $row)) { throw "$Mode benchmark failed for $count clients and $mix percent reads" }
                $after = Read-Stats
                $cpu = if ($before.ContainsKey('process_cpu_seconds_total') -and $after.ContainsKey('process_cpu_seconds_total')) {
                    ($after['process_cpu_seconds_total'] - $before['process_cpu_seconds_total']).ToString('F6', [Globalization.CultureInfo]::InvariantCulture)
                } else { '' }
                $line = "$Mode,$repeat,$row,$($after['jvm_heap_used_bytes']),$cpu,$($after['wal_bytes'])"
                Add-Content -LiteralPath $outputFile -Encoding utf8NoBOM -Value $line
                $reuse = @('reuse')
                $line
            }
        }
    }
} finally {
    if ($process -and -not $process.HasExited) {
        $process.Kill()
        $process.WaitForExit()
    }
    if ($process) { $process.Dispose() }
}

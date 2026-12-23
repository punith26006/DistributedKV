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
    [long]$Seed = 20261223,
    [ValidateRange(1, 32)][int]$Workers = 12,
    [ValidateRange(1, 256)][int]$Queue = 64
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$root = Split-Path $PSScriptRoot
$jar = Join-Path $root 'target/distributed-kv-0.1.0.jar'
$outputFile = [System.IO.Path]::GetFullPath($Output)
$outputDir = Split-Path $outputFile
New-Item -ItemType Directory -Force $outputDir | Out-Null
if (Test-Path $outputFile) { throw 'Choose a new output file to keep previous raw results intact' }
$counters = [ordered]@{
    worker_rejections_total = 'client_worker_rejections_delta'
    mutation_lock_attempts_total = 'mutation_lock_attempts_delta'
    mutation_lock_wait_seconds_total = 'mutation_lock_wait_seconds_delta'
    mutation_lock_timeouts_total = 'mutation_lock_timeouts_delta'
    wal_syncs_total = 'wal_syncs_delta'
    wal_sync_seconds_total = 'wal_sync_seconds_delta'
    replication_rpcs_total = 'replication_rpcs_delta'
    replication_rpc_seconds_total = 'replication_rpc_seconds_delta'
    client_worker_dequeues_total = 'worker_dequeues_delta'
    client_worker_queue_wait_seconds_total = 'worker_queue_wait_seconds_delta'
    client_worker_busy_seconds_total = 'worker_busy_seconds_delta'
    client_partial_socket_writes_total = 'partial_socket_writes_delta'
    jvm_gc_collections_total = 'gc_collections_delta'
    jvm_gc_collection_seconds_total = 'gc_collection_seconds_delta'
}
$header = 'mode,repeat,clients,read_percent,warm_ms,sample_ms,keys,value_bytes,seed,seconds,ok,errors,timeouts,ok_per_second,p50_us,p95_us,p99_us,server_heap_used_bytes,server_cpu_seconds_delta,server_wal_bytes,' + ($counters.Values -join ',') + ',worker_limit,worker_queue_limit,peak_workers,peak_queue,peak_heap_bytes,metrics_window_seconds'
Set-Content -LiteralPath $outputFile -Encoding utf8NoBOM -Value $header
$process = $null

function Read-Stats {
    $response = Invoke-WebRequest -Uri "http://127.0.0.1:$MetricsPort/metrics" -TimeoutSec 3
    $result = @{}
    foreach ($line in ($response.Content -split '\r?\n')) {
        if ($line -match '^kv_([a-z_]+)(?:\{listener="client"\})? ([0-9.Ee+-]+)$' -and
            ($Matches[1] -in @('jvm_heap_used_bytes','wal_bytes','process_cpu_seconds_total',
                'active_requests','worker_queued_requests','client_worker_limit','client_worker_queue_limit') -or
                $counters.Contains($Matches[1]))) {
            $result[$Matches[1]] = [double]::Parse($Matches[2], [Globalization.CultureInfo]::InvariantCulture)
        }
    }
    $result
}

function Counter-Delta($Before, $After, [string]$Metric) {
    if ($Before.ContainsKey($Metric) -and $After.ContainsKey($Metric) -and $After[$Metric] -ge $Before[$Metric]) {
        return ($After[$Metric] - $Before[$Metric]).ToString('F6', [Globalization.CultureInfo]::InvariantCulture)
    }
    return ''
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
            KV_MAX_CONNECTIONS = '128'; KV_CLIENT_WORKERS = "$Workers"; KV_CLIENT_QUEUE = "$Queue"
            KV_EVICTION = $(if ($Mode -eq 'cache') {'LRU'} else {'KEEP'})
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
                $window = [Diagnostics.Stopwatch]::StartNew()
                $load = [Diagnostics.ProcessStartInfo]::new('java')
                $load.UseShellExecute = $false
                $load.CreateNoWindow = $true
                $load.RedirectStandardOutput = $true
                foreach ($argument in (@('-Xms32m', '-Xmx192m', '-cp', $jar, 'com.distributedkv.client.Benchmark',
                            '127.0.0.1', $Port, $count, $mix, $WarmMs, $SampleMs, $Keys, $ValueBytes, $Seed) + $reuse)) {
                    $load.ArgumentList.Add($argument)
                }
                $peakWorkers = $before['active_requests']
                $peakQueue = $before['worker_queued_requests']
                $peakHeap = $before['jvm_heap_used_bytes']
                $client = [Diagnostics.Process]::Start($load)
                try {
                    $stdout = $client.StandardOutput.ReadToEndAsync()
                    while (-not $client.WaitForExit(125)) {
                        $sample = Read-Stats
                        if ($sample.ContainsKey('active_requests')) { $peakWorkers = [Math]::Max($peakWorkers, $sample['active_requests']) }
                        if ($sample.ContainsKey('worker_queued_requests')) { $peakQueue = [Math]::Max($peakQueue, $sample['worker_queued_requests']) }
                        $peakHeap = [Math]::Max($peakHeap, $sample['jvm_heap_used_bytes'])
                    }
                    $row = $stdout.GetAwaiter().GetResult().Trim()
                    if ($client.ExitCode -ne 0 -or (-not $row)) { throw "$Mode benchmark failed for $count clients and $mix percent reads" }
                } finally {
                    if (-not $client.HasExited) { $client.Kill(); $client.WaitForExit() }
                    $client.Dispose()
                }
                $after = Read-Stats
                $elapsed = $window.Elapsed.TotalSeconds.ToString('F6', [Globalization.CultureInfo]::InvariantCulture)
                $cpu = Counter-Delta $before $after 'process_cpu_seconds_total'
                $deltas = foreach ($metric in $counters.Keys) { Counter-Delta $before $after $metric }
                $line = "$Mode,$repeat,$row,$($after['jvm_heap_used_bytes']),$cpu,$($after['wal_bytes']),$($deltas -join ','),$($after['client_worker_limit']),$($after['client_worker_queue_limit']),$peakWorkers,$peakQueue,$peakHeap,$elapsed"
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

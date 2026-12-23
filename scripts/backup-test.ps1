[CmdletBinding()]
param([string]$Jar = (Join-Path (Split-Path $PSScriptRoot) 'target/distributed-kv-0.1.0.jar'))

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$root = Split-Path $PSScriptRoot
$testDir = Join-Path $root ".local/backup-test-$([Guid]::NewGuid().ToString('N'))"
New-Item -ItemType Directory -Path $testDir -Force | Out-Null
$original = Join-Path $testDir 'original.wal'
$backup = Join-Path $testDir 'backup.wal'
$restored = Join-Path $testDir 'restored.wal'
$id = [Guid]::NewGuid().ToString()

function Test-Node([string]$Wal, [scriptblock]$Check) {
    $start = [Diagnostics.ProcessStartInfo]::new('java')
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.Environment['KV_MODE'] = 'durable'
    $start.Environment['KV_BIND'] = '127.0.0.1'
    $start.Environment['KV_WAL'] = $Wal
    $start.Environment['KV_CLIENT_PORT'] = '0'
    $start.Environment['KV_HTTP_PORT'] = '0'
    foreach ($item in @('-jar', $Jar, 'server')) { $start.ArgumentList.Add($item) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $startup = $process.StandardOutput.ReadLineAsync()
        if (-not $startup.Wait(15000) -or $startup.Result -notmatch '^role=STANDALONE tcp=(\d+) http=(\d+)$') {
            throw 'Isolated test node failed to start'
        }
        & $Check ([int]$Matches[1]) ([int]$Matches[2])
    } finally {
        if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit() }
        $process.Dispose()
    }
}

function Invoke-Client([int]$Port, [string[]]$Command, [string]$Expected) {
    $result = java -jar $Jar client 127.0.0.1 $Port @Command
    if ($LASTEXITCODE -ne 0 -or $Expected -notin $result) { throw 'Unexpected backup test client result' }
}

function Read-State([int]$Port) {
    (Invoke-RestMethod "http://127.0.0.1:$Port/local/state" -TimeoutSec 4).Trim()
}

function Assert-Rejected([scriptblock]$Attempt, [string]$Message) {
    try { & $Attempt }
    catch {
        if ($_.Exception.Message -like "*$Message*") { return }
        throw
    }
    throw "Expected rejection for $Message"
}

$before = Test-Node $original {
    param($port, $http)
    Invoke-Client $port @('SET', 'backup-test', 'committed-value', '0', $id) 'status=OK index=1'
    Read-State $http
}
Assert-Rejected { & "$PSScriptRoot/backup.ps1" -SourceWal $original -BackupFile $backup -CommittedIndex 2 -Quiesced -Jar $Jar } 'does not match'
if ((Test-Path $backup) -or (Test-Path "$backup.json")) { throw 'Failed backup was published' }
& "$PSScriptRoot/backup.ps1" -SourceWal $original -BackupFile $backup -CommittedIndex 1 -Quiesced -Jar $Jar
& "$PSScriptRoot/restore.ps1" -BackupFile $backup -NewWal $restored -Jar $Jar
$after = Test-Node $restored {
    param($port, $http)
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('committed-value'))
    Invoke-Client $port @('GET', 'backup-test') "value_b64=$encoded"
    Invoke-Client $port @('SET', 'backup-test', 'committed-value', '0', $id) 'status=OK index=1'
    Read-State $http
}
if ($before -cne $after -or $after -notmatch '^committed=1 applied=1 last=1 sha256=[0-9a-f]{64}$') {
    throw 'Restored committed state or indexes differ'
}
Assert-Rejected { & "$PSScriptRoot/restore.ps1" -BackupFile $backup -NewWal $restored -Jar $Jar } 'new WAL path'

$legacy = Join-Path $testDir 'legacy.wal'
$legacyRestore = Join-Path $testDir 'legacy-restored.wal'
Copy-Item -LiteralPath $backup -Destination $legacy
$manifest = Get-Content -Raw -LiteralPath "$backup.json" | ConvertFrom-Json
@{ format = 1; committedIndex = $manifest.committedIndex; sha256 = $manifest.sha256; bytes = $manifest.bytes } |
    ConvertTo-Json | Set-Content -LiteralPath "$legacy.json"
& "$PSScriptRoot/restore.ps1" -BackupFile $legacy -NewWal $legacyRestore -Jar $Jar
if ((Get-FileHash -LiteralPath $legacyRestore).Hash -ne $manifest.sha256) { throw 'Legacy restore bytes changed' }

$wrongOwner = Join-Path $testDir 'wrong-owner.wal'
$rejected = Join-Path $testDir 'rejected.wal'
Copy-Item -LiteralPath $backup -Destination $wrongOwner
$manifest.ownerBase64 = 'eA=='
$manifest | ConvertTo-Json | Set-Content -LiteralPath "$wrongOwner.json"
Assert-Rejected { & "$PSScriptRoot/restore.ps1" -BackupFile $wrongOwner -NewWal $rejected -Jar $Jar } 'identity does not match'

$invalid = Join-Path $testDir 'corrupt.wal'
$bytes = [IO.File]::ReadAllBytes($backup)
$bytes[$bytes.Length - 1] = $bytes[$bytes.Length - 1] -bxor 1
[IO.File]::WriteAllBytes($invalid, $bytes)
Copy-Item -LiteralPath "$backup.json" -Destination "$invalid.json"
Assert-Rejected { & "$PSScriptRoot/restore.ps1" -BackupFile $invalid -NewWal $rejected -Jar $Jar } 'checksum or size mismatch'
$manifest = Get-Content -Raw -LiteralPath "$invalid.json" | ConvertFrom-Json
$manifest.sha256 = (Get-FileHash -LiteralPath $invalid -Algorithm SHA256).Hash
$manifest | ConvertTo-Json | Set-Content -LiteralPath "$invalid.json"
Assert-Rejected { & "$PSScriptRoot/restore.ps1" -BackupFile $invalid -NewWal $rejected -Jar $Jar } 'WAL validation failed'
if (Test-Path -LiteralPath $rejected) { throw 'Rejected WAL left an installed file' }
"BACKUP PASS: $after, recovered key and request index, legacy manifest accepted, overwrite, bad index, bad identity and corruption rejected"
exit 0

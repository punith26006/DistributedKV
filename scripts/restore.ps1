[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BackupFile,
    [Parameter(Mandatory)][string]$NewWal,
    [string]$Jar = (Join-Path (Split-Path $PSScriptRoot) 'target/distributed-kv-0.1.0.jar')
)

$ErrorActionPreference = 'Stop'
$backup = (Resolve-Path -LiteralPath $BackupFile).Path
$dest = [System.IO.Path]::GetFullPath($NewWal)
$manifest = Get-Content -Raw -LiteralPath "$backup.json" | ConvertFrom-Json
if ($manifest.format -notin @(1, 2)) { throw 'Unsupported backup format' }
if (Test-Path -LiteralPath $dest) { throw 'Restore needs a new WAL path' }
$partial = "$dest.$([Guid]::NewGuid().ToString('N')).partial"
try {
    [System.IO.File]::Copy($backup, $partial)
    $actual = (Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash
    if ($actual -ne $manifest.sha256 -or (Get-Item -LiteralPath $partial).Length -ne $manifest.bytes) {
        throw 'Backup checksum or size mismatch'
    }
    $details = java -jar $Jar inspect-wal $partial
    if ($LASTEXITCODE -ne 0) { throw 'Restore WAL validation failed' }
    $inspection = $details | ConvertFrom-Json
    if ($null -eq $manifest.committedIndex -or $inspection.committedIndex -ne $manifest.committedIndex -or
        $inspection.lastIndex -ne $inspection.committedIndex) {
        throw 'Restore WAL is pending or does not match the manifest index'
    }
    if ($manifest.format -eq 2 -and ($manifest.walVersion -ne $inspection.walVersion -or
            $manifest.ownerBase64 -cne $inspection.ownerBase64)) {
        throw 'Restore WAL version or identity does not match the manifest'
    }
    $file = [System.IO.File]::Open($partial, 'Open', 'Write', 'None')
    try { $file.Flush($true) } finally { $file.Dispose() }
    [System.IO.File]::Move($partial, $dest)
    "Restored WAL for committed index $($manifest.committedIndex)"
} finally {
    if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial }
}

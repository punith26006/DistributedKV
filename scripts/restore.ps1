[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BackupFile,
    [Parameter(Mandatory)][string]$NewWal
)

$ErrorActionPreference = 'Stop'
$backup = (Resolve-Path -LiteralPath $BackupFile).Path
$dest = [System.IO.Path]::GetFullPath($NewWal)
$manifest = Get-Content -Raw -LiteralPath "$backup.json" | ConvertFrom-Json
if ($manifest.format -ne 1) { throw 'Unsupported backup format' }
if (Test-Path -LiteralPath $dest) { throw 'Restore needs a new WAL path' }
$partial = "$dest.$([Guid]::NewGuid().ToString('N')).partial"
try {
    [System.IO.File]::Copy($backup, $partial)
    $actual = (Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash
    if ($actual -ne $manifest.sha256 -or (Get-Item -LiteralPath $partial).Length -ne $manifest.bytes) {
        throw 'Backup checksum or size mismatch'
    }
    $file = [System.IO.File]::Open($partial, 'Open', 'Write', 'None')
    try { $file.Flush($true) } finally { $file.Dispose() }
    [System.IO.File]::Move($partial, $dest)
    "Restored WAL for committed index $($manifest.committedIndex)"
} finally {
    if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial }
}

[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SourceWal,
    [Parameter(Mandatory)][string]$BackupFile,
    [Parameter(Mandatory)][ValidateRange(0, [long]::MaxValue)][long]$CommittedIndex,
    [Parameter(Mandatory)][switch]$Quiesced,
    [string]$Jar = (Join-Path (Split-Path $PSScriptRoot) 'target/distributed-kv-0.1.0.jar')
)

$ErrorActionPreference = 'Stop'
if (-not $Quiesced) { throw 'The WAL owner must be stopped throughout backup' }
$source = (Resolve-Path -LiteralPath $SourceWal).Path
$destination = [System.IO.Path]::GetFullPath($BackupFile)
if ((Test-Path -LiteralPath $destination) -or (Test-Path -LiteralPath "$destination.json")) {
    throw 'Backup or manifest already exists'
}
$partial = "$destination.$([Guid]::NewGuid().ToString('N')).partial"
$metadataPartial = "$partial.json"
$origin = [System.IO.File]::Open($source, 'Open', 'Read', 'None')
try {
    $output = [System.IO.File]::Open($partial, 'CreateNew', 'Write', 'None')
    try {
        $origin.CopyTo($output)
        $output.Flush($true)
    } finally { $output.Dispose() }
    $origin.Position = 0
    $expected = (Get-FileHash -InputStream $origin -Algorithm SHA256).Hash
    $actual = (Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash
    if ($expected -ne $actual) { throw 'Backup verification failed' }
    $details = java -jar $Jar inspect-wal $partial
    if ($LASTEXITCODE -ne 0) { throw 'Backup WAL validation failed' }
    $inspection = $details | ConvertFrom-Json
    if ($inspection.committedIndex -ne $CommittedIndex -or $inspection.lastIndex -ne $CommittedIndex) {
        throw 'Backup WAL is pending or does not match the observed committed index'
    }
    $manifest = @{
        format = 2; committedIndex = $inspection.committedIndex; sha256 = $actual; bytes = $inspection.bytes
        walVersion = $inspection.walVersion; ownerBase64 = $inspection.ownerBase64
    }
    $metadataStream = [System.IO.File]::Open($metadataPartial, 'CreateNew', 'Write', 'None')
    try {
        $data = [Text.Encoding]::UTF8.GetBytes(($manifest | ConvertTo-Json -Compress) + [Environment]::NewLine)
        $metadataStream.Write($data)
        $metadataStream.Flush($true)
    } finally { $metadataStream.Dispose() }
    [System.IO.File]::Move($metadataPartial, "$destination.json")
    try { [System.IO.File]::Move($partial, $destination) }
    catch {
        [System.IO.File]::Delete("$destination.json")
        throw
    }
    "Backup verified at committed index $CommittedIndex"
} finally {
    $origin.Dispose()
    if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial }
    if (Test-Path -LiteralPath $metadataPartial) { Remove-Item -LiteralPath $metadataPartial }
}

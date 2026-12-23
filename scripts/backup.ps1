[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SourceWal,
    [Parameter(Mandatory)][string]$BackupFile,
    [Parameter(Mandatory)][ValidateRange(0, [long]::MaxValue)][long]$CommittedIndex,
    [Parameter(Mandatory)][switch]$Quiesced
)

$ErrorActionPreference = 'Stop'
if (-not $Quiesced) { throw 'The WAL owner must be stopped throughout backup' }
if (Test-Path -LiteralPath $BackupFile) { throw 'Backup already exists' }
$source = (Resolve-Path -LiteralPath $SourceWal).Path
$destination = [System.IO.Path]::GetFullPath($BackupFile)
$partial = "$destination.$([Guid]::NewGuid().ToString('N')).partial"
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
    [System.IO.File]::Move($partial, $destination)
    $manifest = @{ format = 1; committedIndex = $CommittedIndex; sha256 = $actual; bytes = $origin.Length }
    $metadata = "$destination.json"
    $metadataStream = [System.IO.File]::Open($metadata, 'CreateNew', 'Write', 'None')
    try {
        $data = [Text.Encoding]::UTF8.GetBytes(($manifest | ConvertTo-Json -Compress) + [Environment]::NewLine)
        $metadataStream.Write($data)
        $metadataStream.Flush($true)
    } finally { $metadataStream.Dispose() }
    "Backup verified at committed index $CommittedIndex"
} finally {
    $origin.Dispose()
    if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial }
}

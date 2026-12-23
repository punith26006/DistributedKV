[CmdletBinding()]
param([int]$Port = 7411)

$ErrorActionPreference = 'Stop'
$jar = Join-Path (Split-Path $PSScriptRoot) 'target/distributed-kv-0.1.0.jar'
$key = "demo-$([Guid]::NewGuid().ToString('N'))"
$commands = @(
    ,@('PING')
    ,@('SET', $key, 'hello')
    ,@('GET', $key)
    ,@('DELETE', $key)
)
foreach ($command in $commands) {
    java -jar $jar client 127.0.0.1 $Port @command
    if ($LASTEXITCODE -ne 0) { throw "Failed: $($command[0])" }
}

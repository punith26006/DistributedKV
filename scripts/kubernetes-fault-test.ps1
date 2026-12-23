[CmdletBinding()]
param(
    [string]$Kubeconfig = '.local/distributed-kv.kubeconfig',
    [string]$Helm,
    [switch]$UpgradeRollback,
    [switch]$QuorumLoss
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ns = 'distributed-kv'
$chart = Join-Path (Split-Path $PSScriptRoot) 'infra/helm/distributed-kv'

function Invoke-Kube {
    kubectl --kubeconfig $Kubeconfig -n $ns @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

function Invoke-Kv([string[]]$Command, [string]$Expected = 'OK', [string]$Value) {
    $result = kubectl --kubeconfig $Kubeconfig -n $ns exec distributed-kv-0 -- java -jar /app/distributed-kv.jar client 127.0.0.1 7411 @Command
    $status = $result | Where-Object { $_ -like "status=$Expected *" }
    if (-not $status) { throw "Expected $Expected for $($Command[0]); got $($result -join ' ')" }
    if ($Value) {
        $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
        if ($result -notcontains "value_b64=$encoded") { throw 'Committed value changed' }
    }
    $status
}

function Restart-ContainerGracefully([string]$Pod) {
    $oldPod = Get-Uid pod $Pod
    $oldRestart = [int](Invoke-Kube get pod $Pod -o 'jsonpath={.status.containerStatuses[0].restartCount}')
    Invoke-Kube exec $Pod '--' bash -ec 'kill -TERM 1'
    for ($i = 0; $i -lt 70; $i++) {
        $restart = [int](Invoke-Kube get pod $Pod -o 'jsonpath={.status.containerStatuses[0].restartCount}')
        if ($restart -gt $oldRestart) { break }
        Start-Sleep -Seconds 1
    }
    if ($restart -le $oldRestart -or (Get-Uid pod $Pod) -ne $oldPod) { throw 'Controlled container restart was not observed' }
    Invoke-Kube wait --for=condition=Ready "pod/$Pod" --timeout=120s
    if ((Invoke-Kube logs $Pod --previous) -notcontains 'shutdown=complete') {
        throw 'JVM shutdown hook did not confirm a completed drain'
    }
    "$Pod container completed SIGTERM shutdown and restarted within its existing pod."
}

function Get-Uid([string]$Kind, [string]$Name) {
    Invoke-Kube get $Kind $Name -o 'jsonpath={.metadata.uid}'
}

function Read-State([string]$Pod) {
    $request = 'exec 3<>/dev/tcp/127.0.0.1/7413; printf "GET /local/state HTTP/1.0\r\n\r\n" >&3; cat <&3'
    $result = kubectl --kubeconfig $Kubeconfig -n $ns exec $Pod -- bash -ec $request
    if ($LASTEXITCODE -ne 0) { return $null }
    $line = $result | Where-Object { $_ -match '^committed=' }
    if ($line -match '^committed=(\d+) applied=(\d+) last=(\d+) sha256=([a-f0-9]{64})$') {
        return [pscustomobject]@{
            Committed = [long]$Matches[1]; Applied = [long]$Matches[2]; Last = [long]$Matches[3]; Hash = $Matches[4]
        }
    }
    return $null
}

function Wait-State([string]$Pod, [long]$Index, [long]$Last = $Index) {
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    do {
        $state = Read-State $Pod
        if ($state -and $state.Committed -eq $Index -and $state.Applied -eq $Index -and $state.Last -eq $Last) {
            return $state
        }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$Pod did not converge to committed/applied=$Index and last=$Last"
}

function Assert-Replicas([long]$Index, [string]$ExpectedHash = '') {
    foreach ($pod in @('distributed-kv-0', 'distributed-kv-1', 'distributed-kv-2')) {
        $state = Wait-State $pod $Index
        if (-not $ExpectedHash) { $ExpectedHash = $state.Hash }
        if ($state.Hash -ne $ExpectedHash) { throw "$pod state digest differed at index $Index" }
    }
    return $ExpectedHash
}

function Restart-Pod([string]$Pod) {
    $oldPod = Get-Uid pod $Pod
    $oldClaim = Get-Uid pvc "wal-$Pod"
    Invoke-Kube delete pod $Pod --wait=true --timeout=80s
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        $replacement = Invoke-Kube get pod $Pod --ignore-not-found -o 'jsonpath={.metadata.uid}'
        if ($replacement -and $replacement -ne $oldPod) { break }
        Start-Sleep -Seconds 1
    }
    if (-not $replacement -or $replacement -eq $oldPod) { throw "Pod was not recreated: $Pod" }
    Invoke-Kube wait --for=condition=Ready "pod/$Pod" --timeout=120s
    if ((Get-Uid pvc "wal-$Pod") -ne $oldClaim) { throw "WAL PVC changed for $Pod" }
    "$Pod recreated with original WAL claim."
}

$key = "pod-$([Guid]::NewGuid().ToString('N'))"
$id = [Guid]::NewGuid().ToString()
$result = Invoke-Kv @('SET', $key, 'persistent', '0', $id)
$index = [long](($result -split '=')[-1])
$baselineHash = Assert-Replicas $index
"Before recreation committed/applied=$index sha256=$baselineHash on all replicas."
Restart-Pod distributed-kv-1
$null = Assert-Replicas $index $baselineHash
Restart-ContainerGracefully distributed-kv-1
$null = Assert-Replicas $index $baselineHash
Restart-Pod distributed-kv-0
Invoke-Kv @('GET', $key) OK persistent
if ((Invoke-Kv @('SET', $key, 'persistent', '0', $id)) -ne $result) { throw 'Retry index changed after restart' }
$null = Assert-Replicas $index $baselineHash
"After recreation committed/applied=$index sha256=$baselineHash on all replicas."
if ($UpgradeRollback) {
    if (-not $Helm) { $Helm = 'helm' }
    $current = & $Helm history distributed-kv --kubeconfig $Kubeconfig -n $ns -o json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Could not read Helm history' }
    $revision = $current[-1].revision
    & $Helm upgrade distributed-kv $chart --kubeconfig $Kubeconfig -n $ns --reuse-values --set database.heartbeatMs=600 --wait --timeout 4m
    if ($LASTEXITCODE -ne 0) { throw 'Helm upgrade failed' }
    Invoke-Kv @('GET', $key) OK persistent
    $null = Assert-Replicas $index $baselineHash
    & $Helm rollback distributed-kv $revision --kubeconfig $Kubeconfig -n $ns --wait --timeout 4m
    if ($LASTEXITCODE -ne 0) { throw 'Helm rollback failed' }
    Invoke-Kv @('GET', $key) OK persistent
    $null = Assert-Replicas $index $baselineHash
    'Helm upgrade and rollback preserved the committed key.'
}
if ($QuorumLoss) {
    $followerClaims = @{}
    foreach ($pod in @('distributed-kv-1', 'distributed-kv-2')) { $followerClaims[$pod] = Get-Uid pvc "wal-$pod" }
    $pendingKey = "$key-pending"
    $pendingId = [Guid]::NewGuid().ToString()
    try {
        Invoke-Kube scale statefulset/distributed-kv --replicas=1
        Invoke-Kube wait --for=delete pod/distributed-kv-1 pod/distributed-kv-2 --timeout=120s
        Invoke-Kv @('SET', $pendingKey, 'after-quorum', '0', $pendingId) UNKNOWN
        Invoke-Kv @('GET', $pendingKey) MISSING
        Invoke-Kv @('GET', $key) OK persistent
        $minority = Wait-State distributed-kv-0 $index ($index + 1)
        if ($minority.Hash -ne $baselineHash) { throw 'Minority changed the committed state' }
        "No quorum committed/applied=$index last=$($minority.Last) sha256=$($minority.Hash)."
    } finally {
        Invoke-Kube scale statefulset/distributed-kv --replicas=3
        Invoke-Kube rollout status statefulset/distributed-kv --timeout=180s
    }
    foreach ($pod in $followerClaims.Keys) {
        if ((Get-Uid pvc "wal-$pod") -ne $followerClaims[$pod]) { throw "$pod lost its claim during the quorum test" }
    }
    $index++
    if ((Invoke-Kv @('SET', $pendingKey, 'after-quorum', '0', $pendingId)) -ne "status=OK index=$index") {
        throw 'Pending request did not recover at its original index'
    }
    $recoveredHash = Assert-Replicas $index
    Invoke-Kv @('GET', $pendingKey) OK after-quorum
    "Restored quorum committed/applied=$index sha256=$recoveredHash on all replicas."
}
"KUBERNETES PASS: controlled follower and leader pod recreation, retained PVCs, converged hashes and duplicate retry at index $index."

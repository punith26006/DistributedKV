[CmdletBinding()]
param(
    [string]$Kubeconfig = '.local/distributed-kv.kubeconfig',
    [string]$Helm,
    [switch]$UpgradeRollback
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ns = 'distributed-kv'
$chart = Join-Path (Split-Path $PSScriptRoot) 'infra/helm/distributed-kv'

function Invoke-Kube {
    kubectl --kubeconfig $Kubeconfig -n $ns @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

function Invoke-Kv([string[]]$Command, [string]$Expected = 'OK') {
    $result = kubectl --kubeconfig $Kubeconfig -n $ns exec distributed-kv-0 -- java -jar /app/distributed-kv.jar client 127.0.0.1 7411 @Command
    $status = $result | Where-Object { $_ -like "status=$Expected *" }
    if (-not $status) { throw "Expected $Expected for $($Command[0]); got $($result -join ' ')" }
    $status
}

function Get-Uid([string]$Kind, [string]$Name) {
    Invoke-Kube get $Kind $Name -o 'jsonpath={.metadata.uid}'
}

function Read-Index([string]$Pod) {
    $request = 'exec 3<>/dev/tcp/127.0.0.1/7413; printf "GET /metrics HTTP/1.0\r\n\r\n" >&3; grep -m1 "^kv_applied_index " <&3'
    $result = Invoke-Kube exec $Pod '--' bash -ec $request
    [long](($result -split ' ')[-1])
}

function Wait-Index([string]$Pod, [long]$Index) {
    for ($i = 0; $i -lt 45; $i++) {
        if ((Read-Index $Pod) -eq $Index) { return }
        Start-Sleep -Seconds 1
    }
    throw "$Pod did not apply index $Index"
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
Wait-Index distributed-kv-1 $index
Wait-Index distributed-kv-2 $index
Restart-Pod distributed-kv-1
Wait-Index distributed-kv-1 $index
Restart-Pod distributed-kv-0
Invoke-Kv @('GET', $key)
if ((Invoke-Kv @('SET', $key, 'persistent', '0', $id)) -ne $result) { throw 'Retry index changed after restart' }
Wait-Index distributed-kv-0 $index
if ($UpgradeRollback) {
    if (-not $Helm) { $Helm = 'helm' }
    $current = & $Helm history distributed-kv --kubeconfig $Kubeconfig -n $ns -o json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Could not read Helm history' }
    $revision = $current[-1].revision
    & $Helm upgrade distributed-kv $chart --kubeconfig $Kubeconfig -n $ns --reuse-values --set database.heartbeatMs=600 --wait --timeout 4m
    if ($LASTEXITCODE -ne 0) { throw 'Helm upgrade failed' }
    Invoke-Kv @('GET', $key)
    & $Helm rollback distributed-kv $revision --kubeconfig $Kubeconfig -n $ns --wait --timeout 4m
    if ($LASTEXITCODE -ne 0) { throw 'Helm rollback failed' }
    Invoke-Kv @('GET', $key)
    'Helm upgrade and rollback preserved the committed key.'
}
"KUBERNETES PASS: follower and leader pod recreation, retained PVCs, committed index $index and duplicate retry."

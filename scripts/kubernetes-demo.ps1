[CmdletBinding()]
param(
    [string]$Kubeconfig = '.local/distributed-kv.kubeconfig',
    [string]$Helm = 'helm',
    [switch]$Raw
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repo = Split-Path $PSScriptRoot
$chart = Join-Path $repo 'infra/helm/distributed-kv'
$manifests = Join-Path $repo 'infra/kubernetes'
$ns = 'distributed-kv'

function Invoke-Kube {
    kubectl --kubeconfig $Kubeconfig @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

Invoke-Kube apply -f (Join-Path $manifests 'namespace.yaml')
$existing = kubectl --kubeconfig $Kubeconfig -n $ns get secret distributed-kv-peer --ignore-not-found -o name
if ($LASTEXITCODE -ne 0) { throw 'Could not check the peer Secret' }
if (-not $existing) {
    $token = [Guid]::NewGuid().ToString('N')
    $secret = @{
        apiVersion = 'v1'
        kind = 'Secret'
        metadata = @{ name = 'distributed-kv-peer'; namespace = $ns }
        stringData = @{ token = $token }
    } | ConvertTo-Json -Compress
    $secret | kubectl --kubeconfig $Kubeconfig create -f -
    if ($LASTEXITCODE -ne 0) { throw 'Peer Secret creation failed' }
}
if ($Raw) {
    Invoke-Kube apply -k $manifests
} else {
    & $Helm lint $chart
    if ($LASTEXITCODE -ne 0) { throw 'Helm lint failed' }
    & $Helm upgrade --install distributed-kv $chart --kubeconfig $Kubeconfig --namespace $ns --wait --timeout 4m
    if ($LASTEXITCODE -ne 0) { throw 'Helm install failed' }
}
Invoke-Kube -n $ns rollout status statefulset/distributed-kv --timeout=4m
Invoke-Kube -n $ns get 'pods,pvc,service,networkpolicy'

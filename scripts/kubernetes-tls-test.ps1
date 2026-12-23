[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Kubeconfig,
    [Parameter(Mandatory)][string]$TlsDirectory,
    [string]$Helm = 'helm'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$chart = Join-Path (Split-Path $PSScriptRoot) 'infra/helm/distributed-kv'
$tls = (Resolve-Path -LiteralPath $TlsDirectory).Path

function Kube {
    kubectl --kubeconfig $Kubeconfig -n distributed-kv @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

$present = Kube get namespace distributed-kv --ignore-not-found -o name
if ($present) { throw 'Use an isolated Calico cluster with no distributed-kv namespace for this TLS test' }
Kube create namespace distributed-kv
$secret = @{
    apiVersion = 'v1'; kind = 'Secret'
    metadata = @{ name = 'distributed-kv-peer'; namespace = 'distributed-kv' }
    stringData = @{ token = [Guid]::NewGuid().ToString('N') }
}
$secret | ConvertTo-Json -Compress | kubectl --kubeconfig $Kubeconfig -n distributed-kv create -f -
if ($LASTEXITCODE -ne 0) { throw 'Could not create the test peer token Secret' }
for ($i = 0; $i -lt 3; $i++) {
    $identity = Join-Path $tls "distributed-kv-$i"
    $files = @("--from-file=identity.p12=$identity/identity.p12", "--from-file=password=$identity/password",
        "--from-file=ca.pem=$identity/ca.pem")
    Kube create secret generic "kv-tls-$i" @files
}
Kube create secret generic kv-client-trust "--from-file=ca.pem=$tls/ca.pem"
$values = @('--set', 'tls.enabled=true', '--set', 'tls.nodeSecrets={kv-tls-0,kv-tls-1,kv-tls-2}')
& $Helm lint $chart @values
if ($LASTEXITCODE -ne 0) { throw 'TLS chart lint failed' }
& $Helm upgrade --install distributed-kv $chart --kubeconfig $Kubeconfig -n distributed-kv --wait --timeout 4m @values
if ($LASTEXITCODE -ne 0) { throw 'TLS deployment failed' }
for ($i = 0; $i -lt 3; $i++) {
    Kube exec "distributed-kv-$i" '--' bash -ec 'test -r /var/run/kv-tls/identity.p12 && test -r /var/run/kv-tls/ca.pem && test "$(ls -1 /var/run/kv-tls | wc -l)" -eq 3'
}
& "$PSScriptRoot/kubernetes-policy-test.ps1" -Kubeconfig $Kubeconfig -VerifyMonitoring -TlsTrustSecret kv-client-trust
& "$PSScriptRoot/kubernetes-fault-test.ps1" -Kubeconfig $Kubeconfig -Helm $Helm -UpgradeRollback -QuorumLoss
'TLS KUBERNETES PASS: mounted identities, authorized encrypted traffic, Calico enforcement, quorum recovery and persistent pod recreation.'

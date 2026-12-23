[CmdletBinding()]
param([string]$Kubeconfig = '.local/distributed-kv.kubeconfig')

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ns = 'distributed-kv'
$suffix = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$allowed = "kv-policy-allowed-$suffix"
$restricted = "kv-policy-restricted-$suffix"
$created = [Collections.Generic.List[string]]::new()

function Invoke-Kube {
    kubectl --kubeconfig $Kubeconfig -n $ns @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

function New-Probe([string]$Name, [bool]$Allowed) {
    $labels = @{}
    if ($Allowed) { $labels['distributedkv.io/client'] = 'true' }
    $pod = @{
        apiVersion = 'v1'
        kind = 'Pod'
        metadata = @{ name = $Name; labels = $labels }
        spec = @{
            automountServiceAccountToken = $false
            restartPolicy = 'Never'
            activeDeadlineSeconds = 45
            securityContext = @{
                runAsNonRoot = $true
                runAsUser = 10001
                seccompProfile = @{ type = 'RuntimeDefault' }
            }
            containers = @(@{
                name = 'client'
                image = 'distributed-kv:local'
                imagePullPolicy = 'IfNotPresent'
                args = @('client', 'distributed-kv-client', '7411', 'PING')
                securityContext = @{
                    allowPrivilegeEscalation = $false
                    capabilities = @{ drop = @('ALL') }
                }
            })
        }
    }
    $pod | ConvertTo-Json -Depth 10 -Compress | kubectl --kubeconfig $Kubeconfig -n $ns create -f -
    if ($LASTEXITCODE -ne 0) { throw "Could not create probe $Name" }
    $created.Add($Name)
}

function Wait-Phase([string]$Name) {
    for ($i = 0; $i -lt 60; $i++) {
        $phase = Invoke-Kube get pod $Name -o 'jsonpath={.status.phase}'
        if ($phase -in @('Succeeded', 'Failed')) { return $phase }
        Start-Sleep -Milliseconds 750
    }
    throw "Probe did not finish: $Name"
}

try {
    New-Probe $allowed $true
    New-Probe $restricted $false
    if ((Wait-Phase $allowed) -ne 'Succeeded') { throw 'Labeled client could not reach the leader Service' }
    $outcome = Wait-Phase $restricted
    $operatorLog = Invoke-Kube logs $restricted
    if ($outcome -eq 'Succeeded') {
        'NETWORK POLICY NOT ENFORCED: Unlabeled pod could reach the leader Service on this CNI.'
        exit 2
    }
    if (($operatorLog -join ' ') -notmatch 'SocketTimeoutException|ConnectException') {
        throw 'The unlabeled probe failed for a reason other than denied connectivity'
    }
    'NETWORK POLICY PASS: labeled client reached the leader Service, and the unlabeled client was blocked.'
} finally {
    foreach ($name in $created) { Invoke-Kube delete pod $name --ignore-not-found --wait=false }
}

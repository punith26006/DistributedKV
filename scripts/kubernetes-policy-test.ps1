[CmdletBinding()]
param(
    [string]$Kubeconfig = '.local/distributed-kv.kubeconfig',
    [switch]$VerifyMonitoring,
    [string]$TlsTrustSecret,
    [string]$ProbeImage = 'distributed-kv:local'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ns = 'distributed-kv'
$suffix = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$allowed = "kv-policy-allowed-$suffix"
$restricted = "kv-policy-restricted-$suffix"
$restrictedPeer = "kv-policy-peer-$suffix"
$created = [Collections.Generic.List[string]]::new()
$monitor = Join-Path (Split-Path $PSScriptRoot) 'infra/kubernetes/policy-verification/prometheus.yaml'
$monitorApplied = $false

function Invoke-Kube {
    kubectl --kubeconfig $Kubeconfig -n $ns @args
    if ($LASTEXITCODE -ne 0) { throw "kubectl $($args[0]) failed" }
}

function New-Probe([string]$Name, [bool]$Allowed, [string[]]$Command) {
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
                image = $ProbeImage
                imagePullPolicy = 'IfNotPresent'
                args = $Command
                securityContext = @{
                    allowPrivilegeEscalation = $false
                    capabilities = @{ drop = @('ALL') }
                }
            })
        }
    }
    if ($TlsTrustSecret) {
        $pod.spec.volumes = @(@{ name = 'trust'; secret = @{ secretName = $TlsTrustSecret } })
        $pod.spec.containers[0].volumeMounts = @(@{ name = 'trust'; mountPath = '/var/run/kv-trust'; readOnly = $true })
        $pod.spec.containers[0].env = @(
            @{ name = 'KV_CLIENT_TLS'; value = 'required' }
            @{ name = 'KV_CLIENT_TLS_CA_FILE'; value = '/var/run/kv-trust/ca.pem' }
        )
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

function Assert-Blocked([string]$Name) {
    if ((Wait-Phase $Name) -eq 'Succeeded') {
        throw "NetworkPolicy was not enforced for $Name"
    }
    $operatorLog = Invoke-Kube logs $Name
    if (($operatorLog -join ' ') -notmatch 'SocketTimeoutException|ConnectException') {
        throw "$Name failed for a reason other than denied connectivity"
    }
}

function Assert-Monitoring {
    $api = "/api/v1/namespaces/$ns/services/http:distributed-kv-policy-monitor:http/proxy/api/v1/query"
    $upQuery = [uri]::EscapeDataString('count(up{job="distributed-kv"} == 1)')
    $leaderQuery = [uri]::EscapeDataString('sum(kv_requests_total{op="set",code="ok"})')
    for ($i = 0; $i -lt 40; $i++) {
        $up = Invoke-Kube get --raw "${api}?query=$upQuery" | ConvertFrom-Json
        $writes = Invoke-Kube get --raw "${api}?query=$leaderQuery" | ConvertFrom-Json
        if ($up.data.result.Count -eq 1 -and [int]$up.data.result[0].value[1] -eq 3 -and
            $writes.data.result.Count -eq 1 -and [double]$writes.data.result[0].value[1] -gt 0) {
            'KUBERNETES SCRAPE PASS: approved Prometheus saw three targets and a successful database write.'
            return
        }
        Start-Sleep -Seconds 1
    }
    throw 'Prometheus did not observe all three targets and a successful write'
}

try {
    New-Probe $allowed $true @('client', 'distributed-kv-client', '7411', 'SET', "policy-$suffix", 'verified')
    New-Probe $restricted $false @('client', 'distributed-kv-client', '7411', 'PING')
    New-Probe $restrictedPeer $false @('client', 'distributed-kv-1.distributed-kv-peers', '7412', 'PING')
    if ((Wait-Phase $allowed) -ne 'Succeeded') {
        Invoke-Kube logs $allowed
        throw 'Labeled client could not write through the leader Service'
    }
    Assert-Blocked $restricted
    Assert-Blocked $restrictedPeer
    if ($TlsTrustSecret) {
        $probe = kubectl --kubeconfig $Kubeconfig -n $ns exec distributed-kv-1 '--' env KV_CLIENT_TLS=off java -jar /app/distributed-kv.jar client 127.0.0.1 7412 PING 2>&1
        if ($LASTEXITCODE -eq 0 -or ($probe -join ' ') -notmatch 'EOFException|SocketException') {
            throw 'Follower did not reject plaintext on its TLS peer port'
        }
        'NETWORK POLICY PASS: TLS client wrote via the leader, unapproved traffic was blocked, and the follower rejected plaintext.'
    } else {
        # A read-only STATUS frame without credentials, from the follower's own loopback.
        $check = 'exec 3<>/dev/tcp/127.0.0.1/7412; printf "\x00\x00\x00\x22\x01\x10" >&3; head -c 32 /dev/zero >&3; od -An -t u1 -j 5 -N 1 <&3'
        $code = (Invoke-Kube exec distributed-kv-1 '--' timeout 5 bash -ec $check).Trim()
        if ($code -ne '8') { throw 'Follower did not reject the unauthenticated peer STATUS' }
        'NETWORK POLICY PASS: approved client wrote via the leader, unapproved client and peer traffic was blocked, unauthenticated STATUS was rejected.'
    }
    if ($VerifyMonitoring) {
        $monitorApplied = $true
        Invoke-Kube apply -f $monitor
        Invoke-Kube rollout status deployment/distributed-kv-policy-monitor --timeout=120s
        Assert-Monitoring
    }
} finally {
    foreach ($name in $created) { Invoke-Kube delete pod $name --ignore-not-found --wait=false }
    if ($monitorApplied) { Invoke-Kube delete -f $monitor --ignore-not-found --wait=false }
}

# Native TLS and replica authentication

Binary TCP keeps the same frames, request deadlines and ordered selector dispatch. The optional TLS 1.3 listener uses JDK JSSE over the existing nonblocking socket. Handshake validation runs on two bounded delegated-task workers per listener. There are at most eight pending handshakes per listener, a five-second handshake deadline, fixed connection limits, and a 64 KiB ceiling for each TLS buffer. Established connections keep their normal database admission queue and frame bounds.

| Setting | Purpose |
| --- | --- |
| `KV_CLIENT_TLS=required` | Require TLS on the server's client port and make the CLI or gRPC gateway use TLS to reach the database. `off` is the legacy default. |
| `KV_CLIENT_TLS_KEYSTORE`, `KV_CLIENT_TLS_PASSWORD_FILE` | Server PKCS12 identity and mounted nonempty password file. |
| `KV_CLIENT_TLS_CA_FILE` | Explicit CLI or gRPC backend PEM trust bundle. Client endpoint identification checks the DNS name or IP used to connect. |
| `KV_PEER_TLS=required` | Require mTLS on the follower port and outbound peer connections. Configure all three nodes together. |
| `KV_PEER_TLS_KEYSTORE`, `KV_PEER_TLS_PASSWORD_FILE`, `KV_PEER_TLS_CA_FILE` | Each node's own PKCS12 identity and password file, plus the replica trust bundle. |

Each node's certificate needs its exact ordinal identity in a DNS SAN. The leader verifies a follower's identity and configured network endpoint. Followers require a certificate identifying `distributed-kv-0` and the existing application peer token. A trusted certificate for another role is rejected. Issue certificates with appropriate server/client usage and relevant DNS SANs for the environment. The client port authenticates the server. General-purpose client identity and per-key authorization are outside this release. [JSSE guide](https://docs.oracle.com/en/java/javase/21/security/java-secure-socket-extension-jsse-reference-guide.html)

## Compose

Use the base Compose file together with `infra/docker/compose.tls.yaml`. Set `KV_TLS_DIR` to an absolute directory with `ca.pem` and `distributed-kv-0`, `distributed-kv-1`, and `distributed-kv-2` directories containing the corresponding `identity.p12` and `password`. Grant the service UID access to the file-backed Secrets. The override mounts only the matching files per service. [Docker Compose secrets](https://docs.docker.com/compose/how-tos/use-secrets/)

```powershell
java src/test/java/com/distributedkv/integration/TlsTestCertificates.java .local/tls-lab
./scripts/fault-test.ps1 -Project distributed-kv-tls-lab -TlsDirectory .local/tls-lab -Monitoring
```

Generate lab certificates under an ignored folder. Keep CA signing keys and production private material out of the repository and image build context. The fixture CA is for disposable testing.

## Kubernetes

Set `tls.enabled=true` and supply exactly three ordinal Secret names in `tls.nodeSecrets`. Each Secret contains `identity.p12`, `password` and `ca.pem`. The StatefulSet projects their files into disjoint directories. Expressing the volume subpath with the pod's own `KV_ID` exposes only that directory to its application container. The chart mounts the Secret read-only and does not inject the API token into the pod. Treat the node, kubelet, cluster and namespace administrators as trusted. After an update, recreate the pods in a coordinated maintenance window because subpath mounts and already-loaded JSSE contexts do not update in place. [Kubernetes Secret volumes](https://kubernetes.io/docs/concepts/configuration/secret/#using-secrets-as-files-from-a-pod)

```powershell
./scripts/kubernetes-tls-test.ps1 -Kubeconfig .local/disposable-calico.kubeconfig -TlsDirectory .local/tls-lab
```

Load `distributed-kv:local` into the disposable Calico cluster before running the command. The script requires a fresh namespace. Keep metrics and probes private. Keep the fixed cluster topology and avoid mixing encrypted and plaintext peers during rollout. One-node recreation with the same Secret and original PVC is exercised in the TLS regression.

## Residual security risks

TLS protects transport and identity on configured protected ports. Keep private-network boundaries, NetworkPolicies, Secret access controls and WAL disk protections in place. The fixed leader's key and shared peer token are privileged. A compromised host or kubelet can access workload material. Trust and credential changes require coordinated replacement; online certificate reload and explicit revocation-status checks are outside this release. Admission limits bound resource use, but a busy handshake pool can delay legitimate new connections. The review uses repository tests and local infrastructure and does not constitute independent third-party assessment.

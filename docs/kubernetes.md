# Kubernetes runbook

```mermaid
flowchart TD
    App[Trusted client or local port-forward] --> Svc[Leader-only ClusterIP Service]
    Svc --> L[distributed-kv-0]
    S[Headless Service with pre-readiness DNS] --> L
    S --> F1[distributed-kv-1]
    S --> F2[distributed-kv-2]
    L --> A[wal-distributed-kv-0]
    F1 --> B[wal-distributed-kv-1]
    F2 --> C[wal-distributed-kv-2]
```

## Local installation

Use Docker, kind, kubectl, Helm and PowerShell 7. Work with an explicit kubeconfig for the disposable local cluster.

```powershell
New-Item -ItemType Directory -Force .local | Out-Null
docker build -f infra/docker/Dockerfile -t distributed-kv:local .
kind create cluster --name distributed-kv-local --kubeconfig .local/distributed-kv.kubeconfig
kind load docker-image distributed-kv:local --name distributed-kv-local
./scripts/kubernetes-demo.ps1
./scripts/kubernetes-fault-test.ps1 -UpgradeRollback
kubectl --kubeconfig .local/distributed-kv.kubeconfig -n distributed-kv port-forward service/distributed-kv-client 7411:7411
```

The demo creates a random peer Secret when missing. The chart consumes the Secret through a read-only file mount. Use `-Raw` with the demo to deploy the checked-in Kustomize manifests instead of Helm. Use a fresh namespace or cluster when changing installation method. The default needs a working default StorageClass and a Kubernetes 1.32 or newer API.

For a local Docker Desktop engine using cgroup v1 with Kubernetes 1.35, add `--config infra/kubernetes/kind-cgroup-v1.yaml` to the kind create command. This compatibility setting applies only to the local cluster. [Kubernetes cgroup documentation](https://v1-35.docs.kubernetes.io/docs/concepts/architecture/cgroups/)

## Probe and networking rules

The StatefulSet creates all three pods in parallel. The headless Service publishes DNS before readiness. Followers become ready after local recovery. The leader becomes ready after a reachable peer checks in. Liveness reflects service health and WAL errors, so a healthy leader with lost quorum remains live. Startup probes allow up to about three minutes for replay.

The deployment publishes a ClusterIP client service for ordinal zero. The chart allows inbound TCP from labeled client pods to the client port and only ordinal zero to the peer port. The optional monitoring rule allows same-namespace Prometheus pods to reach the HTTP port. Egress is limited to peers and cluster DNS. Enforcement depends on the CNI. Restrict namespace write permissions because labels grant network access. Port-forwarding is for local operator access.

The local kind CNI admitted both the labeled and unlabeled test clients. Treat the policy YAML as configured and require a NetworkPolicy-capable CNI before using its rules as a trust boundary. [Runtime policy probe](evidence/kubernetes-policy.txt)

Each pod has its own WAL PVC and non-root runtime. The PodDisruptionBudget sets `minAvailable: 2` for voluntary evictions. Two Ready pods can include both followers, so the PDB alone does not guarantee leader service. Direct pod deletion can bypass the PDB. Keep storage and memory sizing identical across the three members and preserve each ordinal’s PVC.

## Upgrade and rollback

Use `helm diff` if available or inspect the rendered manifests and image changes before rollout. Change one release at a time. Keep a prior image with compatible WAL format and verify backups. When upgrading, expect an interruption while the fixed leader restarts. Verify the committed index, the recovery endpoints and a read of a previously written key. If the on-disk format is compatible, use `helm rollback distributed-kv REVISION -n distributed-kv --kubeconfig PATH --wait` and recheck the key and indexes.

`helm uninstall` removes the database workload and Services. The StatefulSet retention settings preserve claims, subject to namespace and storage lifecycle. Preserve the database namespace and inspect the PV reclaim policy before destructive cleanup. Deleting an isolated kind cluster removes its local failure domain and its hosted test volumes. Export any data needed before deleting that local cluster.

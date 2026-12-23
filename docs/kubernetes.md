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

The baseline kindnet run admitted both labeled and unlabeled clients. The release's isolated Calico cluster accepted the labeled leader write and blocked unlabeled client and peer access. Require a NetworkPolicy-capable CNI for any environment that uses these rules as a trust boundary. [Baseline probe](evidence/kubernetes-policy.txt) · [Release Calico probe](evidence/release-policy.txt)

For policy verification on an isolated lab cluster, use the pinned Calico overlay. The existing cgroup-v1 kind workaround remains scoped to local clusters. The Calico profile disables the embedded CNI and uses the same pod CIDR in kind and Calico. [Calico system requirements](https://docs.tigera.io/calico/latest/getting-started/kubernetes/requirements)

```powershell
kind create cluster --name distributed-kv-calico --config infra/kubernetes/kind-calico.yaml --kubeconfig .local/distributed-kv-calico.kubeconfig
kubectl --kubeconfig .local/distributed-kv-calico.kubeconfig apply -k infra/kubernetes/policy-controller
kubectl --kubeconfig .local/distributed-kv-calico.kubeconfig -n kube-system rollout status daemonset/calico-node --timeout=240s
kind load docker-image distributed-kv:local --name distributed-kv-calico
./scripts/kubernetes-demo.ps1 -Kubeconfig .local/distributed-kv-calico.kubeconfig
./scripts/kubernetes-policy-test.ps1 -Kubeconfig .local/distributed-kv-calico.kubeconfig -VerifyMonitoring
./scripts/kubernetes-fault-test.ps1 -Kubeconfig .local/distributed-kv-calico.kubeconfig -UpgradeRollback -QuorumLoss
```

The policy test sends a real write through the leader Service, checks ingress from unlabelled peers, checks unauthenticated read-only peer STATUS from follower loopback and verifies a labelled Prometheus scrape. The recovery command deliberately takes both followers offline temporarily in the selected test namespace. It is intended for a disposable cluster without other clients. [Release policy evidence](evidence/release-policy.txt) · [Release recovery evidence](evidence/release-kubernetes.txt)

Each pod has its own WAL PVC and non-root runtime. The PodDisruptionBudget sets `minAvailable: 2` for voluntary evictions. Two Ready pods can include both followers, so the PDB alone does not guarantee leader service. Direct pod deletion can bypass the PDB. Keep storage and memory sizing identical across the three members and preserve each ordinal’s PVC.

The reviewed defaults request 100m CPU and 128 MiB, limit each pod to 1 CPU and 384 MiB, and set a 192 MiB JVM maximum heap. Watch memory headroom for buffers and WAL replay. Keep the peer-token Secret mounted read-only and do not publish metrics or database ports outside the cluster trust boundary. Use the fixed three-member configuration. The manual scale test is an isolated fault injection exercise and leaves logical quorum unchanged. [Final verification](evidence/FINAL_RELEASE_AUDIT.md)

## Upgrade and rollback

Use `helm diff` if available or inspect the rendered manifests and image changes before rollout. Change one release at a time. Keep a prior image with compatible WAL format and verify backups. When upgrading, expect an interruption while the fixed leader restarts. Verify the committed index, the recovery endpoints and a read of a previously written key. If the on-disk format is compatible, use `helm rollback distributed-kv REVISION -n distributed-kv --kubeconfig PATH --wait` and recheck the key and indexes.

`helm uninstall` removes the database workload and Services. The StatefulSet retention settings preserve claims, subject to namespace and storage lifecycle. Preserve the database namespace and inspect the PV reclaim policy before destructive cleanup. Deleting an isolated kind cluster removes its local failure domain and its hosted test volumes. Export any data needed before deleting that local cluster.

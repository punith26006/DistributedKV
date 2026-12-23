# DistributedKV completion handoff

Published baseline `d30512a` passed Java, Compose, Kubernetes and infrastructure checks. The new local commits add bounded admission tuning with reproducible measurements, a strict backup validator and restore checks, and optional gRPC TLS. [Release audit](../evidence/FINAL_RELEASE_AUDIT.md) · [Acceptance](../evidence/CONSOLIDATED_ACCEPTANCE.md)

## Reproduce local verification

```powershell
./mvnw.cmd -B clean install
./mvnw.cmd -B -f adapters/grpc/pom.xml clean verify
./scripts/backup-test.ps1
docker build -f infra/docker/Dockerfile -t distributed-kv:local .
./scripts/fault-test.ps1 -Project distributed-kv-local-check -Monitoring
```

Use `./mvnw` in shells on Linux. For the policy, Helm and storage drill, follow the isolated Calico instructions in the [Kubernetes runbook](../kubernetes.md). The quorum test deliberately stops both follower pods in the selected test cluster. [Performance reproduction](../evidence/PERFORMANCE_OPTIMIZATION.md)

## Release gate

The local commits are pending publication approval. After approval, compare `main` and `origin/main`, push with an ordinary fast-forward and verify Java plus all three manual workflows against that exact SHA.

```powershell
git status --short --branch
git log --oneline origin/main..main
git push origin main
gh workflow run integration.yml --repo punith26006/DistributedKV --ref main
gh workflow run kubernetes.yml --repo punith26006/DistributedKV --ref main
gh workflow run infrastructure.yml --repo punith26006/DistributedKV --ref main
$sha = git rev-parse HEAD
gh run list --repo punith26006/DistributedKV --commit $sha
```

Provider-specific Terraform remains approval-dependent. Deploy on trusted private links while the binary TCP and peer channels remain plaintext. The additional spend was ₹0.

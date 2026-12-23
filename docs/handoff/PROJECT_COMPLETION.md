# DistributedKV completion handoff

Published `6357298` passed all four hosted checks. The next release candidate adds native TLS and a reproducible fenced cluster restore. Use the documented Compose override and the disposable Calico TLS script for deployment regression. [Transport runbook](../transport-security.md) · [Hardware validation](../hardware-validation.md)

The earlier baseline `d30512a` also passed Java, Compose, Kubernetes and infrastructure checks. Its follow-up added bounded admission tuning, strict backup validation and optional gRPC TLS. [Release audit](../evidence/FINAL_RELEASE_AUDIT.md) · [Acceptance](../evidence/CONSOLIDATED_ACCEPTANCE.md)

## Reproduce local verification

```powershell
./mvnw.cmd -B clean install
./mvnw.cmd -B -f adapters/grpc/pom.xml clean verify
./scripts/backup-test.ps1
java --class-path target/distributed-kv-0.1.0.jar scripts/ClusterRestoreDrill.java pwsh
java --class-path target/distributed-kv-0.1.0.jar scripts/ReplayCapacityDrill.java
java -Xms32m -Xmx192m --class-path target/distributed-kv-0.1.0.jar scripts/ClusterSoak.java 30 .local/tls-lab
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

Provider-specific Terraform remains approval-dependent. Keep private networking around the fixed topology and use the native TLS configuration for protected database and replica traffic. The additional spend was ₹0.

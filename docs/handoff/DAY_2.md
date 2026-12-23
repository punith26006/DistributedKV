# Day 2 verification handoff

Verification for the December 24 milestone was completed ahead of schedule on December 23, 2026 IST. The commands below are repeatable for release checks. Additional project spending was ₹0.

## Completed checks

- Windows clean Maven Wrapper build and Java 21 container build each passed 22 tests, with 12 unit and 10 integration tests.
- Protocol tests exercised binary values, fragmented frames, request ordering, capacity and queue rejection, slow clients and concurrent same-key access.
- Recovery tests covered injected WAL force failure, torn tail, corruption, abrupt crashes before and after commit, lost client response, deduplication and three-node state convergence.
- Compose verified follower shutdown, quorum loss, leader recreation, retained named volumes and renewed reads. Prometheus scraped three real targets and Grafana provisioned six dashboards.
- Kubernetes verified three Ready pods, three bound per-ordinal PVCs, API validation, follower and leader pod recreation with their original PVCs, and a Helm upgrade and rollback that preserved a committed key.
- Backup and restore verified a stopped WAL copy, checksum, recovery to a new path, the original value and duplicate index.
- Local throughput trials measured cache, standalone WAL, Compose majority and Kubernetes. The overloaded first majority attempt is preserved separately.

## Reproduce

```powershell
.\mvnw.cmd -B clean verify
docker build --build-arg MAVEN_GOALS=verify -f infra/docker/Dockerfile -t distributed-kv:local .
./scripts/fault-test.ps1 -Project distributed-kv-evidence -Monitoring -Keep
./scripts/kubernetes-demo.ps1
./scripts/kubernetes-fault-test.ps1 -UpgradeRollback
./scripts/kubernetes-policy-test.ps1
```

See [final evidence](../evidence/FINAL.md) for output files, the [benchmark report](../../benchmarks/reports/LOCAL.md) for exact workload commands, and the [acceptance matrix](../evidence/ACCEPTANCE.md) for remaining gaps.

## Remaining checks and limitations

The local kind CNI passed connectivity for both probe pods, so deny-policy enforcement needs a capable CNI. Hosted CI is pending publication approval. Terraform is provider-gated and no cloud rollout was attempted. JVM DNS, disk response, wall-clock TTL and a single durable leader remain operational dependencies. Independent machine and availability zone failures, group restore and prolonged Kubernetes startup replay require additional environments or tests.

Source milestones are `8f7ebd5` and `6923dc6`. The release evidence and technical audit are stored in the local Git history. The [interview guide](../interview.md) covers practical walkthroughs for the failure, recovery and platform sections.
## Publication follow-up

The prior baseline was published to GitHub `main` at `36d6847`; its hosted Java workflow passed. The follow-up adds a read-only loopback state snapshot, worker/WAL/lock/peer timing metrics, a static sharded client, and an optional loopback gRPC gateway.

The expanded local fault run verifies matching committed and applied indexes and state digests on all three nodes, PVC continuity, a completed SIGTERM drain, Helm rollback, and retry after deliberate loss of both followers. The isolated kind policy-controller trial exposed a Docker Desktop netfilter limitation. The policy evidence records that trial and the separate Calico verification.

The 64-client diagnostic confirms substantial worker admission pressure under some runs, with short-run throughput variability in the majority path. Keep the first failed run as evidence. The cloud report documents free-tier candidates, sizing, charges and rollback while provider selection remains open. [Release report](../evidence/FINAL.md) · [Final benchmarks](../../benchmarks/reports/FINAL_BENCHMARK_REPORT.md) · [Cloud feasibility](../cloud-deployment.md)

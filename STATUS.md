# DistributedKV status

| Feature | Status | Evidence |
| --- | --- | --- |
| Java 21 clean build, TCP, NIO and bounded workers | VERIFIED | [Java 21 tests](docs/evidence/java21-tests.txt) |
| Concurrent binary store, TTL, LRU, LFU and virtual-node hashing | VERIFIED | [Algorithm audit](docs/algorithms.md) and [unit evidence](docs/evidence/windows-tests.txt) |
| WAL, committed-state replay and persistent request deduplication | VERIFIED | [Java tests](docs/evidence/java21-tests.txt) and [durability contract](docs/durability.md) |
| Fixed-leader majority replication, heartbeat, quorum loss and catch-up | VERIFIED | [Cluster tests](docs/evidence/java21-tests.txt) and [Compose faults](docs/evidence/compose-run.txt) |
| Compose and Prometheus/Grafana | VERIFIED | [Container run](docs/evidence/compose-run.txt) and [live queries](docs/evidence/monitoring-queries.txt) |
| Kubernetes manifests, Helm, three stable pod identities and per-replica WAL PVCs | VERIFIED | [Local kind workload](docs/evidence/kubernetes-run.txt) and [pod fault test](docs/evidence/kubernetes-faults.txt) |
| Kubernetes NetworkPolicies | PARTIAL | [Enforcement probe](docs/evidence/kubernetes-policy.txt) and [local cluster runbook](docs/kubernetes.md) |
| Quiesced WAL backup and isolated restore | VERIFIED | [Backup and restore smoke test](docs/evidence/backup-run.txt) |
| Local benchmark and hash distribution | VERIFIED | [Measured performance](benchmarks/reports/LOCAL.md) |
| GitHub Actions | IMPLEMENTED_NOT_VERIFIED | [Workflow sources](.github/workflows) and local equivalents |
| Provider-specific Terraform and cloud deployment | DEFERRED | [Provider selection gate](infra/terraform/README.md) |
| gRPC, static sharding, consensus, leader election and compaction | DEFERRED | [Roadmap](docs/ROADMAP.md) and [fixed-leader rationale](docs/ADRs/0001-fixed-leader.md) |

See the [acceptance matrix](docs/evidence/ACCEPTANCE.md), [final evidence](docs/evidence/FINAL.md) and [Day 2 verification handoff](docs/handoff/DAY_2.md).

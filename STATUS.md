# DistributedKV status

| Feature | Status | Evidence |
| --- | --- | --- |
| Java 21 clean build, TCP, NIO and bounded workers | VERIFIED | [Release tests](docs/evidence/release-tests.txt) |
| Concurrent binary store, TTL, LRU, LFU and virtual-node hashing | VERIFIED | [Algorithm audit](docs/algorithms.md) and [unit evidence](docs/evidence/windows-tests.txt) |
| WAL, committed-state replay and persistent request deduplication | VERIFIED | [Java tests](docs/evidence/java21-tests.txt) and [durability contract](docs/durability.md) |
| Fixed-leader majority replication, heartbeat, quorum loss and catch-up | VERIFIED | [Release tests](docs/evidence/release-tests.txt), [Compose](docs/evidence/release-compose.txt) and [pod recovery](docs/evidence/release-kubernetes.txt) |
| Compose and Prometheus/Grafana | VERIFIED | [Container run](docs/evidence/release-compose.txt) and [live queries](docs/evidence/release-observability.txt) |
| Kubernetes identities, PVC, safe quorum loss, SIGTERM and Helm rollback | VERIFIED | [Controlled failures and converged hashes](docs/evidence/release-kubernetes.txt) |
| Kubernetes NetworkPolicies on isolated Calico kind | VERIFIED | [Release policy evidence](docs/evidence/release-policy.txt) |
| Quiesced WAL backup and isolated restore | VERIFIED | [Backup and restore smoke test](docs/evidence/backup-run.txt) |
| Local benchmark and hash distribution | VERIFIED | [Final benchmark analysis](benchmarks/reports/FINAL_BENCHMARK_REPORT.md) |
| Static shard CLI with independent durable owners | VERIFIED | [Routing demo and limitations](docs/sharding.md) |
| Optional loopback gRPC gateway | VERIFIED | [Adapter and tests](docs/grpc.md) |
| Hosted CI | VERIFIED | [Baseline Java run](https://github.com/punith26006/DistributedKV/actions/runs/51261066151) and [release checks](https://github.com/punith26006/DistributedKV/actions) |
| Cloud feasibility and provider-specific Terraform | PARTIAL | [Feasibility](docs/cloud-deployment.md) and [provider selection gate](infra/terraform/README.md) |
| Consensus, leader election, dynamic shard migration and compaction | DEFERRED | [Fixed-leader rationale](docs/ADRs/0001-fixed-leader.md) |

The final local candidate verified 28 tests, strict standalone backup/restore, optional loopback gRPC TLS, and a repeat of the Calico recovery drill. The 64-slot default client queue eliminated queue rejection in the controlled 64-client standalone WAL runs, with higher p99 latency. The native TCP and peer channels remain plaintext. The published `d30512a` checks are green. Publication and hosted verification of the local candidate require approval.

See the [consolidated acceptance matrix](docs/evidence/CONSOLIDATED_ACCEPTANCE.md), [final release audit](docs/evidence/FINAL_RELEASE_AUDIT.md) and [completion handoff](docs/handoff/PROJECT_COMPLETION.md).

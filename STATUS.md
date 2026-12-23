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

The published `6357298` baseline passed all four hosted checks. The local candidate adds opt-in native client TLS and replica mTLS and a reproducible fenced cluster restore. The 64-slot client queue eliminated rejections in the earlier controlled 64-client workload at a higher p99. Publication and hosted verification of the candidate require approval. [Transport configuration](docs/transport-security.md)

The candidate verified **39 of 41 mandatory checks**, with 31 passing tests per runtime, mounted TLS identities through pod recreation, and a 30-minute encrypted soak with eight fault drills and a matching post-restart digest. Independent security assessment and physical hardware fault validation are the two partial mandatory outcomes. [Candidate evidence](docs/evidence/TRANSPORT_AND_RELIABILITY.md)

See the [consolidated acceptance matrix](docs/evidence/CONSOLIDATED_ACCEPTANCE.md), [final release audit](docs/evidence/FINAL_RELEASE_AUDIT.md) and [completion handoff](docs/handoff/PROJECT_COMPLETION.md).

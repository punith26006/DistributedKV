# DistributedKV release evidence

- **Verification date** December 23, 2026 IST
- **Release scope** local Java, Docker Compose and single-host kind
- **Additional project spend** ₹0

| Verification | Actual outcome | Evidence |
| --- | --- | --- |
| Windows build and Java 21 build | 12 unit and 10 integration tests each, zero failures, errors or skips | [Windows](windows-tests.txt), [Java 21](java21-tests.txt), [individual cases](java-test-cases.csv) |
| Clean clone | Maven Wrapper build and integration suite from a separate local clone | [Clean clone](clean-clone.txt) |
| Protocol and concurrency | Fragmentation, binary safety, bounded frame lengths, backpressure, slow input and 16 concurrent clients | [Integration suite](java21-tests.txt) |
| WAL and process failures | Torn suffix, corruption, force failure, recovery before and after commit, and durable retry | [Unit and process tests](java21-tests.txt), [durability contract](../durability.md) |
| Replication | Fixed majority, rejected bogus peers, duplicate and conflicting log entries, catch-up across batches, quorum loss and matching indexes/digests | [Cluster suite](java21-tests.txt) |
| Compose | One-follower majority, two-follower loss, pending invisibility, leader recreation and persisted retry | [Compose runtime](compose-run.txt) |
| Monitoring | Three live Prometheus targets, measured counter increase, six provisioned dashboards and live histogram queries | [Compose runtime](compose-run.txt), [live queries](monitoring-queries.txt) |
| Kubernetes and Helm | Local three-pod StatefulSet, API admission, bound PVCs, ordinal recovery with original PVCs and an upgrade/rollback | [Deployment](kubernetes-run.txt), [fault run](kubernetes-faults.txt), [chart overrides](helm-values.txt) |
| Kubernetes policy | The local CNI allowed the unlabeled probe. Policy enforcement remains partial | [Runtime policy probe](kubernetes-policy.txt) |
| Backup | SHA-256 verified copy, isolated restore, key and request index recovered | [Backup evidence](backup-run.txt) |
| Benchmarks | Run-level latency, throughput, errors, timeouts, CPU, heap and WAL bytes. The initial saturated run was retained | [Benchmark report](../../benchmarks/reports/LOCAL.md), [initial attempt](benchmark-first-attempt.txt) |
| Hosted CI | Four checked-in workflows. Local equivalents executed | [Workflows](../../.github/workflows) |
| Terraform | Provider and region selection is open | [Provider gate](../../infra/terraform/README.md) |

## Failure domains

The process suite killed isolated JVMs and restarted them on the same host. The container suite stopped and recreated individual Compose containers with named volumes. The pod suite recreated StatefulSet pods on one local kind worker and observed retained PVCs. Worker-node, independent physical machine, power-loss and zone fault tolerance require separate validation. The topology keeps one fixed writer through all these tests.

## Source and release audit

The local history begins with `8f7ebd5` for the engine and `6923dc6` for deployment and expanded verification. Follow-on commits contain documentation, evidence and release indexes. See the [acceptance matrix](ACCEPTANCE.md), [development attempts](initial-attempts.md), [security audit](../security.md), [algorithm audit](../algorithms.md) and [Git history scan](git-audit.txt).

The repository is configured for the supplied GitHub origin. Local work stayed on `main`. Hosted CI, publication and cloud resources are pending their respective approvals or prerequisites.

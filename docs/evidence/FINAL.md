# DistributedKV release evidence

For the latest local completion pass, see the [final release audit](FINAL_RELEASE_AUDIT.md) and [consolidated acceptance](CONSOLIDATED_ACCEPTANCE.md).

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

## Publication follow-up

The existing baseline was published to GitHub as `36d6847` and its hosted Java check succeeded. The follow-up retains the fixed leader and adds static routing, recovery diagnostics, and the optional gRPC transport. The core diagnostics and static routing started in `cc2b4b0`. The subsequent commits and the hosted runs are visible on the repository. [Baseline hosted run](https://github.com/punith26006/DistributedKV/actions/runs/51261066151) · [Published CI runs](https://github.com/punith26006/DistributedKV/actions)

| Follow-up check | Evidence and result |
| --- | --- |
| Core builds | 25 passing tests on Windows and in the pinned Java 21 container, with zero failures and skips. [Release tests](release-tests.txt) |
| Optional gRPC | Two tests cover shared request identity across TCP and gRPC, validation and a deadline with work in flight. The initial connection-startup timing failure is retained as a development attempt. [Release tests](release-tests.txt) |
| Pod recovery | The three replicas matched committed/applied index 2 and a state digest before and after pod recreation, a completed SIGTERM drain, and Helm upgrade/rollback. With both followers stopped, the leader retained index 2 and kept entry 3 invisible. After recovery all replicas applied index 3 and matched its digest. [Recovery transcript](release-kubernetes.txt) |
| Kubernetes NetworkPolicy | Calico blocked unapproved client and peer traffic. The approved write, peer-authentication check and all three approved Prometheus scrapes passed. [Policy transcript](release-policy.txt) |
| Compose and live monitoring | One-follower writes, two-follower quorum loss, leader recreation and retained volumes passed. Prometheus observed reads, writes, three live targets, latency percentiles, lag, indexes, storage, recovery, JVM memory and rejection metrics. Six Grafana dashboards were queried. [Compose](release-compose.txt) · [Live monitoring](release-observability.txt) |
| Benchmarks | All 117 historical samples were analyzed, with eight additional diagnostic trials. The 64-client tests observed large worker-rejection counts in some runs. They also recorded lock wait, WAL force duration and peer round-trip timing. [Final benchmark report](../../benchmarks/reports/FINAL_BENCHMARK_REPORT.md) |
| Scope and remaining work | A single-host demo retains one fixed writer, a bounded WAL and trusted plaintext database networking. TLS, independent host/zone fault tolerance, automatic leader election, migration and compaction require separate work. Provider-specific infrastructure awaits provider and region approval. [Security](../security.md) · [Cloud feasibility](../cloud-deployment.md) |

Complete verification, partial and deferred totals are in the [acceptance matrix](ACCEPTANCE.md). Project spending remains ₹0. No cloud infrastructure or billing changes were made.

At `9394c29`, hosted infrastructure validation passed and Java passed on retry after a Maven Wrapper download failure. The hosted Compose test timed out when its counter check compared samples across a leader restart. The corrected test waits for a post-restart leader scrape before measuring a write. The hosted kind job reached a Ready node and stopped at image import with a missing content digest. The workflow now imports only the locally built database image and lets Kubernetes pull the pinned-version Prometheus image for the policy test. [Java run](https://github.com/punith26006/DistributedKV/actions/runs/51283264658) · [Compose run](https://github.com/punith26006/DistributedKV/actions/runs/51283301948) · [Kubernetes run](https://github.com/punith26006/DistributedKV/actions/runs/51283309728) · [Infrastructure run](https://github.com/punith26006/DistributedKV/actions/runs/51283316868)

### Safe branch publication

```powershell
git status --short --branch
git ls-remote --heads origin
git push origin main
gh run list --repo punith26006/DistributedKV --branch main
```

Publication uses ordinary fast-forward-compatible pushes to the configured origin. Hosted workflow results correspond to specific commit SHAs. [Hosted checks](https://github.com/punith26006/DistributedKV/actions)

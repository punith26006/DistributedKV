# Final release audit

## Native TLS and reliability candidate

Published `6357298` remains the GitHub baseline and passed all four hosted workflows. The local candidate adds JSSE TLS on the existing selector, mutual replica identity verification, mounted credentials, fenced three-WAL restore, and sustained-workload evidence. The hosted workflows for these commits require publication approval. [Candidate test evidence and review](TRANSPORT_AND_RELIABILITY.md)

The local candidate passed 31 automated tests per runtime on Windows and Linux Java 21, with zero failures or skips. Compose verified both protected and default modes and live monitoring. The Calico TLS drill verified mounted identities, allowed and denied paths, peer plaintext rejection, three Prometheus targets, PVC reuse, Helm rollback and identical committed state after quorum restoration. [Runtime evidence](transport-runtime.txt)

Local acceptance is **39 of 41 mandatory checks verified**. V10 remains partial pending independent security review, and V12 remains partial pending independent hardware, storage-device and power-loss tests. Three of six optional checks are verified, and two outcomes require approval. The 30-minute encrypted run completed eight fault drills and 62,008 successful requests with zero unexpected errors or timeouts. A complete restart preserved committed index 12,325 and its state digest. [Consolidated acceptance](CONSOLIDATED_ACCEPTANCE.md) · [Soak measurements](TRANSPORT_AND_RELIABILITY.md)

The implementation and verification changes are in `bb7c7c5` for native TLS, `2a86115` for reproducible disaster restore and reliability drills, and `3a5ed8b` for the isolated Compose client fixture.

The candidate preserves all 1,344 original requirement IDs. The V14 review examined the former unresolved entries individually and routed physical and provider conditions to their owning checks. The locally verified functional and lifecycle criteria retain their scope. Independent security assessment and hardware failure testing still need external resources. [Legacy review](LEGACY_TRACE_REVIEW.md) · [Hardware validation plan](../hardware-validation.md)

## Earlier release audit from the d30512a baseline

Verification date December 23, 2026 IST. Published baseline `d30512a`. The follow-up is a local release candidate. The working environment used Windows with Temurin 25 compiling for Java 21, pinned Linux Temurin 21 under Docker, and a fresh single-node kind cluster with Calico. This work incurred ₹0.

| Local commit | Scope |
| --- | --- |
| `4835ef0` | Bounded admission tuning, queue telemetry and controlled trials |
| `e5e3327` | Quiesced WAL backup and restore validation |
| `6a23d27` | Optional loopback gRPC TLS |

## Engine and failure review

| Area | Inspection and observed result | Scope and remaining work |
| --- | --- | --- |
| Binary store, TTL, LRU and LFU | `Store` guards the hash map, expiration set, byte count and linked eviction buckets with the same lock. Unit tests cover expiry boundaries, access/frequency order, and capacity. Concurrent TCP clients see complete binary values at a shared key. | Durable TTL preserves physical capacity accounting and a deterministic committed digest. |
| TCP and admission | `Wire` validates body bounds before allocation. The selector owns its connection attachments, one frame dispatch per socket and output ordering. The queue full-path test exercises `UNAVAILABLE` and subsequent progress. The candidate adds bounded queue tuning and queue, worker, partial-write and GC measurements. | 64-client standalone saturation was addressed with capacity tuning. P99 grew from 118.0 to 145.8 ms. 128-client smoke still observed overload. Network link saturation and open-loop capacity remain outside the matched trial. [Controlled trials](PERFORMANCE_OPTIMIZATION.md) |
| Durable commit, deduplication and restart | `Database` serializes lookup, durable append, majority condition, durable commit and apply. `Wal` enforces ordered records and checksums. Injected force failure, a torn suffix, interior corruption, duplicate and conflicting UUIDs, and lost responses are tested. | A durable acknowledgement relies on the filesystem and device honoring force. No physical SSD failure or independent power-loss test. |
| Quorum and convergence | `ClusterIT` exercises delayed and unavailable peers, idempotent and conflicting appends, and multi-batch catch-up. The Compose and pod drills exercise isolated quorum loss and healing. The minority leader retains prior committed state and keeps the pending key invisible. Recovery compares applied and committed indexes and a digest across all three replicas. | One fixed active leader and one healthy WAL per identity are required. No safe promotion, independent host, worker-node or zone-failure guarantee. |
| Ports, resources and cleanup | NIO and HTTP have separate bounded executors. Metrics have fixed label sets. Cluster health exposes reachability separately from old committed reads. The JVM's graceful shutdown waits for in-flight handlers before closing the WAL. Local state hashes are exposed only on loopback. | Filesystem operations and DNS ultimately depend on the host. A stalled kernel I/O path can outlive the graceful termination budget. |
| Static shards and gRPC | Static routing chooses one deterministic WAL owner and never retries elsewhere. gRPC integration checks sharing a UUID with TCP, deadline, and validation. A generated certificate test validates trust and authority and verifies plaintext, wrong-name and untrusted-certificate clients do not reach the backend. | Raw TCP and replica transport remain plaintext. The loopback gRPC TLS option uses server authentication. Native TLS, peer mTLS, Kubernetes certificate mounts and online shard migration remain open. |
| Backup and restore | Backup/restore verify the outer SHA-256 and parse a quiesced WAL without repair. Manifest format 2 validates WAL version, owner and committed index. The isolated test compares the digest, reads the restored key, gets the original index on duplicate SET and rejects overwrite, a wrong index and corrupted records. | Format 1 remains readable for strictly consistent v1 WALs. Complete, fenced three-WAL disaster restoration remains a documented procedure awaiting a drill. |

## Runtime verification

The Maven suite contains **28 passing tests per runtime**, comprising 12 unit tests, 13 core integration tests and three gRPC tests. Windows and pinned Linux Java 21 ran the suite with zero failures, errors or skips. The standalone backup script is a separate passing smoke test. The shaded adapter build emits dependency overlap warnings and the encrypted RPC test passed.

The revised local image built successfully. The Compose project exercised independent WAL volumes, one-follower progress, loss of both followers, pending-state invisibility and leader recreation. Prometheus saw three live targets and a fresh post-restart leader write counter increase from 1 to 2. Grafana reported six provisioned dashboards. Independent live metrics for the original workloads are preserved in [release observability](release-observability.txt).

The isolated Kubernetes run verified Helm defaults against the raw manifest and Kubernetes server admission, then deployed with independent PVCs and headless DNS. Follower and leader recreation retained the original PVCs and the same digest at committed and applied index 2. A follower drained on SIGTERM. The cluster preserved the committed key through Helm upgrade and rollback. During the minority period the committed and applied indexes stayed at 2, the pending tail was at 3 and the pending key was invisible. When the followers returned, all three replicas reached committed and applied index 3 with the same digest. [Runtime excerpts](final-audit-runtime.txt)

## Hosted evidence for the 18 previously unverified rows

All four hosted workflows completed successfully on `d30512a`. This resolves the older CI-related flags for the published baseline and does not establish hosted execution of these local commits.

| Original IDs | Direct baseline evidence |
| --- | --- |
| M04.24, M36.37, M37.23, 41.E.7, 41.F.14, 41.G.17 | Four workflow outcomes associated with the exact published SHA. [Published workflow history](https://github.com/punith26006/DistributedKV/actions) |
| M26.02, M26.03, M26.04, M26.05, M26.06, M26.07 | Clean Java build, unit and integration tests, compiler `-Xlint:all -Werror`, source credential pattern check. [Java verification](https://github.com/punith26006/DistributedKV/actions/runs/51284468945) |
| M26.11, M26.12, 41.E.9 | Runtime persistence and fault coverage through core Java and the three-node Compose quorum/recreate check. [Compose and monitoring](https://github.com/punith26006/DistributedKV/actions/runs/51284513911) |
| M26.14, M26.18, 41.E.10 | Server-side manifest admission, Helm render/lint, pod recreation retaining PVCs, and measured Calico enforcement. [Kubernetes recovery](https://github.com/punith26006/DistributedKV/actions/runs/51284513805) · [Static infrastructure](https://github.com/punith26006/DistributedKV/actions/runs/51284513763) |

## Consolidation and open acceptance

The [consolidated matrix](CONSOLIDATED_ACCEPTANCE.md) tracks 41 mandatory outcomes, 35 verified and six partially verified, plus six optional outcomes and two approval-dependent outcomes. The original labels remain in the crosswalk with their individual statuses. The audited criteria cover WAL format and failure behavior, quorum and retry, runtime policy and shutdown, backup and the benchmark controls. Partial rows with section-level evidence retain their original scope. They span individual algorithm and architectural claims, telemetry variants, extended fault scenarios, workflow details, and lineage and documentation checks. Their underlying gaps include native transport security, independent safety review and failure domains, full-cluster restore, and prolonged replay and pressure testing.

Fixed-leader replication stays in use. A consensus change would need durable term/vote ordering, log matching and freshness, safe commit progression, stale-leader rejection and verified restart under partitions. No such implementation is included.

Cloud work is approval-dependent. OCI, Azure for Students and Google Cloud were evaluated from official terms, with a conditional OCI sizing and cost plan. No Terraform provider was selected or validated because there is no provider configuration, and no resources or billing changes were made. [Cloud readiness](../cloud-deployment.md)

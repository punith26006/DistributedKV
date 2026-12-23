# Consolidated acceptance

The [measurable checks CSV](consolidated-acceptance.csv) includes every associated original ID, implementation location, evidence and remaining work. The [original-ID crosswalk](consolidated-trace.csv) preserves each of the 1,344 labels, its prior status and its current disposition. The [legacy evidence index](acceptance.csv) remains available for historical reproduction.

Checks use one acceptance outcome per row. Section headings, repeated technology names and multiple descriptions of the same scope map to the corresponding check. An original partial or deferred entry keeps its status even when a narrower shared check passes. V14 reviews each former unresolved row individually and preserves the aggregate and gated conditions. The release audit identifies the underlying gaps and records the direct hosted evidence for all 18 formerly unverified rows.

| Scope | Checks | Verified | Partial | Deferred | Approval required |
| --- | ---: | ---: | ---: | ---: | ---: |
| Mandatory implementation | 24 | 24 | 0 | 0 | 0 |
| Mandatory verification | 17 | 15 | 2 | 0 | 0 |
| Optional advanced feature | 6 | 3 | 0 | 3 | 0 |
| Approval-dependent | 2 | 0 | 0 | 0 | 2 |

The original crosswalk preserves 1,344 IDs. It records 797 verified, 459 partial, 88 deferred and 0 implemented without verification.

## Mandatory implementation

| ID | Priority and feature | Status | Evidence and remaining work |
| --- | --- | --- | --- |
| I01 | P0 · Bounded concurrent binary store | VERIFIED | Local concurrency and configured byte/key bounds. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I02 | P0 · Binary TCP framing and ordered NIO exchange | VERIFIED | Loopback and isolated runtime coverage. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I03 | P0 · Bounded connections, worker admission and deadlines | VERIFIED | Sustained open-loop load has separate limits. [Evidence](PERFORMANCE_OPTIMIZATION.md) |
| I04 | P0 · TTL expiry at the configured boundary | VERIFIED | Durable TTL preserves physical capacity accounting. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I05 | P0 · LRU victim order | VERIFIED | Cache mode. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I06 | P0 · LFU with recency tie-break | VERIFIED | Cache mode. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I07 | P0 · Forced ordered WAL append and commit | VERIFIED | Filesystem force contract; no power-loss assertion. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I08 | P0 · Persistent request UUID and conflict handling | VERIFIED | Retention follows the bounded WAL. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I09 | P0 · Fixed-leader majority acceptance and read visibility | VERIFIED | One configured writer and three fixed identities. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I10 | P0 · Heartbeat and verified follower catch-up | VERIFIED | Detection leaves leadership unchanged. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I11 | P1 · Deterministic consistent-hash placement | VERIFIED | Dynamic movement is A04. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I12 | P1 · Isolated Compose topology | VERIFIED | One physical host. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I13 | P1 · Kubernetes identities, discovery and independent PVCs | VERIFIED | Provisioned on local kind. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I14 | P1 · Kubernetes probes, resources and disruption constraints | VERIFIED | Voluntary disruptions use a two-pod budget. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I15 | P1 · Kubernetes policy ingress, peer auth and approved scrape | VERIFIED | Requires enforcing CNI and trusted label administration. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I16 | P1 · Prometheus runtime metrics collection | VERIFIED | Local process, Compose and policy fixture. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I17 | P1 · Six provisioned Grafana dashboards | VERIFIED | Visual and historical dashboard coverage is scoped. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I18 | P0 · Quiesced backup manifest, strict validation and new-path restore | VERIFIED | Whole-cluster restore is V13. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I19 | P1 · Build and documented supported runtimes | VERIFIED | Java 21 and Windows; Arm64 runtime remains unverified. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I20 | P1 · Protocols, architecture and operator documentation | VERIFIED | Scope and reproduction recorded with feature evidence. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I21 | P2 · Technical audit, interview material and resume | VERIFIED | Interview material describes this implementation. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I22 | P1 · Scoped secret handling and private network exposure | VERIFIED | Raw database paths retain private plaintext transport. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I23 | P1 · Engineering handoff and meaningful release commits | VERIFIED | Approval governs publication. [Evidence](FINAL_RELEASE_AUDIT.md) |
| I24 | P0 · Native TCP and replication transport protection | VERIFIED | TLS 1.3 server authentication and replica mTLS; keep private networking and rotate mounted identities through coordinated restarts. [Evidence](TRANSPORT_AND_RELIABILITY.md) |

## Mandatory verification

| ID | Priority and feature | Status | Evidence and remaining work |
| --- | --- | --- | --- |
| V01 | P0 · Automated core build, compiler lint and runner execution | VERIFIED | New hosted run is G02. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V02 | P0 · Process restart and lost-response retry | VERIFIED | Isolated local JVM. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V03 | P0 · Torn WAL, committed corruption and failed force | VERIFIED | Deterministic failure injection; hardware failure is V12. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V04 | P0 · Peer delay, conflicting entries, quorum loss and convergence | VERIFIED | Local controlled peers and tested partitions. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V05 | P1 · Compose lifecycle, quorum and monitoring integration | VERIFIED | Single host. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V06 | P1 · Helm lint, raw parity and API admission | VERIFIED | Local API and default chart values. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V07 | P0 · Pod restart, original PVCs, quorum restoration and digest | VERIFIED | Pod and container failure scope. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V08 | P1 · Helm upgrade and rollback preserve committed state | VERIFIED | Compatible image and WAL; no cross-version migration. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V09 | P1 · Controlled benchmark, performance counters and historical analysis | VERIFIED | Two repetitions per queue and tested client count. [Evidence](PERFORMANCE_OPTIMIZATION.md) |
| V10 | P1 · Independent external audit and security load coverage | PARTIAL | Local defensive review completed; independent external audit and wider adversarial workload coverage remain open. [Evidence](TRANSPORT_AND_RELIABILITY.md) |
| V11 | P0 · Isolated backup restore, digest, retry and invalid-file rejection | VERIFIED | Standalone WAL fixture. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V12 | P0 · Independent machines, storage and power-loss failure evidence | PARTIAL | Independent worker hosts, separate storage devices and controlled power loss require unavailable lab hardware. [Evidence](../hardware-validation.md) |
| V13 | P1 · Whole-cluster restore from a fenced backup set | VERIFIED | Fenced restore verified on three loopback replicas; physical disaster and independent device evidence is V12. [Evidence](TRANSPORT_AND_RELIABILITY.md) |
| V14 | P1 · Criterion-level legacy evidence and gate reconciliation | VERIFIED | All 32 former V14 unresolved rows reviewed; original aggregate and gated conditions retain their individual status. [Evidence](LEGACY_TRACE_REVIEW.md) |
| V15 | P1 · Hosted Java, Compose, kind and infrastructure checks at d30512a | VERIFIED | Published SHA only. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V16 | P1 · Calico allow/deny with actual traffic | VERIFIED | Local and baseline hosted kind. [Evidence](FINAL_RELEASE_AUDIT.md) |
| V17 | P1 · Long replay, storage pressure and extended lifecycle scenarios | VERIFIED | Bounded local replay, capacity and workload recovery; physical failure domains are V12. [Evidence](TRANSPORT_AND_RELIABILITY.md) |

## Optional advanced feature

| ID | Priority and feature | Status | Evidence and remaining work |
| --- | --- | --- | --- |
| A01 | P2 · Independent WALs for static shard owners | VERIFIED | Fixed ring, no fallback remapping. [Evidence](FINAL_RELEASE_AUDIT.md) |
| A02 | P2 · gRPC gateway with shared TCP operation semantics | VERIFIED | Loopback transport and bounded adapter. [Evidence](FINAL_RELEASE_AUDIT.md) |
| A03 | P2 · Safe consensus and automatic leader election | DEFERRED | Durable terms and votes, log freshness, fencing, partition and restart evidence. [Evidence](FINAL_RELEASE_AUDIT.md) |
| A04 | P2 · Online shard migration and live rebalancing | DEFERRED | Static routing only. [Evidence](FINAL_RELEASE_AUDIT.md) |
| A05 | P2 · WAL compaction, snapshots and other stretch features | DEFERRED | Preserve deduplication and commit recovery before implementing. [Evidence](FINAL_RELEASE_AUDIT.md) |
| A06 | P2 · gRPC TLS server identity and plaintext rejection | VERIFIED | Loopback listener, no client mTLS; raw backend can still be plaintext. [Evidence](FINAL_RELEASE_AUDIT.md) |

## Approval-dependent

| ID | Priority and feature | Status | Evidence and remaining work |
| --- | --- | --- | --- |
| G01 | P1 · Provider-specific Terraform and zero-cost deployment | APPROVAL_REQUIRED | Provider, region, capacity and provisioning approval. [Evidence](FINAL_RELEASE_AUDIT.md) |
| G02 | P1 · Publish new local commits and rerun all hosted workflows | APPROVAL_REQUIRED | Explicit approval to push these new commits. [Evidence](FINAL_RELEASE_AUDIT.md) |

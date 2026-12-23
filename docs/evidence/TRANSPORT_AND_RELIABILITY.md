# Native transport and reliability verification

The local candidate builds on published `6357298`. No hosted evidence is attributed to the candidate before publication. The release keeps the Java NIO selector architecture, fixed leader and existing WAL durability contract. [Transport configuration](../transport-security.md)

| Local regression | Observed result |
| --- | --- |
| Windows and pinned Linux Java 21 | 12 unit tests, 16 core integration tests and three gRPC tests passed per runtime. Zero failures, errors or skips. |
| Compose required TLS and legacy transport | Both modes passed independent WAL volumes, one-follower majority, quorum loss, leader recreation and stable retry index. Prometheus saw all three nodes and the leader's write count advanced after recreation. Grafana provisioned six dashboards. |
| Kubernetes TLS with Calico | The mounted identities passed client and replica validation. Calico allowed the tagged TLS client, blocked unapproved traffic and the follower rejected plaintext. Prometheus scraped all three nodes. Both pod recreations reused PVCs. Graceful SIGTERM shutdown and Helm upgrade/rollback passed. During quorum loss the committed/applied index stayed at 3 and the pending index 4 was invisible. All three replicas reconverged at index 4. |
| Infrastructure | Helm lint, default rendering parity, malformed TLS Secret-list rejection and server-side dry-run admission passed. Terraform remains provider-gated. |

The first cached-monitoring rerun followed an initial kind registry pull that took 109 seconds and exhausted the readiness window. The same assertions passed after the monitoring image was available locally. An overlapping Maven clean removed the mutable Compose CLI JAR during a deployment rerun. The harness now supports an explicit JAR path, and both Compose modes passed with the isolated candidate JAR. [Runtime excerpts](transport-runtime.txt)

## Transport and defensive review

The TLS integration checks a maximum-size encrypted value, trust and hostname validation, plaintext rejection, and the ability of an established session to make progress while new handshakes are at their cap. The replica integration rejects peers without certificates and wrong ordinals signed by the test CA. A correctly authenticated replica also needs the matching application token. The encrypted cluster drill verifies a majority when one follower is offline, the returning follower's catch-up, loss of both followers, preservation of committed state, and convergence after quorum returns.

The selector review found that immediate responses to already-decrypted frames needed a per-turn limit to preserve other connections' progress. The candidate limits this work, caps handshake tasks and pending sessions, enforces a handshake deadline, and counts admission rejections and incomplete handshakes separately. Existing network and storage suites exercise the parser and oversized lengths, malformed and slow clients, connection and worker bounds, duplicate UUIDs, WAL checksums, injected force failure, and socket cleanup. This is defensive testing of isolated local instances. V10 stays partial pending independent third-party review and wider load evidence.

## Restore and configured capacity

The repository's fenced restore drill validates exactly three copies and their ordinal owners, indexes and full entry histories before starting a restored group. It rejected an incomplete set, a stale WAL, a same-index divergent WAL and a duplicate owner. The restored group recovered the original digest at index 2, returned the original retry index and committed a new quorum write at index 3. [Backup and restore procedure](../backup-recovery.md)

The replay fixture committed 12,288 records to a 51,486,796-byte WAL, recovered values and an early request ID, and reproduced the digest after another restart. Both a configured 1 MiB WAL cap and a separate 1 MiB live-storage cap rejected further writes at index 31, preserved reads and reproduced the digest after restart. The fixture reserves a local free-space margin and never fills the physical disk.

## Bounded soak methodology

Each run used three isolated loopback nodes in one Windows JVM, four closed-loop clients with 100 ms pacing, an 80% read and 20% write mix, 64 prefilled keys and 512-byte values. The heap maximum was 192 MiB for the shared process and each replica's WAL was capped at 16 MiB. The plain baseline used the published application, while the candidate used TLS on client connections and mutual TLS for replication. The TLS soak set a 500 ms peer timeout. The observed latency numbers describe these runs with other local verification activity, and cannot isolate TLS cost.

The drill alternates follower restarts with removal and restoration of both followers. It checks that the minority does not advance its committed index, waits for matching replica snapshots, and restarts the entire isolated group after the workload to compare the final digest. Reported fault responses are expected ambiguous or unavailable writes during those controlled intervals. The completed index includes prefill and operations that could complete after an ambiguous response. Metrics are sampled about every five seconds outside longer drill intervals. Heap and GC are measured for the shared process. Pool, connection, WAL and lag observations come from the leader. Latency windows include successful operations only.

| Measurement | Published plaintext baseline | Native TLS and replica mTLS candidate |
| --- | ---: | ---: |
| Runtime and completed fault drills | 30 min, 8 | 30 min, 8 |
| Successful reads and writes | 49,818 and 12,227 | 49,752 and 12,256 |
| Expected fault responses | 183 (0.294%) | 140 (0.225%) |
| Unexpected errors and timeouts | 0 and 0 | 0 and 0 |
| Median sampled-window p50 / p95 / p99 | 0.595 / 38.278 / 84.441 ms | 0.639 / 35.875 / 70.576 ms |
| Peak active client connections / queued requests | 4 / 1 | 4 / 0 |
| Client worker rejections | 0 | 0 |
| Peak shared JVM heap | 31.07 MiB | 30.23 MiB |
| Median heap, first and last five-minute windows | 18.42 and 22.61 MiB | 20.05 and 22.64 MiB |
| GC collections and collection time | 126 and 1.130 s | 1,312 and 3.084 s |
| Peak leader WAL | 7,524,575 bytes | 7,541,097 bytes |
| Peak observed lag, follower 1 / follower 2 | 1 / 64 entries | 1 / 50 entries |
| Committed index before and after the full restart | 12,298 | 12,325 |

Both runs converged after each fault and preserved their committed index and digest after the full restart. The sampled TLS client listener had zero handshake-admission rejections and zero incomplete handshakes during the soak. The separate admission test exercised its cap and timeout. [Plaintext samples](../../benchmarks/raw/soak-published-plain.csv) · [TLS samples](../../benchmarks/raw/soak-candidate-tls.csv) · [Pass summaries](transport-runtime.txt)

## Evidence boundaries

V12 requires an independent physical fixture. The process, container and pod tests have one underlying hardware failure domain. [Independent hardware validation plan](../hardware-validation.md)

The 1,344 original IDs remain in the trace. The V14 review evaluated each of its 32 former unresolved entries and routed the provider and physical worker cases to their corresponding gates. The three legacy aggregate assertions retain partial scope. [Legacy evidence review](LEGACY_TRACE_REVIEW.md)

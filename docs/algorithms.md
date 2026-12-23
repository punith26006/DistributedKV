# Technical algorithm audit

Let `n` be stored keys, `t` scheduled expirations, `r` total virtual nodes, `c` colliding virtual nodes and `m` WAL mutations. Length costs count the relevant binary key, value or record bytes.

| Concept | Implementation and ownership | Complexity and trade-off | Verification |
| --- | --- | --- | --- |
| Binary hash map | Custom `Store.Key` and `Store.put/get` over JDK `HashMap` | Expected O(1) map operation, plus key hashing and value copy. O(n) entry metadata. A shared write lock keeps map and indexes atomic. | `StoreTest` and `NetworkIT` |
| Doubly linked LRU | Custom `Bucket.add/remove` and `Store.touch` | O(1) movement or next victim with O(n) metadata. TTL index changes add O(log t). A byte-limited insert can remove multiple victims. | `StoreTest.lruUsesAccessOrderingAndUpdates` |
| LFU frequency buckets | Custom ordered bucket list and per-frequency recency lists in `Store.touch`, `firstBucket` and `prune` | O(1) promotion with at most one adjacent bucket insertion, and O(1) minimum victim. O(n) metadata. Ties favor the least recent key. Frequencies saturate at a long bound. | `StoreTest.lfuUsesFrequencyThenRecency` |
| TTL scheduler | JDK `TreeSet` and custom expiry logic in `Store.expireLocked` | O(log t) insertion/removal, O(t) retained schedules. Maintenance limits work per pass. One deadline per key avoids stale-heap buildup. | `StoreTest.expirationBoundariesAndIndexedOverwrite` |
| Virtual-node ring | Custom `HashRing` over JDK `TreeMap` and `TreeSet` | O(log r) ceiling lookup plus hash length and collision access. Add/remove is O(v(log r + log c)) for v virtual nodes. Space O(r). | `HashRingTest` prints distribution and remapping evidence |
| Deduplication | JDK map of UUID to durable index, `Wal.requestIndex` and `Database.mutate` | Expected O(1) index lookup plus an O(record bytes) disk verification for retries. Space O(m) with explicit lifetime and cap. | `NetworkIT.abruptlyKilledProcessPreservesAcknowledgedAndLostResponseMutations` |
| Bytes and checksums | JDK `CRC32C` in `Wal.record/persist` | O(record bytes). Detects accidental corruption. Each force may stall on the storage subsystem. | `WalTest` validates torn truncation, complete corruption and failed force |
| Concurrent publication | JDK `ReentrantReadWriteLock` in `Store` and `ReentrantLock` in `Database` | Durable reads are shared. Mutations are serialized. Ordered locking protects resource updates without a concurrent hash map alone. | `StoreTest` and `NetworkIT` contention |
| Worker queues | JDK `ThreadPoolExecutor`, `ArrayBlockingQueue` and `ConcurrentLinkedQueue` in `NioServer` | Fixed worker/queue bounds and at most one response per active request. Further work is backpressured or rejected. | `NetworkIT` connection and frame tests |
| NIO and TCP | Custom framing and selector state machine using JDK channels and selector | O(frame bytes), bounded buffers, fragmented read/write support. Socket operations remain separate from fsync. | `NetworkIT.fragmentedBinaryFramesOrderedResponsesAndLargeRoundTrip` |
| WAL and atomic visibility | Custom `Wal` format and `Database.apply` using JDK `FileChannel` | Replay O(WAL bytes), ordered commit visibility and disk flush per record. Durable state remains in memory after replay. | `WalTest`, `NetworkIT` and `ClusterIT` |
| Quorum and catch-up | Custom `Database.finishPending/replicate` | Majority ACK, one pending index and at most eight committed entries per catch-up pass. Serialized writes trade throughput for a simpler recovery state machine. | `ClusterIT` partition, recovery, duplicate peer and convergence tests |
| Failure detection | Custom monitor around authenticated STATUS and append witnesses | Fixed set of two peers and bounded per-RPC waits. Delay can cause suspicion. | `ClusterIT.delayedLiveFollowerTimesOutThenHealsWithoutDuplicateCommit` |
| JVM monitoring | JDK MXBeans with custom Prometheus text metrics | CPU counter, heap size, threads and bounded per-operation metrics. Prometheus computes rates and histogram quantiles. | Compose scrape and provisioning evidence |
| PVC and service discovery | Kubernetes StatefulSet, headless and fixed-leader Services, readiness, PVCs and Helm templates | Stable identity and persistence lifecycle are provided by Kubernetes. Database consensus is a separate concern. | Kubernetes evidence and acceptance matrix |

JVM synchronization, channels, CRC32C, DNS, collection containers and metrics primitives are standard library or platform capabilities. The custom implementations are the selector state machine, storage semantics, eviction policies, on-media format, replication, deduplication and ring placement. Semaphores, gRPC, Raft, data migration and cloud control-plane features are design discussion topics.

Practice answering the algorithm, OS, networking, database and system-design questions in the [interview guide](interview.md).

## Eviction order

```mermaid
flowchart LR
    MAP[Hash map] --> LRU[LRU list ordered by access]
    LRU --> LH[Head is least recently used]
    LRU --> LT[Tail is most recently used]
    MAP --> LFU[LFU buckets ordered by frequency]
    LFU --> B1[Minimum frequency]
    B1 --> B2[Next higher frequency]
    B1 --> BH[Head is oldest among equal-frequency entries]
    B2 --> BH2[Each bucket keeps its own recency list]
```
## Release additions

| Concept and implementation | Complexity and engineering trade-off | Evidence and interview prompt |
| --- | --- | --- |
| Client-side shard ownership in `StaticShardMap.read/owner` using the custom `HashRing` | For S shards and V virtual nodes per shard, space is O(SV) and lookup is O(key bytes + log(SV)), with a deterministic first owner at collisions. The static map permits independent WALs. Replacing it while data is live requires a migration contract. | `StaticShardIT`. What happens to a retry if the owner is unavailable or the map changes? |
| Committed-state inspection in `Database.tryCommittedSnapshot` and `Store.stateHash` | Index sampling and hashing occur within one mutation lock acquisition; SHA-256 serialization sorts K entries, giving O(K log K + key/value bytes) time and O(K) entry references. The HTTP route is read-only and loopback-only. | `NetworkIT` and the Kubernetes recovery probe. Why is an index alone insufficient to prove convergence? |
| Selector admission in `NioServer.read` and durable lock timing in `Database.lockForMutation` | The fixed-size executor applies immediate rejection at capacity; counters have bounded labels and O(1) updates. The fair lock serializes mutations to preserve deterministic WAL and follower ordering. | Queue regression and focused benchmark. How do you separate queue rejection from lock timeout and disk overhead? |
| Optional transport in `GrpcGateway.submit/forward` | Protobuf and HTTP/2 are library-provided. The adapter routes a bounded message to the existing TCP client, with O(message bytes) conversion and a fixed worker queue. A second transport shares the original commit and deduplication semantics. | `GrpcGatewayTest`. Why can a timed-out write still be committed? |

## Final audit additions

`NioServer.read` records queue dwell and worker time using monotonic clocks and `LongAdder` counters. Inserting a request into the bounded array queue is O(1), and queued work occupies O(Q) slots plus bounded frame allocations. `Wal.inspect` reuses startup replay validation in strict, read-only mode. It scans O(W) WAL bytes and holds O(N) index and request-ID entries for N log records. [Performance evidence](evidence/PERFORMANCE_OPTIMIZATION.md) · [Release audit](evidence/FINAL_RELEASE_AUDIT.md)

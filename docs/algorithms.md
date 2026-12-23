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

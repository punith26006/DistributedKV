# Technical interview preparation

## 90-second introduction

DistributedKV is a Java 21 database with a binary TCP protocol, a concurrent binary key-value engine and three operating modes. I implemented a checksummed WAL, bounded NIO networking, TTL, and custom LRU and LFU cache eviction. In the fixed-leader cluster, a write succeeds after the leader durably records the entry, a follower confirms its own durable copy, and the leader records and applies the commit. The same UUID can retry an ambiguous write without creating a duplicate mutation. I tested abrupt process termination, quorum loss, replica catch-up and state convergence, and configured persistent Docker and Kubernetes deployments with metrics in Prometheus and Grafana. The benchmark records end-to-end throughput and percentiles under different durability modes.

## Five-minute technical walkthrough

1. Trace one binary SET through `Wire`, `NioServer` and `Database.client`. Point to frame validation, bounded queueing and the selector-to-worker handoff.
2. Walk through `Wal.append`, `Database.finishPending`, the follower APPEND acknowledgement, `Wal.commit` and `Database.apply`. Describe the three indexes.
3. Explain how a lost response or quorum loss leaves one recoverable request ID. Show the corresponding assertion in `ClusterIT` or `NetworkIT`.
4. Compare cache eviction with durable capacity rejection. Show the measured hash-ring distribution, endpoint metrics and the benchmark report.

## Ten-minute systems design explanation

Start with the failure model and the durable write acknowledgement boundary. Draw the single fixed leader and its two independent WALs. Explain storage and networking bounds, the separation of append/commit/apply and how logical expiration avoids follower clock divergence. Describe the healthy, one-follower-down and no-quorum cases, then cover lost-response and crash recovery. Walk from the headless Kubernetes Service through per-ordinal PVCs to readiness and liveness. Finish with the benchmark setup, the limitations of one physical host, and how TLS, log compaction or consensus would change the design and test obligations.

## Storage and algorithms

### 1. How is a binary key represented?

Store.Key retains a private byte array and a cached Arrays.hashCode value. Equality compares bytes, so keys with zero bytes or invalid UTF-8 work.

### 2. Why keep a single expiry item per key?

Removing the old TreeSet item during overwrite keeps the index proportional to live TTL keys. A lazy heap with stale entries would need a separate compaction policy.

### 3. When does the TTL boundary trigger?

A key is expired when the clock reaches its absolute deadline. StoreTest exercises immediately before and at that deadline with an injected clock.

### 4. What changes when SET removes a TTL?

The old scheduler entry is removed and the replacement has expiry zero. Durable replay restores the same expiry choice.

### 5. How does LRU find its next victim?

A hash map finds the node and an intrusive doubly linked list maintains access order. Touch moves the node to the tail and the head is the next victim.

### 6. How does LFU handle ties?

The minimum frequency bucket contains eligible victims. Its head is the least recently touched key at that frequency.

### 7. Why use ordered frequency buckets instead of scanning frequencies?

A hit can only increase frequency by one, so its new bucket is adjacent or can be inserted there. The first existing bucket always gives the minimum.

### 8. What is the complexity of a cache write?

Map and eviction-list operations are expected O(1) each. Scheduling a TTL costs O(log n), and a large update may remove several victims to meet the byte budget.

### 9. Why do durable modes keep expired bytes?

TTL visibility is evaluated on the leader. A follower's clock cannot independently mutate its physical committed state, so an explicit overwrite or delete still controls storage reclamation.

### 10. What happens when a single value exceeds the storage cap?

Store.put returns false before evicting anything. Durable mode checks capacity before appending a new mutation.

### 11. How do virtual nodes improve placement?

Each physical member owns many ring locations, which divides its ownership across the hash space. The measured test compares 20,000 placements and the change after one member is added.

### 12. What happens on a ring hash collision?

The ring keeps an ordered collection of virtual nodes at that position. Node identity and slot give stable tie breaking, and removal leaves other colliding entries reachable.

### 13. What does clockwise wraparound mean?

TreeMap.ceilingEntry finds the first position at or above the key's unsigned hash. If there is no such entry, firstEntry supplies the owner.

## Java concurrency, OS and networking

### 14. Why use a read-write lock in Store?

Durable lookups can share the read side. Mutation and scheduler changes need the write side because they update multiple structures atomically.

### 15. Why do cache hits require the write lock?

Reordering LRU or moving a node between LFU buckets mutates the policy state. The lookup and touch must be one synchronized operation.

### 16. What prevents torn values under contention?

A write installs one immutable entry under the write lock. The read lock observes a complete entry and the returned bytes are copied.

### 17. What is the lock order?

The database mutation lock can acquire the store lock. Maintenance finishes its standalone expiry access before trying the mutation lock, so it avoids the reverse order.

### 18. Which concurrency primitives come from Java?

ReentrantReadWriteLock, ReentrantLock, bounded executor queues, concurrent completion queues, atomic counters and selectors all come from the standard library.

### 19. What publishes a worker response to the selector?

The worker offers a completion to a concurrent queue and wakes the selector, which applies the socket interest changes on its own thread.

### 20. How are connection limits enforced?

The selector counts accepted channels and closes arrivals beyond the configured cap. A frame cap bounds buffer allocation and the executor queue has a separate fixed limit.

### 21. How is backpressure applied within one socket?

The selector disables read interest while a request is queued, executing or returning its response. The operating system applies TCP backpressure when its receive window fills.

### 22. Why can a TCP message arrive in several reads?

TCP presents a byte stream and may split or combine sends. The server collects the four-byte length and the declared body independently.

### 23. How are partial writes handled?

Each connection retains the ByteBuffer position across writable events. The next request is enabled after the response buffer drains.

### 24. Why is fsync off the selector thread?

Forced writes may wait on the filesystem or device. Running them on bounded workers keeps the selector available for other sockets.

### 25. When do protocol deadlines start?

They begin on accept or after the previous response. A peer that trickles bytes cannot reset the active frame deadline with each small packet.

### 26. Why does a client discard a failed connection?

A timeout can leave unread bytes or a partial response in the stream. A new connection lets the client retry the same UUID against a clean framing state.

### 27. What does graceful shutdown drain?

The server stops new requests, finishes active WAL work, attempts to flush queued replies, and closes the file channel after workers and maintenance stop.

## WAL, recovery and replication

### 28. What is the difference between appended and committed?

An entry records an intent at an index. A separately forced commit marks the intent eligible for apply. Reads use applied state.

### 29. Why are there two forced writes in standalone mode?

Forcing the entry protects its payload. Forcing the commit separately preserves the visibility decision across restart.

### 30. What is the checksum boundary?

CRC32C covers the version, record type, log index and payload. A magic value and complemented length check the record header.

### 31. How do you distinguish a torn tail from complete corruption?

A short final header or a valid header with incomplete bytes is a torn suffix. A complete record with an invalid checksum stops startup.

### 32. Why retain the pending entry after restart?

It can already have reached a follower. Keeping its identity and payload prevents a different mutation from reusing the same log slot.

### 33. What if FileChannel.force throws on commit?

The node disables itself and returns an ambiguous outcome. A subsequent startup replays whatever complete, verified records survived, then the client retries the same UUID.

### 34. What does a WAL file lock protect?

It stops cooperating processes from writing the same file. The separate operational invariant is one active process per logical node identity.

### 35. How is recovery memory bounded?

The scanner reads one bounded record at a time. The entry offsets, UUID index, physical keys and accounted value bytes each have configured caps.

### 36. What does majority mean here?

For three fixed members the leader supplies one forced copy and one follower supplies the second. The leader then forces the commit and applies before acknowledging.

### 37. What if a follower misses the commit message?

It can have a durable uncommitted entry. The fixed leader sends the recorded commit during catch-up, after checking the follower's rightmost entry.

### 38. How do followers handle duplicate APPEND?

An existing index is acknowledged only when the decoded mutation is identical. A different payload at that index is a conflict.

### 39. How does the leader catch up a restarted follower?

It compares last and committed indexes, validates the existing tip and sends a bounded batch of missing mutations and commits each round.

### 40. Why serialize one pending mutation?

One slot makes the commit prefix explicit and prevents overtaking. It simplifies crash recovery at the cost of write parallelism.

### 41. What does UNKNOWN communicate?

The operation reached a point where final success cannot be determined by the caller. It might complete during a retry or a background recovery pass.

### 42. How does retry deduplication survive restart?

WAL replay reconstructs a UUID-to-index map and the original entry is decoded to compare the retried operation, key, value and relative TTL.

### 43. Is a duplicate DELETE special?

DELETE always records one durable mutation, including an absent key. A retry with the same UUID returns that DELETE's original index.

### 44. How do you check data convergence?

ClusterIT compares applied and committed indexes and computes an ordered digest of physical keys, values and expiry timestamps on each replica.

### 45. What is the expected behavior under loss of quorum?

A new write cannot receive a successful ACK. One ambiguous pending slot can remain, while direct requests can still serve earlier committed reads.

### 46. What does heartbeat success prove?

It proves a recent successful exchange with that peer. A durable append ACK is independently required for the next new mutation.

### 47. Can the system claim linearizability?

The implementation documents ordered committed leader reads and writes. A stronger formal claim would need to define response boundaries, TTL clock behavior and failure histories and prove those cases.

### 48. How would you explain CAP in this project?

During partition the system gives up successful writes without the required copies. Existing committed reads from the fixed leader have a separate, weaker availability rule.

### 49. How would automatically promoting a follower create split brain?

A timeout cannot distinguish a crashed leader from an isolated one. Without durable terms, quorum elections and leadership fencing, two writers could use the same log indexes.

### 50. What does Raft's log freshness check contribute?

Candidates with logs behind the voting member cannot win its vote. Raft combines this with persistent terms and its commit rules. DistributedKV uses a fixed leader.

### 51. What does a single-host three-node test establish?

It exercises independent process or pod lifecycles and logical replicas. The host, kernel, disk stack and physical failure domain are still shared.

## Cloud, observability and performance

### 52. What does StatefulSet give the database?

Stable pod identities, ordered rollout semantics and one PVC per ordinal. The application still defines who can write and what constitutes commit.

### 53. Why use parallel pod creation?

If leader readiness requires another replica and ordered creation waits for leader readiness, the follower might never start. Parallel creation removes that dependency.

### 54. Why publish headless DNS before readiness?

The leader needs to contact followers while services are forming. The separate client Service can wait for the fixed leader's readiness.

### 55. How are startup, liveness and readiness different?

Startup gives WAL recovery time. Liveness checks service health. Readiness controls routing based on role and recent peer availability.

### 56. Why does a PDB not guarantee write availability?

A count of Ready pods does not require a particular ordinal. Two healthy followers can satisfy the budget while the fixed leader is absent.

### 57. What protects network traffic in Kubernetes?

The chart has ingress rules for fixed-leader peer traffic, labeled application clients and an optional Prometheus label. Egress is limited to peer and DNS rules. A supporting CNI enforces the policy.

### 58. How does non-root Docker execution help?

The image runs under UID 10001 with only the WAL path writable. Containers drop capabilities and Kubernetes also disables privilege escalation and applies seccomp.

### 59. How does a rolling update preserve the WAL?

The StatefulSet keeps the per-ordinal PVC. The new process reopens the original file and replays it. Rollback requires compatible WAL format and volumes.

### 60. Why does Terraform remain provider-gated?

VM and block-storage resources and prices vary by provider and region. The repository records service and security requirements without provisioning or estimating unsupported costs.

### 61. How would you detect an unhealthy replica in Prometheus?

Compare scrape up, node health, readiness and peer heartbeat with committed index and lag. A scrape failure and quorum loss can occur independently.

### 62. Why use histogram buckets for p99?

Prometheus can aggregate bucket counters before applying histogram_quantile. Averaging individual p99 values does not produce an overall p99.

### 63. How are high-cardinality metrics avoided?

Labels are bounded by operation, result code, node role and the two follower identities. Keys, UUIDs and credentials are excluded.

### 64. What does the benchmark actually measure?

A fixed-seed client generates a closed-loop GET/SET workload and records client-observed success latency, throughput, failures and timeouts. It also scrapes server heap, CPU time and WAL size.

### 65. Why warm up the workload before observing latency?

Connection work, JVM compilation and cache setup affect early operations. A warm-up interval limits, but does not eliminate, those effects in short local trials.

### 66. Why report diagnostics and percentiles with throughput?

Queueing and tail behavior can get worse even with more successful operations per second. Errors and timeouts would otherwise be hidden by a success-only latency distribution.

### 67. What limits write scaling in this implementation?

A single durable mutation lock, forced WAL operations and follower round trips serialize progress. Group commit, batched replication and verified compaction are possible future directions.

### 68. What limits active cache memory?

Key and byte budgets bound the map, and scheduler size follows expiring keys. A JVM heap limit must also account for temporary frame arrays, threads and indexes.

### 69. Why does replication not replace backup?

Corruption, deletion and operator mistakes can propagate or destroy several replicas. A verified quiesced copy supports independent recovery.

### 70. Why delay persistent sharding?

Deterministic placement is only one step. Safe sharding requires isolated storage, versioned routing, ownership fencing and verified migration.

### 71. What does secure peer transport still need?

The current protected network and bearer credential identify the fixed leader within a trust group. A broader deployment needs encrypted, authenticated transport and separate client authorization.

## Source walkthroughs

- Protocol and I/O — `Wire.decodeRequest`, `NioServer.read`, `NioServer.write` and `Client.send`.
- Storage and algorithms — `Store.put`, `Store.touch`, `Store.expireLocked` and `HashRing.owner`.
- Persistence and replication — `Wal.open`, `Wal.persist`, `Database.finishPending`, `Database.replicate`.
- Evidence — `NetworkIT`, `ClusterIT`, `WalTest`, `scripts/fault-test.ps1` and the acceptance matrix.
## Release follow-up questions

**Why did a 64-client benchmark show more failures than requests reaching the application handler?** The TCP pool rejects submissions at its admission boundary. Its worker-rejection counter and the handler status counters measure different stages. Counters sampled around a run can also include warm-up.

**How do two replicas with the same index prove that they applied the same mutations?** During a controlled quiet point, compare committed and applied indexes and a digest over a canonical key, value and expiry serialization. The recovery script compares all three snapshots before and after the tested fault.

**What happens when the owner of a static shard is offline?** The client reports the selected owner and its transport failure. A fallback owner could accept the same request ID in a separate WAL, so the static client keeps ownership fixed.

**How do you verify that a Kubernetes NetworkPolicy matters?** Run one allowed client and one unapproved client against the same healthy service and require different outcomes. Check the dataplane and repeat with in-cluster monitoring and peer traffic.

**Does the gRPC gateway change the durability boundary?** The gateway forwards to the established TCP backend. The database still decides WAL, quorum, commit and apply, and caller-provided request IDs survive a retry through either transport.

## Final verification discussion

**Why did increasing the queue remove the 64-client errors without raising throughput?** At 12 active workers and 32 queued requests, admission rejected bursts before entering the database. A 64-slot queue absorbed the tested burst and increased waiting time. Durability still serialized mutations and forced WAL records, so throughput stayed in the same range.

**Why use a strict validator for backup but allow a torn suffix during crash recovery?** A quiesced copy should consist of complete committed records. Runtime recovery has to distinguish an incomplete tail from corrupt committed data. The backup check rejects even an incomplete tail because the copy is supposed to represent a clean stop and the manifest must agree with the WAL.

# DistributedKV — Cloud-Native Replicated Key-Value Database

- Built a concurrent Java 21 binary key-value engine with bounded selector-based TCP networking, TTL, custom LRU/LFU eviction and virtual-node consistent hashing for static shard routing.
- Implemented CRC32C write-ahead logging, majority-durable fixed-leader replication and persistent UUID deduplication. Passed 25 core tests covering crash recovery, quorum loss, catch-up and committed-state convergence.
- Deployed three local Kubernetes replicas with independent WAL PVCs, verified Helm rollback and PVC-backed recovery, and provisioned six Grafana dashboards. Measured a median 563 successful ops/s and a 178 ms median run-level p99 with eight clients and a 95% read workload through kind port-forward.

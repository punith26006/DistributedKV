# DistributedKV — Cloud-Native Replicated Key-Value Database

- Built a Java 21 binary key-value engine with bounded selector-based TCP networking, concurrent storage, TTL expiration, custom LRU and LFU caches, and virtual-node consistent hashing.
- Implemented CRC32C write-ahead logging, majority-durable fixed-leader replication, persistent UUID deduplication and follower catch-up, verified through 22 Java tests spanning process crashes, quorum loss and state convergence.
- Deployed three local Kubernetes StatefulSet replicas with independent WAL PVCs and verified pod recovery and Helm rollback. Provisioned six Grafana dashboards, added GitHub Actions workflows, and measured p50, p95 and p99 across four deployment modes.

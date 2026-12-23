# Observability

```mermaid
flowchart LR
    C[Real TCP workload] --> D[Database nodes]
    D --> H[/metrics HTTP endpoint/]
    H --> P[Prometheus scrape and time-series store]
    P --> G[Six provisioned Grafana dashboards]
```

The server emits Prometheus text exposition. Labels use fixed command, status, role and follower identity sets. Client keys, UUIDs, values and credentials never appear in metric labels. Metrics show worker execution and queue occupancy separately. The request histogram starts at handler dispatch. Socket queueing, malformed frames and disconnected sockets can be studied with the client benchmark and network tests.

| Metric group | Series and interpretation |
| --- | --- |
| Health | `kv_node_health`, `kv_node_ready`, `kv_node_role`, `kv_quorum_available` |
| Network and workers | `kv_active_connections`, `kv_active_requests`, `kv_client_worker_limit`, `kv_worker_queued_requests` |
| Throughput and errors | Rates of `kv_requests_total` by op and code. A normal GET miss is separate from errors. |
| p50, p95 and p99 | `histogram_quantile` over `rate(kv_request_duration_seconds_bucket[1m])` aggregated by bucket and op |
| Replication | `kv_peer_heartbeat_up`, `kv_replication_lag_entries`, `kv_committed_index`, `kv_applied_index` |
| Storage | `kv_wal_bytes`, `kv_storage_bytes`, `kv_storage_limit_bytes`, `kv_storage_entries` |
| Recovery | `kv_recovery_duration_seconds` and most recent completed `kv_peer_catchup_duration_seconds` |
| Cache and retry | `kv_ttl_expirations_total`, `kv_lru_evictions_total`, `kv_lfu_evictions_total`, `kv_deduplicated_requests_total` |
| JVM | Heap bytes and capacity, JVM thread count and process CPU time |

Compose provisions dashboards for cluster overview, read and write performance, replication, storage, recovery and JVM resources. `./scripts/fault-test.ps1 -Monitoring` tests three active Prometheus targets, runs a real write and checks for a higher counter. The script also queries Grafana’s provisioned dashboard list. The Kubernetes chart adds scrape annotations and an ingress rule for an existing Prometheus instance. The Compose monitoring services bind to loopback.

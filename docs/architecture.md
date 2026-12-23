# Architecture

```mermaid
flowchart LR
    Client[Java CLI or binary TCP client] --> Select[NIO selector]
    Select -->|One request per connection| Worker[Bounded client workers]
    Worker --> DB[Database command handler]
    DB --> Store[Concurrent in-memory committed state]
    DB --> WAL[Leader WAL and UUID index]
    DB --> F1[Follower 1 with own WAL]
    DB --> F2[Follower 2 with own WAL]
    Worker -->|Queue completion and wake| Select
    DB --> HTTP[Health and metrics endpoints]
    HTTP --> Prom[Prometheus]
    Prom --> Grafana[Grafana]
```

A selector owns socket registrations and connection buffers. It validates a frame, pauses reads, and dispatches one command to a bounded executor. The worker queues its response and wakes the selector. The selector writes the response across as many readiness events as necessary, then re-enables reads. The Java client uses `SocketChannel` and a selector for connect, write and read deadlines.

Durable mutations share one fair lock and one pending WAL slot. Both standalone and replicated nodes use `Store` and `Wal`. Cache mode uses `Store`. The fixed cluster copies the entire keyspace to each follower.

| Setting | Default or scope |
| --- | --- |
| `KV_MODE` | `durable`, `cache` or `cluster` |
| `KV_BIND` | `127.0.0.1`. Containers set `0.0.0.0` |
| `KV_CLIENT_PORT`, `KV_PEER_PORT`, `KV_HTTP_PORT` | `7411`, `7412`, `7413` |
| `KV_MAX_CONNECTIONS`, `KV_CLIENT_WORKERS` | 128 client connections and 12 workers, plus a 32-item worker queue |
| `KV_MAX_KEYS`, `KV_STORAGE_MIB` | 50,000 physical keys and 32 MiB of accounted storage |
| `KV_WAL_MIB`, `KV_WAL_ENTRIES` | 128 MiB and 200,000 mutation entries |
| `KV_EVICTION` | `KEEP` in durable modes. Cache supports `LRU`, `LFU` and `KEEP` |
| `KV_ID`, `KV_CLUSTER` | WAL owner includes mode, cluster and node ID |
| `KV_PEER_HOST_1`, `KV_PEER_HOST_2` | Fixed follower endpoints |
| `KV_PEER_TIMEOUT_MS`, `KV_HEARTBEAT_MS` | 300 ms per connect or RPC, 500 ms between maintenance passes |
| `KV_PEER_TOKEN_FILE`, `KV_PEER_TOKEN` | Peer credential supplied at runtime |

See [concurrency](concurrency.md), [storage engine](storage-engine.md) and [replication](replication.md).

## Bounded admission and maintenance

The TCP selector limits each connection to one in-flight frame and sends decoded work to a bounded executor. The default queue now holds 64 entries, with a separate 12-worker default and configurable queue capacity. Durable mutations still acquire the same lock and force the same WAL records before exposing state. The optional gRPC TLS endpoint is a loopback adapter over this engine. [Queue experiment](evidence/PERFORMANCE_OPTIMIZATION.md) · [Backup and restore](backup-recovery.md)

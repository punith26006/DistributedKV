# DistributedKV

DistributedKV is a Java 21 key-value database that implements a binary TCP protocol, a custom storage engine, and three-node replication with a fixed leader. It runs as an in-memory cache, a standalone durable database, or a replicated cluster.

## What it implements

- Binary keys and values, TTL expiration, and LRU and LFU cache eviction.
- Nonblocking Java NIO, bounded worker queues, and request deadlines.
- Checksummed write-ahead logs (WALs), crash recovery, and persistent request deduplication.
- Majority writes through a fixed leader, follower catch-up, and optional mutual TLS between replicas.
- An optional gRPC gateway and a static shard client for independently configured owners.

| Mode | Write behavior | Client endpoint |
| --- | --- | --- |
| `cache` | Keeps writes in memory, with optional LRU or LFU eviction | Local node |
| `durable` | Forces the entry and commit to a single WAL before acknowledging | Local node |
| `cluster` | Forces the entry on the leader and at least one follower, then forces the leader's commit before acknowledging | Fixed leader `distributed-kv-0` |

## Architecture

The diagram shows cluster mode. The Java CLI and optional gRPC adapter use the same binary TCP request path. Each replica has its own write-ahead log.

```mermaid
flowchart TB
    CLI["Java CLI or binary TCP client"] --> TCP
    GRPC["Optional gRPC gateway"] -->|Binary TCP| TCP

    subgraph Leader["Fixed leader · distributed-kv-0"]
        TCP["NIO TCP listener · 7411"] --> Workers["Bounded worker queue"]
        Workers --> Database["Command handler"]
        Database --> State["Committed in-memory state"]
        Database --> WAL["Leader WAL and request UUID index"]
    end

    Database <-->|Replication · 7412| Follower1["Follower 1 · independent WAL"]
    Database <-->|Replication · 7412| Follower2["Follower 2 · independent WAL"]

    Database -.-> Metrics["HTTP metrics · 7413 on all three nodes"]
    Follower1 -.-> Metrics
    Follower2 -.-> Metrics
    Metrics --> Prometheus["Prometheus"]
    Prometheus --> Grafana["Grafana"]
```

For a write, the leader forces its WAL entry and waits for a durable acknowledgement from at least one follower. It then forces the commit, applies the mutation, and replies to the client. Client connections can require TLS 1.3, and replication can require mutual TLS. [Request handling and storage](docs/architecture.md) · [Write and recovery sequence diagrams](docs/replication.md)

## Quick start

Use JDK 21 and Git. The Maven Wrapper downloads its pinned tools and dependencies on the first build. The core runtime uses the Java standard library.

```powershell
git clone https://github.com/punith26006/DistributedKV.git
cd DistributedKV
.\mvnw.cmd -B clean verify
```

On Linux and macOS, use `./mvnw -B clean verify`.

Start the standalone database on loopback.

```powershell
java -jar target/distributed-kv-0.1.0.jar server
```

In another terminal, run these commands.

```powershell
java -jar target/distributed-kv-0.1.0.jar client 127.0.0.1 7411 PING
java -jar target/distributed-kv-0.1.0.jar client 127.0.0.1 7411 SET profile hello 60000
java -jar target/distributed-kv-0.1.0.jar client 127.0.0.1 7411 GET profile
java -jar target/distributed-kv-0.1.0.jar client 127.0.0.1 7411 DELETE profile
```

`GET` prints base64. The `b64:` prefix accepts binary input. `SET` and `DELETE` take an optional UUID for retrying an ambiguous outcome. A TTL of zero sets no expiration. The default WAL is `data/node.wal`. Health and metrics listen on `http://127.0.0.1:7413`.

## Run with Docker Compose

Build the local JAR first, then start the cluster and monitoring from PowerShell.

```powershell
$env:KV_PEER_TOKEN = [Guid]::NewGuid().ToString('N')
docker compose -f infra/docker/compose.yaml --profile monitoring up --build -d --wait
./scripts/demo.ps1
docker compose -f infra/docker/compose.yaml --profile monitoring down
```

The leader's client port is `127.0.0.1:7411`. The monitoring profile exposes Prometheus on `127.0.0.1:9090` and Grafana on `127.0.0.1:3000`. A normal `down` retains each replica's named WAL volume.

## TLS and Kubernetes

Native client TLS 1.3 and replica mutual TLS are opt-in. Compose uses `infra/docker/compose.tls.yaml` with file-backed secrets. Helm uses per-replica Kubernetes Secrets to mount each node's identity and trust bundle. Keep plaintext traffic on trusted private networks. [TLS configuration and test commands](docs/transport-security.md)

The Helm chart deploys a three-replica StatefulSet with separate WAL PVCs, readiness probes, and NetworkPolicies. The recovery runbook covers a disposable kind cluster, Calico policy verification, pod recreation, and Helm rollback. [Kubernetes and Helm runbook](docs/kubernetes.md)

## Published verification

| Check | Result |
| --- | --- |
| Java | 31 tests passed with zero failures or skips, including three native TLS integration tests. The backup and fenced three-WAL restore drills passed. [Java verification](https://github.com/punith26006/DistributedKV/actions/runs/51313977444) |
| Compose | Quorum recovery, leader recreation, three Prometheus targets, and six Grafana dashboards passed. [Compose and monitoring](https://github.com/punith26006/DistributedKV/actions/runs/51314003998) |
| Kubernetes | Calico enforcement, PVC retention, and replica convergence after quorum restoration passed. [Kubernetes recovery](https://github.com/punith26006/DistributedKV/actions/runs/51314005145) |
| Infrastructure | Compose configuration, monitoring JSON, and the Terraform provider gate passed. [Infrastructure checks](https://github.com/punith26006/DistributedKV/actions/runs/51314007837) |

All four hosted workflows passed on [`ff66f95`](https://github.com/punith26006/DistributedKV/commit/ff66f9574ff160fecb9f8d7d676acc437f0dcf1c). A separate 30-minute local encrypted soak completed **62,008 successful requests** across eight planned fault drills, with zero unexpected errors or timeouts. A full restart preserved the committed index and state digest. [Reliability evidence and raw metrics](docs/evidence/TRANSPORT_AND_RELIABILITY.md)

## Limits and documentation

Cluster mode relies on a fixed writer and retained per-node storage. Writes require a majority, and service restoration after leader failure requires recovery of that leader. Independent security assessment and physical hardware fault validation remain open. [Consolidated acceptance matrix](docs/evidence/CONSOLIDATED_ACCEPTANCE.md) · [Hardware verification scope](docs/hardware-validation.md)

- [Status](STATUS.md), [release audit](docs/evidence/FINAL_RELEASE_AUDIT.md), and [completion handoff](docs/handoff/PROJECT_COMPLETION.md)
- [Architecture](docs/architecture.md), [protocol](docs/protocol.md) and [replication](docs/replication.md)
- [Consistency](docs/consistency.md), [durability](docs/durability.md), [security](docs/security.md) and [backup and recovery](docs/backup-recovery.md)
- [Algorithm audit](docs/algorithms.md), [final benchmark report](benchmarks/reports/FINAL_BENCHMARK_REPORT.md) and [monitoring](docs/observability.md)
- [gRPC gateway](docs/grpc.md), [static shard CLI](docs/sharding.md), and [cloud feasibility](docs/cloud-deployment.md)
- [Interview preparation](docs/interview.md), [resume bullets](docs/resume.md) and [maintenance guide](docs/FOR_AFTER_DEC30.md)

## License

DistributedKV is licensed under the [MIT License](LICENSE).

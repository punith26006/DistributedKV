# DistributedKV

The local release candidate adds opt-in native TLS 1.3 and replica mTLS, with per-replica identities in Compose and Helm. It also adds a reproducible fenced three-WAL restore and bounded reliability drills. [Transport security](docs/transport-security.md) · [Backup and restore](docs/backup-recovery.md) · [Hardware verification scope](docs/hardware-validation.md)

Published baseline `6357298` passed 28 automated tests and all four hosted workflows. The candidate's verification is recorded separately from the published baseline. [Release audit](docs/evidence/FINAL_RELEASE_AUDIT.md) · [Handoff](docs/handoff/PROJECT_COMPLETION.md)

DistributedKV is an original Java 21 key-value database with a binary TCP protocol, a custom storage engine and fixed-leader replication.

| Mode | Write behavior | Serving nodes |
| --- | --- | --- |
| `cache` | In-memory, with optional LRU or LFU eviction | One node |
| `durable` | Forced entry and commit in one WAL | One node |
| `cluster` | Forced entry on leader and follower, then forced leader commit | Fixed leader `distributed-kv-0` |

## Clean-clone build

Use JDK 21 and Git. The Maven Wrapper downloads its pinned tools and dependencies on the first build. Runtime code uses the standard library.

```powershell
git clone https://github.com/punith26006/DistributedKV.git
cd DistributedKV
.\mvnw.cmd -B clean verify
```

On Linux and macOS, run `./mvnw -B clean verify`. Surefire runs unit tests and Failsafe runs TCP, process and cluster integration tests.

## Run locally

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

The optional gRPC gateway forwards to a configured TCP backend and shares its WAL, quorum and request-ID behavior. The static shard client routes binary keys to explicitly configured independent owners. [gRPC gateway](docs/grpc.md) · [Static shard CLI](docs/sharding.md)

## Run with Docker Compose

```powershell
$env:KV_PEER_TOKEN = [Guid]::NewGuid().ToString('N')
docker compose -f infra/docker/compose.yaml --profile monitoring up --build -d
./scripts/demo.ps1
docker compose -f infra/docker/compose.yaml --profile monitoring down
```

Compose publishes the leader’s client and metrics ports to loopback. The monitoring profile exposes Prometheus on `127.0.0.1:9090` and Grafana on `127.0.0.1:3000`. Ordinary `down` retains each replica's named WAL volume.

## Kubernetes and evidence

- [Kubernetes and Helm runbook](docs/kubernetes.md), [status](STATUS.md) and [acceptance matrix](docs/evidence/ACCEPTANCE.md)
- [Architecture](docs/architecture.md), [protocol](docs/protocol.md) and [replication](docs/replication.md)
- [Consistency](docs/consistency.md), [durability](docs/durability.md), [security](docs/security.md) and [backup and recovery](docs/backup-recovery.md)
- [Algorithm audit](docs/algorithms.md), [final benchmark report](benchmarks/reports/FINAL_BENCHMARK_REPORT.md) and [monitoring](docs/observability.md)
- [Release evidence](docs/evidence/FINAL.md) and [cloud feasibility](docs/cloud-deployment.md)
- [Interview preparation](docs/interview.md), [resume bullets](docs/resume.md) and [maintenance guide](docs/FOR_AFTER_DEC30.md)

The cluster relies on a single fixed writer and retained per-node storage. Keep the plaintext protocol on a controlled, trusted network.

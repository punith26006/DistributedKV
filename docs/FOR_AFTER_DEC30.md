# Maintain DistributedKV after December 30

## First hour

1. Install JDK 21. Run the wrapper clean build and start the default durable server from [README.md](../README.md).
2. Open `Wire.java` and step through a CLI GET. Locate the decode, worker dispatch and selector write.
3. Write a key, record the mutation index, stop the process and restart it with the same WAL. Retry the same UUID and compare the original index.
4. Run one targeted unit suite with `./mvnw -Dtest=StoreTest test` and one integration suite with `./mvnw -Dit.test=ClusterIT verify`. On Windows, substitute `.\mvnw.cmd`.

## Source map

| Area | Files |
| --- | --- |
| CLI and benchmark | `Main.java`, `client/Client.java`, `client/Benchmark.java` |
| Socket model | `protocol/Wire.java` and `server/NioServer.java` |
| Data model | `storage/Store.java` and `hashing/HashRing.java` |
| Persistence | `wal/Wal.java`, `wal/Mutation.java` |
| Quorum and health | `replication/Database.java`, `server/Node.java`, `metrics/Metrics.java` |
| Deployment | `infra/docker`, `infra/kubernetes`, `infra/helm`, `infra/monitoring` |
| Tests | `StoreTest`, `WalTest`, `HashRingTest`, `NetworkIT` and `ClusterIT` |

## Debugging

- A refused connection means the process or listener may be down. Check the server startup line and `/live`. A healthy node with `/ready` at 503 can be waiting for a peer.
- Compare `kv_last_log_index`, `kv_committed_index` and `kv_applied_index` to distinguish a pending record from applied state. Check follower DNS, peer token, PVC, then the heartbeat metrics.
- Handle UNKNOWN by retrying the same UUID and arguments. Preserve the WAL after checksum or index failures. Collect evidence before operations on persistent files.
- For Compose, use `docker compose -f infra/docker/compose.yaml ps` and `logs` after setting the same project options. For Kubernetes, keep the kubeconfig explicit and check events, pod logs, claims and EndpointSlices.
- For a regression, add a minimal deterministic test, rerun the focused suite, then run clean verification and the relevant deployment checks.

## Study tasks

- Derive expected costs for map lookup, TTL index removal and LFU frequency promotion. Modify a test to explain one edge case.
- Draw crashes before append, after local append, after follower ACK, after commit and after reply. Predict each recovery state.
- Compare a new benchmark against the raw CSV using the same parameters and failure domains.
- Design a WAL compaction format on paper with a durable snapshot boundary, a retention policy for UUIDs and a restart test plan.
- Study authenticated encryption, membership fencing and election safety before broadening the deployment model.

## Glossary

**WAL** is the ordered write-ahead log. **Commit** is the durable decision to apply an entry. **Apply** updates the in-memory serving state. **Quorum** is the required acknowledgement set of two replicas. **PVC** is one pod ordinal’s persistent volume claim. **TTL** is the relative lifetime encoded as an absolute expiry. **Deduplication** preserves the result for a repeated UUID.

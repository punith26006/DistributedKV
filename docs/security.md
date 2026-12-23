# Security and reliability review

| Surface | Control | Review evidence and residual risk |
| --- | --- | --- |
| TCP parsing | Version and length bounds before payload allocation, validated operation fields, one in-flight request per socket | `NetworkIT` exercises fragmentation, oversize and slow input. A trusted peer can still consume its allotted resources. |
| Service exhaustion | Connection caps, bounded workers and queues, frame and peer timeouts, WAL and entry capacities | `NioServer` and `Config` enforce caps. JVM DNS and filesystem calls depend on the host. HTTP telemetry has separate configured bounds. |
| Replication identity | Exact configured leader principal and runtime bearer token, matched with `MessageDigest.isEqual`, fixed expected follower IDs | `ClusterIT` rejects a wrong token and peer frames on the client listener. The shared token identifies one trust group. |
| Transport | Loopback defaults, private Compose peer network, Kubernetes NetworkPolicies, read-only peer-token Secret mount and optional TLS on the loopback gRPC listener | gRPC tests verify trusted server identity and reject wrong names, untrusted certificates and plaintext. Raw TCP clients and replica links still require a trusted private network. Peer mTLS and certificate Secret wiring remain open. |
| Replay | Exact duplicate index/payload checks, ordered commits, persistent UUID mapping | Duplicate and conflicting messages are covered by TCP and WAL suites. A UUID and matching payload can be replayed by an authorized client with network access. |
| Local storage | Exclusive writer, directory ownership, bounded WAL, version and CRC32C | Complete corruption fails closed. WAL data is plaintext and CRC32C protects against accidental corruption. Operational access controls and disk protections matter. |
| Container privilege | UID/GID 10001, read-only root filesystem, dropped capabilities and seccomp in Kubernetes | Applies to the database image and workload. Grafana's local viewer exposes operational dashboards on its loopback binding. |
| Secret and log handling | Runtime Secret, ignored local files, fixed low-cardinality metrics and no database payload logging | Keep Docker Compose environment access confined to local operators. Do not treat build logs, escaped shell history or Kubernetes Secret metadata as storage for credentials. |

The cluster assumes trusted replicas and unique active identities. Rotate the peer token in a controlled cluster restart after quiescing writes and retaining PVCs. Coordinate backup and restore as a separate maintenance activity. Dependency and container probes are functional project checks. A penetration test, TLS review and hardware fault audit remain separate work.

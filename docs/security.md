# Security and reliability review

| Surface | Control | Review evidence and residual risk |
| --- | --- | --- |
| TCP parsing | Version and length bounds before payload allocation, validated operation fields, one in-flight request per socket | `NetworkIT` exercises fragmentation, oversize and slow input. A trusted peer can still consume its allotted resources. |
| Service exhaustion | Connection caps, bounded workers and queues, frame and peer timeouts, WAL and entry capacities | `NioServer` and `Config` enforce caps. JVM DNS and filesystem calls depend on the host. HTTP telemetry has separate configured bounds. |
| Replication identity | Exact configured leader principal and runtime bearer token, matched with `MessageDigest.isEqual`, fixed expected follower IDs | `ClusterIT` rejects a wrong token and peer frames on the client listener. The shared token identifies one trust group. |
| Transport | Loopback defaults, private Compose peer network, Kubernetes NetworkPolicies, mounted peer tokens and optional native TLS on client and peer ports | Client TLS validates trust and endpoint identity. Replica mTLS also requires the expected ordinal and the existing peer token. Plaintext remains available when TLS is off. [Transport configuration](transport-security.md) |
| Replay | Exact duplicate index/payload checks, ordered commits, persistent UUID mapping | Duplicate and conflicting messages are covered by TCP and WAL suites. A UUID and matching payload can be replayed by an authorized client with network access. |
| Local storage | Exclusive writer, directory ownership, bounded WAL, version and CRC32C | Complete corruption fails closed. WAL data is plaintext and CRC32C protects against accidental corruption. Operational access controls and disk protections matter. |
| Container privilege | UID/GID 10001, read-only root filesystem, dropped capabilities and seccomp in Kubernetes | Applies to the database image and workload. Grafana's local viewer exposes operational dashboards on its loopback binding. |
| Secret and log handling | Runtime Secret, ignored local files, fixed low-cardinality metrics and no database payload logging | Keep Docker Compose environment access confined to local operators. Do not treat build logs, escaped shell history or Kubernetes Secret metadata as storage for credentials. |

The cluster assumes trusted replicas and unique active identities. Rotate the peer token in a controlled cluster restart after quiescing writes and retaining PVCs. Coordinate backup and restore as a separate maintenance activity. Dependency and container probes are functional project checks. Independent penetration testing and hardware fault validation remain separate work.

## Defensive review scope

| Surface | Direct check and scope |
| --- | --- |
| Parsing and allocation | The frame header bounds body allocation before decoding fields. `NetworkIT` verifies binary round trips, large payloads, fragmented and malformed frames, oversized headers, slow input and connection caps. |
| Selector fairness | Immediate responses to multiple TLS frames are limited to 16 service passes per selected socket. The selector can then service other sockets. The pool bounds admitted database work and tracks rejected requests separately. |
| TLS handshakes | Pending handshakes are capped per listener. Authentication tasks run on a separate bounded executor, and idle handshakes are expired. The TLS test keeps an existing session responsive under admission pressure and observes released slots. |
| Authentication and replay | Trust, hostname, exact replica SAN, client-certificate presence and application token are checked. Tests cover a wrong-role certificate signed by the trusted test CA, wrong hostname, untrusted issuer, plaintext rejection and the wrong application token with an otherwise valid certificate. WAL and cluster suites cover duplicate UUIDs and conflicting contents. |
| Memory, disk and cleanup | The real socket and worker queues are bounded. TLS buffers have separate caps. Replay and capacity drills preserve the committed digest after configured limits and restart. Stalled external I/O and host-level resource contention remain residual risks. |

This evidence comes from repository source review and isolated automated testing. Independent third-party review remains partial under V10. [Hardware validation scope](hardware-validation.md)

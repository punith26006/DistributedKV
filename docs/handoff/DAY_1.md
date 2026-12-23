# Day 1 implementation handoff

**December 23, 2026 IST** · **₹0 additional project spend**

## Starting workspace

The checkout began empty. Git `main` was initialized, and the supplied `punith26006/DistributedKV` remote returned no advertised refs. The existing author name was retained. A repo-local GitHub no-reply email was configured because the existing email was outside that no-reply domain. No global Git settings were changed. The two pasted attachments supplied the design and acceptance criteria.

The host had JDK 25, Maven, Docker Desktop and kubectl. Java source targets release 21. A JDK 21 container provided the Java 21 verification runtime. Helm and kind were installed in the ignored local tool directory. Docker Desktop access needed local sandbox approval. The first Kubernetes 1.35 control-plane attempt failed on the host’s cgroup v1 engine. The isolated kind compatibility configuration resolved that bootstrap issue.

## Implementation milestones

- `8f7ebd5` implements the binary protocol, selector server, concurrent store, TTL, LRU and LFU, WAL, deduplication, fixed-leader replication, quorum, catch-up and heartbeat logic, plus the ring placement module.
- `6923dc6` adds Docker Compose, stateful Kubernetes manifests and Helm, monitoring, CI, backup and restore tools, expanded failure tests and the benchmark client.

## Verification during implementation

| Command | Result |
| --- | --- |
| `mvn -B clean verify` | First milestone passed 12 unit and 3 cluster integration tests |
| `.\mvnw.cmd -B clean verify` | Expanded suite passed 12 unit and 10 integration tests |
| `docker build --build-arg MAVEN_GOALS=verify -f infra/docker/Dockerfile -t distributed-kv:local .` | Expanded suite passed in the Java 21 build stage |
| `./scripts/fault-test.ps1 -Project distributed-kv-evidence -Monitoring -Keep` | Majority writes, no-quorum behavior, volume-backed restart, Prometheus and six dashboards passed |
| `helm lint`, `helm template` and Kubernetes API dry run | Checked-in chart and default Kubernetes objects validated |

Initial failures and fixes are documented in [development attempts](../evidence/initial-attempts.md). Raw test and load evidence is in [final evidence](../evidence/FINAL.md).

## Day 2 verification checklist

Review the release snapshot from a clean clone. Recheck process crash recovery, PVC persistence, Helm upgrade and rollback, expected network boundaries and metrics. Review writes under load, saturation and per-mode benchmark results. Verify evidence links, Git history, interview guide and resume statements against the test scope. Provider-specific infrastructure requires provider approval. GitHub-hosted CI requires publication approval. Key risks remain a fixed writer, WAL capacity without compaction, synchronized-clock assumptions for TTL, and plaintext client and peer connections on trusted networks.

Interview prompts to revisit include the forced-write boundary, TTL on followers, precedence of unresolved requests, fixed-leader availability and what a one-host experiment establishes.

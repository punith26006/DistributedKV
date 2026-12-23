# Roadmap

1. Establish repeatable builds and baseline evidence on the Java and local deployment paths.
2. Improve benign failure coverage with storage-driver tests, enforced NetworkPolicy checks and independent failure domains.
3. Add authenticated encrypted transport and separate client authorization before widening trust boundaries.
4. Design snapshots and compaction with crash-safe format and UUID retention rules.
5. Evaluate a gRPC adapter and static sharding once the baseline is stable and the relevant correctness tests pass.
6. Treat consensus, failover and dynamic membership as a separate implementation with explicit election, commit, recovery and partition tests.
7. Keep cloud work provider-gated until region, budget, operating model and cleanup are approved.

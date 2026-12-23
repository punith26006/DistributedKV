# ADR 0001 — Fixed leader and one outstanding mutation

**Accepted.** Keep three static database identities with ordinal zero as the only serving writer. Serialize one outstanding mutation. Require a forced leader entry and a forced entry on one follower, then record a forced commit and apply before replying OK.

This keeps the commit prefix and recovery cases tractable and testable with a small original storage engine. It requires a retained leader WAL, imposes sequential write throughput, makes an isolated leader read limited to earlier committed state, and can block new writes behind one ambiguous mutation. The topology deliberately separates Kubernetes lifecycle from a future consensus mechanism.

# Consistency contract

- Successful durable mutations are applied at ordered log indexes. Readers on the fixed leader observe committed state under the store lock. Followers reject client reads and writes.
- Direct connections to a healthy leader can read its committed state during follower outages. These reads do not obtain a fresh quorum and can omit unresolved writes. A Kubernetes client Service can lose its endpoint as readiness changes.
- Retry UNKNOWN and disconnected mutations with the original UUID, operation, key, value and relative TTL. A committed duplicate returns its original index. A pending duplicate can complete the original operation. IDs remain indexed for the life of a durable WAL.
- DELETE records a mutation even for an absent key. GET treats expired keys as missing. An acknowledged cache write can later be evicted. Cache mode has no persistent deduplication.
- The model assumes a single active process per fixed identity and retained per-node storage. A duplicated leader or restoration of one member's WAL to a stale point violates that assumption.

## Failure verification scope

Local deployment drills exercised one surviving follower, loss of both followers, restoration, a pending mutation and convergence of the committed index and state digest. The fixed leader continues serving already committed state when the quorum is unavailable. Heartbeats report reachability and never grant write authority. [Release audit](evidence/FINAL_RELEASE_AUDIT.md)

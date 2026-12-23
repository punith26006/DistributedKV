# Fixed-leader replication

```mermaid
sequenceDiagram
    participant C as Client
    participant L as Fixed leader
    participant F as One follower
    C->>L: SET with request UUID
    L->>L: Force WAL entry
    L->>F: Send ordered append
    F->>F: Force follower entry
    F-->>L: Durable append ACK
    L->>L: Force commit record and apply
    L-->>C: OK with committed index
    L->>F: Propagate commit during synchronization
```

`distributed-kv-0` is the only writer. The two followers own independent WALs and reject client data commands. A majority is two members. The leader responds OK after its entry and commit are forced, a follower confirmed the entry and the mutation is applied. Follower commit propagation is asynchronous.

On quorum loss, an appended entry remains pending. Its initiating client sees UNKNOWN and unrelated writes see UNAVAILABLE until it resolves. Same-UUID retries and maintenance can drive resolution. A conflicting payload for an accepted UUID returns CONFLICT.

```mermaid
flowchart TD
    Poll[Read peer commit and last index] --> Check[Check follower ID and rightmost entry]
    Check --> Batch[Send missing append and commit records]
    Batch --> Caught{At committed tip?}
    Caught -->|No| Next[Resume in a later round]
    Caught -->|Yes| Pending[Replicate pending entry when present]
    Check -->|Conflict| Stop[Fail closed and preserve WALs]
```

Catch-up copies up to eight committed mutations per pass. Identical append and commit messages are idempotent. A witnessed conflict or impossible peer index marks the leader unhealthy. Heartbeat failure indicates suspected failure. Every new write still requires a durable follower ACK. Restart reloads the committed prefix and retains the pending UUID. Availability depends on the fixed leader retaining its authoritative WAL.

# Storage engine

```mermaid
flowchart LR
    Key[Binary key with cached hash] --> Map[Hash map]
    Map --> Entry[Value bytes and expiry timestamp]
    Entry --> TTL[Ordered expiry index]
    Entry --> Order[Cache-only LRU or LFU buckets]
```

`Store` copies key and value arrays on write and copies returned values on read. The map contains a private node per key and an immutable value/expiry pair. The expiry index is a `TreeSet` ordered by deadline then unsigned key bytes. Overwrite and delete remove the previous schedule slot, so repeatedly replacing one key keeps one deadline.

Cache expiration removes entries on read and through bounded maintenance sweeps. The durable leader treats expired keys as absent. Durable physical entries remain until a committed overwrite or delete. This keeps canonical committed state independent of follower clocks. Replays restore physical state and original deadlines. Operators must maintain reliable wall clocks across restarts.

The byte estimate charges 128 bytes per entry plus key and value length. Connection buffers, WAL indexes, threads and JVM overhead have separate bounds. Durable capacity pressure yields a rejection. See the [algorithm audit](algorithms.md) for complexity and eviction rules.

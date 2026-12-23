# Consistent hashing and sharding

```mermaid
flowchart LR
    Key[Key bytes] --> H[Stable 64-bit hash]
    H --> C[First unsigned position clockwise]
    C -->|past last position| W[Wrap to first ring position]
    C --> V[Virtual node]
    W --> V
    V --> P[Physical node label]
```

`HashRing` maps binary keys to virtual nodes and resolves collisions by node identity and slot. `StaticShardMap` uses 256 virtual nodes per shard and routes each binary key to one named owner. `StaticShardIT` starts two durable owners with independent WALs and verifies key isolation, persistent request-ID behavior and an unavailable owner.

Run two durable servers on different ports with different `KV_WAL` paths. Put their fixed ownership in a local file.

```text
east=127.0.0.1:7411
west=127.0.0.1:7511
```

```powershell
java -jar target/distributed-kv-0.1.0.jar sharded owners.conf SET inventory hello
java -jar target/distributed-kv-0.1.0.jar sharded owners.conf GET inventory
```

All clients must share the same map. Keep owner names and the shard count fixed for existing data. A failed connection is reported against the selected owner and never falls back to a different shard. A shard can point to the client Service of one independent fixed-leader cluster. The test uses two standalone durable owners. A three-node cluster still replicates its own complete shard to its followers. Servers accept direct TCP traffic on their local keyspace, so client-side ownership depends on routing through the agreed map. Cross-shard transactions, live migration and rebalancing need separate coordination and safety tests.

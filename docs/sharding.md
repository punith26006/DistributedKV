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

`HashRing` maps binary keys to virtual nodes and resolves collisions by node identity and slot. Tests measure distribution and remapping. The fixed cluster replicates the full database across its membership. Static sharding is deferred.

A future shard deployment would give each shard its own storage and replication group, publish stable ownership, validate client routing and use a write fence when moving ownership. Live migration and rebalancing require separate safety tests.

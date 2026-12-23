# Durability contract

```mermaid
flowchart LR
    Append[Append entry] --> Force[Force entry]
    Force --> Majority[Require follower ACK in cluster mode]
    Majority --> Commit[Append and force commit]
    Commit --> Apply[Apply to state]
    Apply --> Ack[Reply OK]
```

`Wal` uses one file channel and an exclusive lock. The file header binds format, mode, cluster and node identity. Each record has a magic, length and complemented length, plus a CRC32C-protected version, type, index and payload. Entry payloads include UUID, operation, TTL, expiry, key and value. Every append and commit calls `FileChannel.force(true)` and each APPEND reserves its subsequent COMMIT record space.

```mermaid
flowchart TD
    Open[Lock and check file header] --> Scan[Validate lengths, versions, order and CRC]
    Scan -->|Valid| Replay[Apply committed entries]
    Scan -->|Incomplete terminal record| Repair[Trim and force the incomplete suffix]
    Repair --> Replay
    Scan -->|Invalid complete record| Fail[Preserve file and refuse startup]
    Replay --> Pending[Retain the pending entry and UUID]
```

An I/O failure disables the node until recovery. A failed force can leave complete bytes on disk; replay determines the valid committed prefix. A short terminal record can be truncated. A complete CRC mismatch stops startup. Durability relies on the filesystem and underlying device honoring flushes, and on preserving directory and volume metadata. The test evidence covers particular process, container and pod lifecycles. Power loss, disk loss and independent failure domains require separate verification.

## Backup validation

The backup and restore scripts check the copied WAL with a read-only validator. Startup recovery may remove a torn final record, while a quiesced backup with a truncated record or pending mutation is rejected. A test recovered the same committed index and state digest and preserved the deduplication record. [Backup procedure](backup-recovery.md)

# Backup and restore

## Quiesced backup

Stop client writes. Observe the leader's `kv_committed_index`, `kv_applied_index` and `kv_last_log_index` until equal. For a cluster backup, wait for every follower’s committed and applied indexes to match, then stop all writers without deleting volumes. Keep the three backup files and their node identities together. Record the image version and cluster ID.

With the stopped owner's WAL available as a file, run the following against a backup directory you control.

```powershell
./scripts/backup.ps1 -SourceWal data/node.wal -BackupFile backups/node.wal -CommittedIndex 4 -Quiesced
```

The example index is replaced by the observed index. Build the Java 21-compatible JAR first or supply its path with `-Jar`. The script opens the source for exclusive access where supported, copies and flushes it, compares the SHA-256 and runs the JAR's read-only WAL validator on the copy. It checks committed and last indexes, record framing, checksums and replay ordering. The copy must have no pending entry. The format-2 manifest records the checksum, size, committed index, WAL version and base64-encoded owner. Keep the WAL and its manifest together. Quiescing remains an operator responsibility across platforms and volume drivers. Keep backups encrypted and access-restricted.

## Restore

```powershell
./scripts/restore.ps1 -BackupFile backups/node.wal -NewWal restored/node.wal
$env:KV_WAL = 'restored/node.wal'
java -jar target/distributed-kv-0.1.0.jar server
```

Restore uses a new path and verifies size, SHA-256, record checksums and committed index before publishing the copy. Format-2 manifests also require a matching WAL version and owner. Legacy format-1 manifests can be restored if their WAL v1 copies satisfy the same strict consistency and integrity checks. Use the same mode, identity and cluster. A future WAL format requires an explicit compatibility check or migration before restore. A checksum detects corruption and does not authenticate an untrusted backup.

Verify recovery logs, committed and applied indexes, expected records, the loopback state digest and idempotent retry on an isolated network. In cluster mode, use a consistent complete group of WAL backups and fence the previous group before bringing a restored topology online. Replacing one surviving replica’s WAL with a stale backup can invalidate the fixed-leader assumptions.

```powershell
./scripts/backup-test.ps1
```

The standalone test uses an ephemeral loopback server. It checks a matching state digest, recovered key and duplicate-request index, rejects overwriting a restored WAL, and tests invalid index and corruption rejection even with an updated outer checksum.

## Fenced three-replica drill

```powershell
java --class-path target/distributed-kv-0.1.0.jar scripts/ClusterRestoreDrill.java pwsh
```

The drill stops the original group, creates and restores three separate WAL backups, then validates the exact three owners, committed indexes and complete entry history before starting the restored topology. It rejects a missing member, stale copy, wrong owner and a same-index divergent log. It checks the original digest, a recovered key, the retry's original request index and a successful new quorum write. The normal backup and restore scripts validate individual files. For an operational cluster restore, keep the set fenced until its operator has verified the membership and histories.

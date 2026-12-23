# Backup and restore

## Quiesced backup

Stop client writes. Observe the leader's `kv_committed_index`, `kv_applied_index` and `kv_last_log_index` until equal. For a cluster backup, wait for every follower’s committed and applied indexes to match, then stop all writers without deleting volumes. Keep the three backup files and their node identities together. Record the image version and cluster ID.

With the stopped owner's WAL available as a file, run the following against a backup directory you control.

```powershell
./scripts/backup.ps1 -SourceWal data/node.wal -BackupFile backups/node.wal -CommittedIndex 4 -Quiesced
```

The example index is replaced by the observed index. The script opens the source for exclusive access where supported, copies it into a newly created partial file, flushes it, compares the SHA-256 and writes a sidecar with size and committed index. Quiescing remains an operator responsibility across platforms and volume drivers. Keep backups encrypted and access-restricted.

## Restore

```powershell
./scripts/restore.ps1 -BackupFile backups/node.wal -NewWal restored/node.wal
$env:KV_WAL = 'restored/node.wal'
java -jar target/distributed-kv-0.1.0.jar server
```

Restore uses a new path and verifies size and checksum before publishing the copied WAL. Run the same mode, identity, cluster and compatible version on an isolated network. Verify recovery logs, committed and applied indexes, expected records and idempotent retry. In cluster mode, use a consistent complete group of WAL backups and fence the previous group before bringing a restored topology online. Replacing one surviving replica’s WAL with a stale backup can invalidate the fixed-leader assumptions.

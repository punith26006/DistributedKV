package com.distributedkv.wal;

import static org.junit.jupiter.api.Assertions.*;

import com.distributedkv.protocol.Wire;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WalTest {
    @TempDir Path data;

    private Mutation entry() {
        return Mutation.from(new Wire.Request(Wire.Op.SET, UUID.randomUUID(), 0,
                new byte[]{0, -1}, new byte[]{1, -2}), 10);
    }

    @Test void pendingEntryAndCommittedPrefixSurviveTornTail() throws Exception {
        Path path = data.resolve("node.wal");
        Mutation first = entry();
        Mutation pending = entry();
        try (Wal wal = new Wal(path, "test", 10240, 10)) {
            assertTrue(wal.append(1, first));
            wal.commit(1);
            assertTrue(wal.append(2, pending));
        }
        Files.write(path, new byte[]{1, 2, 3}, StandardOpenOption.APPEND);
        try (Wal wal = new Wal(path, "test", 10240, 10)) {
            assertEquals(3, wal.repairedBytes());
            assertEquals(1, wal.committed());
            assertEquals(2, wal.last());
            assertEquals(2, wal.requestIndex(pending.id()));
            assertTrue(wal.entry(1).identical(first));
            assertTrue(wal.entry(2).identical(pending));
            wal.commit(2);
            assertEquals(2, wal.committed());
        }
    }

    @Test void incompleteBodyIsTrimmedButCompleteBadChecksumFails() throws Exception {
        Path path = data.resolve("node.wal");
        long prefix;
        try (Wal wal = new Wal(path, "test", 10240, 10)) {
            assertTrue(wal.append(1, entry()));
            wal.commit(1);
            prefix = wal.size();
            assertTrue(wal.append(2, entry()));
        }
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.WRITE)) {
            file.truncate(file.size() - 1);
        }
        try (Wal wal = new Wal(path, "test", 10240, 10)) {
            assertEquals(prefix, wal.size());
            assertEquals(1, wal.last());
        }
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.WRITE)) {
            file.write(ByteBuffer.wrap(new byte[]{0x7f}), 100);
        }
        IOException error = assertThrows(IOException.class, () -> new Wal(path, "test", 10240, 10));
        assertTrue(error.getMessage().contains("checksum mismatch"));
    }

    @Test void failedForceDisablesWalAndNeverAdvancesCommit() throws Exception {
        Path path = data.resolve("node.wal");
        AtomicInteger forces = new AtomicInteger();
        try (Wal wal = new Wal(path, "test", 10240, 10, file -> {
            if (forces.incrementAndGet() == 3) throw new IOException("injected force failure");
            file.force(true);
        })) {
            assertTrue(wal.append(1, entry()));
            assertThrows(IOException.class, () -> wal.commit(1));
            assertFalse(wal.healthy());
            assertEquals(0, wal.committed());
            assertThrows(IOException.class, () -> wal.append(2, entry()));
        }
    }

    @Test void ownerAndFileLocksPreventSecondWriter() throws Exception {
        Path path = data.resolve("node.wal");
        try (Wal wal = new Wal(path, "test", 10240, 10)) {
            assertTrue(wal.healthy());
            assertThrows(IOException.class, () -> new Wal(path, "test", 10240, 10));
        }
        assertThrows(IOException.class, () -> new Wal(path, "another-node", 10240, 10));
    }

    @Test void appendReservesCommitSpaceAndStopsAtEntryLimit() throws Exception {
        try (Wal wal = new Wal(data.resolve("bounded.wal"), "test", 180, 1)) {
            assertTrue(wal.append(1, entry()));
            wal.commit(1);
            assertTrue(wal.size() <= 180);
            assertFalse(wal.append(2, entry()));
            assertEquals(1, wal.committed());
        }
    }
}

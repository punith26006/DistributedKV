package com.distributedkv.wal;

import com.distributedkv.protocol.Wire;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32C;

/** Access is serialized by the owning database's mutation lock. */
public final class Wal implements AutoCloseable {
    public record Inspection(int version, String ownerBase64, long committed, long last, long bytes) {}
    private static final int FILE_MAGIC = 0x444b5657;
    private static final int RECORD_MAGIC = 0x444b5652;
    private static final int VERSION = 1;
    private static final int OWNER_BYTES = 64;
    private static final int FILE_HEADER = 12 + OWNER_BYTES;
    private static final int RECORD_HEADER = 12;
    private static final int RECORD_FIXED = 1 + 1 + 8 + 4;
    private static final int ENTRY = 1;
    private static final int COMMIT = 2;
    private final FileChannel channel;
    private final Force force;
    private final long maxBytes;
    private final int maxEntries;
    private final ArrayList<Long> offsets = new ArrayList<>();
    private final Map<UUID, Long> requests = new HashMap<>();
    private final LongAdder syncCount = new LongAdder();
    private final LongAdder syncNanos = new LongAdder();
    private volatile long size;
    private volatile long committed;
    private volatile long last;
    private volatile boolean healthy = true;
    private long repairedBytes;

    @FunctionalInterface
    interface Force { void sync(FileChannel file) throws IOException; }

    public Wal(Path path, String owner, long maxBytes, int maxEntries) throws IOException {
        this(path, owner, maxBytes, maxEntries, file -> file.force(true));
    }

    private Wal(FileChannel readOnly) throws IOException {
        channel = readOnly;
        maxEntries = 1_000_000;
        maxBytes = 4096L * 1024 * 1024;
        force = file -> file.force(true);
        size = channel.size();
        if (size < FILE_HEADER || size > maxBytes) throw new IOException("Invalid backup WAL size");
    }

    /** Validate a quiesced copy without repairing or altering it. */
    public static Inspection inspect(Path path) throws IOException {
        try (FileChannel input = FileChannel.open(path, StandardOpenOption.READ)) {
            Wal verifier = new Wal(input);
            ByteBuffer header = verifier.read(0, FILE_HEADER);
            if (header.getInt() != FILE_MAGIC || header.getInt() != VERSION) {
                throw new IOException("Unsupported backup WAL format");
            }
            int count = header.getInt();
            if (count < 1 || count > OWNER_BYTES) throw new IOException("Invalid backup WAL owner");
            byte[] owner = new byte[count];
            header.get(owner);
            while (header.hasRemaining()) {
                if (header.get() != 0) throw new IOException("Invalid backup WAL header padding");
            }
            verifier.readRecords(false);
            return new Inspection(VERSION, java.util.Base64.getEncoder().encodeToString(owner),
                    verifier.committed, verifier.last, verifier.size);
        }
    }

    Wal(Path path, String owner, long maxBytes, int maxEntries, Force force) throws IOException {
        byte[] ownerBytes = owner.getBytes(StandardCharsets.UTF_8);
        if (ownerBytes.length == 0 || ownerBytes.length > OWNER_BYTES || maxEntries <= 0
                || maxBytes < FILE_HEADER + 2 * (RECORD_HEADER + RECORD_FIXED)) {
            throw new IllegalArgumentException("Invalid WAL configuration");
        }
        this.maxBytes = maxBytes;
        this.maxEntries = maxEntries;
        this.force = force;
        Files.createDirectories(path.toAbsolutePath().getParent());
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE);
        try {
            if (channel.tryLock() == null) throw new IOException("WAL already in use");
            open(ownerBytes);
        } catch (OverlappingFileLockException e) {
            channel.close();
            throw new IOException("WAL already in use", e);
        } catch (IOException | RuntimeException e) {
            try { channel.close(); } catch (IOException closing) { e.addSuppressed(closing); }
            throw e;
        }
    }

    private void open(byte[] owner) throws IOException {
        size = channel.size();
        if (size > maxBytes) throw new IOException("WAL exceeds configured byte limit");
        ByteBuffer expected = ByteBuffer.allocate(FILE_HEADER);
        expected.putInt(FILE_MAGIC).putInt(VERSION).putInt(owner.length).put(owner);
        if (size == 0) {
            expected.position(FILE_HEADER).flip();
            write(expected, 0);
            force.sync(channel);
            size = FILE_HEADER;
            return;
        }
        if (size < FILE_HEADER || !Arrays.equals(expected.array(), read(0, FILE_HEADER).array())) {
            throw new IOException("WAL file format or node identity mismatch");
        }
        readRecords(true);
        if (last > committed && maxBytes - size < RECORD_HEADER + RECORD_FIXED) {
            throw new IOException("WAL byte limit leaves no space to commit the recovered entry");
        }
    }

    private void readRecords(boolean repair) throws IOException {
        long offset = FILE_HEADER;
        while (offset < size) {
            if (size - offset < RECORD_HEADER) {
                if (!repair) throw corruption(offset, "truncated record header");
                repairTail(offset);
                break;
            }
            int length = length(offset);
            long next = offset + RECORD_HEADER + length;
            if (next > size) {
                if (!repair) throw corruption(offset, "truncated record body");
                repairTail(offset);
                break;
            }
            replay(offset, record(offset, length));
            offset = next;
        }
    }

    private int length(long offset) throws IOException {
        ByteBuffer header = read(offset, RECORD_HEADER);
        int magic = header.getInt();
        int length = header.getInt();
        if (magic != RECORD_MAGIC || header.getInt() != ~length
                || length < RECORD_FIXED || length > Wire.MAX_FRAME) {
            throw corruption(offset, "invalid record header");
        }
        return length;
    }

    private ByteBuffer record(long offset, int length) throws IOException {
        ByteBuffer buffer = read(offset + RECORD_HEADER, length);
        int expected = buffer.getInt(length - Integer.BYTES);
        CRC32C crc = new CRC32C();
        crc.update(buffer.array(), 0, length - Integer.BYTES);
        if ((int) crc.getValue() != expected) throw corruption(offset, "checksum mismatch");
        buffer.limit(length - Integer.BYTES);
        if (buffer.get() != VERSION) throw corruption(offset, "unsupported record version");
        return buffer;
    }

    private void replay(long offset, ByteBuffer record) throws IOException {
        int type = record.get();
        long index = record.getLong();
        if (type == ENTRY && index == last + 1 && last == committed && last < maxEntries) {
            Mutation mutation = Mutation.decode(record);
            if (requests.containsKey(mutation.id())) throw corruption(offset, "repeated request ID");
            remember(offset, index, mutation.id());
        } else if (type == COMMIT && index == committed + 1 && index == last && !record.hasRemaining()) {
            committed = index;
        } else {
            throw corruption(offset, "invalid record type, entry bound or index");
        }
    }

    private void repairTail(long offset) throws IOException {
        repairedBytes = size - offset;
        channel.truncate(offset);
        force.sync(channel);
        size = offset;
    }

    public boolean canAppend(int payloadBytes) {
        return last < maxEntries && RECORD_HEADER * 2L + RECORD_FIXED * 2L + payloadBytes <= maxBytes - size;
    }

    public boolean append(long index, Mutation mutation) throws IOException {
        ensureHealthy();
        if (index != last + 1 || committed != last || requests.containsKey(mutation.id())) {
            throw new IllegalArgumentException("Entry conflicts with WAL");
        }
        byte[] data = mutation.encode();
        if (!canAppend(data.length)) return false;
        long offset = size;
        persist(ENTRY, index, data);
        remember(offset, index, mutation.id());
        return true;
    }

    public void commit(long index) throws IOException {
        ensureHealthy();
        if (index != committed + 1 || index != last) throw new IllegalArgumentException("Invalid commit index");
        persist(COMMIT, index, new byte[0]);
        committed = index;
    }

    public Mutation entry(long index) throws IOException {
        ensureHealthy();
        if (index < 1 || index > last) throw new IllegalArgumentException("Missing entry");
        long offset = offsets.get(Math.toIntExact(index - 1));
        try {
            ByteBuffer data = record(offset, length(offset));
            if (data.get() != ENTRY || data.getLong() != index) throw corruption(offset, "invalid entry");
            return Mutation.decode(data);
        } catch (IOException e) {
            healthy = false;
            throw e;
        }
    }

    public long requestIndex(UUID id) { return requests.getOrDefault(id, 0L); }
    public long last() { return last; }
    public long committed() { return committed; }
    public long size() { return size; }
    public long repairedBytes() { return repairedBytes; }
    public boolean healthy() { return healthy; }
    public long syncCount() { return syncCount.sum(); }
    public long syncNanos() { return syncNanos.sum(); }

    private void remember(long offset, long index, UUID id) {
        offsets.add(offset);
        requests.put(id, index);
        last = index;
    }

    private void persist(int type, long index, byte[] payload) throws IOException {
        int length = RECORD_FIXED + payload.length;
        ByteBuffer out = ByteBuffer.allocate(RECORD_HEADER + length);
        out.putInt(RECORD_MAGIC).putInt(length).putInt(~length);
        out.put((byte) VERSION).put((byte) type).putLong(index).put(payload);
        CRC32C crc = new CRC32C();
        crc.update(out.array(), RECORD_HEADER, length - Integer.BYTES);
        out.putInt((int) crc.getValue()).flip();
        try {
            write(out, size);
            long started = System.nanoTime();
            try {
                force.sync(channel);
            } finally {
                syncNanos.add(System.nanoTime() - started);
                syncCount.increment();
            }
            size += RECORD_HEADER + length;
        } catch (IOException e) {
            healthy = false;
            throw e;
        }
    }

    private ByteBuffer read(long offset, int size) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(size);
        while (data.hasRemaining()) {
            int count = channel.read(data, offset + data.position());
            if (count < 0) throw new EOFException("WAL changed unexpectedly");
        }
        return data.flip();
    }

    private void write(ByteBuffer data, long offset) throws IOException {
        while (data.hasRemaining()) channel.write(data, offset + data.position());
    }

    private void ensureHealthy() throws IOException {
        if (!healthy) throw new IOException("WAL failed and must be recovered before use");
    }

    private static IOException corruption(long offset, String reason) {
        return new IOException("WAL corruption at byte " + offset + " (" + reason + ")");
    }

    @Override public void close() throws IOException { channel.close(); }
}

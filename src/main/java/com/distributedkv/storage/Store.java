package com.distributedkv.storage;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class Store {
    public enum Policy { KEEP, LRU, LFU }

    public record Stats(int entries, long bytes, int scheduled, long expirations, long evictions) {}

    private static final class Key {
        final byte[] bytes;
        final int hash;

        Key(byte[] bytes) {
            this.bytes = bytes;
            hash = Arrays.hashCode(bytes);
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return other instanceof Key key && Arrays.equals(bytes, key.bytes);
        }
    }

    private record Entry(byte[] value, long expiresAt) {}

    private static final class Node {
        final Key key;
        Entry entry;
        Node previous;
        Node next;
        Bucket bucket;

        Node(Key key, Entry entry) { this.key = key; this.entry = entry; }
        long bytes() { return 128L + key.bytes.length + entry.value.length; }
    }

    private static final class Bucket {
        final long frequency;
        Bucket previous;
        Bucket next;
        Node first;
        Node last;

        Bucket(long frequency) { this.frequency = frequency; }

        void add(Node node) {
            node.bucket = this;
            node.previous = last;
            node.next = null;
            if (last == null) first = node;
            else last.next = node;
            last = node;
        }

        void remove(Node node) {
            if (node.previous == null) first = node.next;
            else node.previous.next = node.next;
            if (node.next == null) last = node.previous;
            else node.next.previous = node.previous;
            node.previous = node.next = null;
            node.bucket = null;
        }
    }

    private final Map<Key, Node> entries = new HashMap<>();
    private final NavigableSet<Node> expirations = new TreeSet<>(Comparator
            .comparingLong((Node n) -> n.entry.expiresAt)
            .thenComparing(n -> n.key.bytes, Arrays::compareUnsigned));
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Bucket buckets = new Bucket(0);
    private final Policy policy;
    private final int maxEntries;
    private final long maxBytes;
    private final Clock clock;
    private long bytes;
    private long expired;
    private long evicted;

    public Store(Policy policy, int maxEntries, long maxBytes, Clock clock) {
        if (maxEntries <= 0 || maxBytes <= 0) throw new IllegalArgumentException("Invalid store capacity");
        this.policy = policy;
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.clock = clock;
    }

    public byte[] get(byte[] key) {
        var access = policy == Policy.KEEP ? lock.readLock() : lock.writeLock();
        access.lock();
        try {
            Node node = entries.get(new Key(key));
            if (node == null) return null;
            if (isExpired(node, clock.millis())) {
                if (policy != Policy.KEEP) {
                    remove(node);
                    expired++;
                }
                return null;
            }
            if (policy != Policy.KEEP) touch(node);
            return node.entry.value.clone();
        } finally {
            access.unlock();
        }
    }

    /** Callers serializing durable mutations may use this before appending to disk. */
    public boolean canPut(byte[] key, byte[] value) {
        lock.readLock().lock();
        try {
            return fits(entries.get(new Key(key)), 128L + key.length + value.length);
        } finally {
            lock.readLock().unlock();
        }
    }

    public boolean put(byte[] keyBytes, byte[] value, long expiresAt) {
        lock.writeLock().lock();
        try {
            if (policy != Policy.KEEP) expireLocked(clock.millis(), 64);
            long required = 128L + keyBytes.length + value.length;
            if (required > maxBytes) return false;
            Key key = new Key(keyBytes);
            Node current = entries.get(key);
            if (policy == Policy.KEEP && !fits(current, required)) return false;
            while (!fits(current, required)) {
                Node victim = victimExcept(current);
                remove(victim);
                evicted++;
            }
            Entry entry = new Entry(value.clone(), expiresAt);
            if (current == null) {
                current = new Node(new Key(keyBytes.clone()), entry);
                entries.put(current.key, current);
                if (policy != Policy.KEEP) firstBucket().add(current);
            } else {
                expirations.remove(current);
                bytes -= current.bytes();
                current.entry = entry;
                if (policy != Policy.KEEP) touch(current);
            }
            bytes += current.bytes();
            if (expiresAt != 0) expirations.add(current);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void delete(byte[] key) {
        lock.writeLock().lock();
        try {
            Node node = entries.get(new Key(key));
            if (node != null) remove(node);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The durable leader records logical expiration while keeping committed entries for replay. */
    public int expire(int limit) {
        lock.writeLock().lock();
        try {
            return expireLocked(clock.millis(), limit);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private int expireLocked(long now, int limit) {
        int count = 0;
        while (count < limit && !expirations.isEmpty() && isExpired(expirations.first(), now)) {
            Node node = expirations.pollFirst();
            if (policy != Policy.KEEP) remove(node);
            count++;
        }
        expired += count;
        return count;
    }

    private static boolean isExpired(Node node, long now) {
        return node.entry.expiresAt != 0 && now >= node.entry.expiresAt;
    }

    private boolean fits(Node current, long required) {
        if (current == null) return entries.size() < maxEntries && required <= maxBytes - bytes;
        return required <= maxBytes - bytes + current.bytes();
    }

    private Node victimExcept(Node current) {
        Bucket bucket = buckets.next;
        Node first = bucket.first;
        if (first != current) return first;
        return first.next == null ? bucket.next.first : first.next;
    }

    private Bucket firstBucket() {
        if (buckets.next == null || buckets.next.frequency != 1) return addAfter(buckets, 1);
        return buckets.next;
    }

    private static Bucket addAfter(Bucket previous, long frequency) {
        Bucket created = new Bucket(frequency);
        created.previous = previous;
        created.next = previous.next;
        if (created.next != null) created.next.previous = created;
        previous.next = created;
        return created;
    }

    private static void prune(Bucket bucket) {
        if (bucket.first != null) return;
        bucket.previous.next = bucket.next;
        if (bucket.next != null) bucket.next.previous = bucket.previous;
    }

    private void touch(Node node) {
        Bucket old = node.bucket;
        Bucket destination = old;
        if (policy == Policy.LFU && old.frequency != Long.MAX_VALUE) {
            long frequency = old.frequency + 1;
            destination = old.next != null && old.next.frequency == frequency
                    ? old.next : addAfter(old, frequency);
        }
        old.remove(node);
        destination.add(node);
        prune(old);
    }

    private void remove(Node node) {
        entries.remove(node.key);
        expirations.remove(node);
        bytes -= node.bytes();
        if (node.bucket != null) {
            Bucket bucket = node.bucket;
            bucket.remove(node);
            prune(bucket);
        }
    }

    public Stats stats() {
        lock.readLock().lock();
        try {
            return new Stats(entries.size(), bytes, expirations.size(), expired, evicted);
        } finally {
            lock.readLock().unlock();
        }
    }

    public String stateHash() {
        lock.readLock().lock();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            entries.values().stream()
                    .sorted(Comparator.comparing(n -> n.key.bytes, Arrays::compareUnsigned))
                    .forEach(node -> {
                        digest.update(ByteBuffer.allocate(16).putInt(node.key.bytes.length)
                                .putInt(node.entry.value.length).putLong(node.entry.expiresAt).array());
                        digest.update(node.key.bytes);
                        digest.update(node.entry.value);
                    });
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Required state digest unavailable", e);
        } finally {
            lock.readLock().unlock();
        }
    }
}

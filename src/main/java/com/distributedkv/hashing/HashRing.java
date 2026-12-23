package com.distributedkv.hashing;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.ToLongFunction;

/** A placement utility for simulations; database replication does not route through the ring. */
public final class HashRing {
    private final NavigableMap<Long, TreeSet<VirtualNode>> ring = new TreeMap<>(Long::compareUnsigned);
    private final Set<String> nodes = new HashSet<>();
    private final ToLongFunction<byte[]> hash;
    private final int replicas;

    private record VirtualNode(String id, int slot) implements Comparable<VirtualNode> {
        @Override public int compareTo(VirtualNode other) {
            int order = id.compareTo(other.id);
            return order == 0 ? Integer.compare(slot, other.slot) : order;
        }
    }

    public HashRing(int replicas) { this(replicas, HashRing::stableHash); }

    HashRing(int replicas, ToLongFunction<byte[]> hash) {
        if (replicas < 1 || replicas > 4096) throw new IllegalArgumentException("Invalid virtual node count");
        this.replicas = replicas;
        this.hash = hash;
    }

    public synchronized void add(String id) {
        if (id.isBlank() || id.length() > 128) throw new IllegalArgumentException("Invalid node identity");
        if (!nodes.add(id)) return;
        for (int slot = 0; slot < replicas; slot++) {
            ring.computeIfAbsent(position(id, slot), ignored -> new TreeSet<>()).add(new VirtualNode(id, slot));
        }
    }

    public synchronized void remove(String id) {
        if (!nodes.remove(id)) return;
        for (int slot = 0; slot < replicas; slot++) {
            long position = position(id, slot);
            TreeSet<VirtualNode> collisions = ring.get(position);
            collisions.remove(new VirtualNode(id, slot));
            if (collisions.isEmpty()) ring.remove(position);
        }
    }

    public synchronized Optional<String> owner(byte[] key) {
        if (ring.isEmpty()) return Optional.empty();
        Map.Entry<Long, TreeSet<VirtualNode>> next = ring.ceilingEntry(hash.applyAsLong(key));
        if (next == null) next = ring.firstEntry();
        return Optional.of(next.getValue().first().id());
    }

    private long position(String id, int slot) {
        return hash.applyAsLong((slot + "/" + id).getBytes(StandardCharsets.UTF_8));
    }

    private static long stableHash(byte[] bytes) {
        long hash = 0xcbf29ce484222325L;
        for (byte one : bytes) hash = (hash ^ Byte.toUnsignedLong(one)) * 0x100000001b3L;
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        hash *= 0xc4ceb9fe1a85ec53L;
        return hash ^ (hash >>> 33);
    }
}

package com.distributedkv.config;

import com.distributedkv.replication.Database.PeerAddress;
import com.distributedkv.replication.Database.Role;
import com.distributedkv.storage.Store.Policy;
import com.distributedkv.transport.TlsConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public record Config(Role role, String owner, String bind, int clientPort, int peerPort, int httpPort,
                     Policy policy, int maxKeys, long maxStorageBytes, long maxWalBytes, int maxLogEntries,
                     Path wal, byte[] credential, List<PeerAddress> peers, Duration peerTimeout,
                     Duration heartbeat, int maxConnections, int clientWorkers, int clientQueue,
                     TlsConfig clientTls, TlsConfig peerTls) {
    public static Config from(Map<String, String> env) throws IOException {
        String mode = env.getOrDefault("KV_MODE", "durable");
        String id = env.getOrDefault("KV_ID", "local");
        Role role = switch (mode) {
            case "cache" -> Role.CACHE;
            case "durable" -> Role.STANDALONE;
            case "cluster" -> clusterRole(id);
            default -> throw new IllegalArgumentException("Invalid KV_MODE");
        };
        int peerPort = integer(env, "KV_PEER_PORT", 7412, 1, 65535);
        List<PeerAddress> peers = role == Role.LEADER
                ? List.of(peer(env, 1, peerPort), peer(env, 2, peerPort)) : List.of();
        if (peers.size() == 2 && peers.get(0).host().equalsIgnoreCase(peers.get(1).host())
                && peers.get(0).port() == peers.get(1).port()) {
            throw new IllegalArgumentException("Cluster peers must have distinct endpoints");
        }
        String cluster = env.getOrDefault("KV_CLUSTER", "distributed-kv");
        if (!cluster.matches("[a-z0-9][a-z0-9.-]{0,23}") || !id.matches("[a-z0-9][a-z0-9.-]{0,23}")) {
            throw new IllegalArgumentException("Invalid cluster or node identity");
        }
        Policy policy = Policy.valueOf(env.getOrDefault("KV_EVICTION",
                role == Role.CACHE ? "LRU" : "KEEP").toUpperCase(Locale.ROOT));
        if (role != Role.CACHE && policy != Policy.KEEP) {
            throw new IllegalArgumentException("Eviction requires cache mode");
        }
        byte[] credential = new byte[0];
        if (role == Role.LEADER || role == Role.FOLLOWER) {
            String file = env.get("KV_PEER_TOKEN_FILE");
            String token = file == null ? env.getOrDefault("KV_PEER_TOKEN", "")
                    : readToken(Path.of(file));
            if (token.length() < 32 || token.length() > 128 || !token.chars().allMatch(c -> c >= 33 && c <= 126)) {
                throw new IllegalArgumentException("Peer token must have 32 to 128 printable ASCII characters");
            }
            credential = (cluster + "/distributed-kv-0:" + token).getBytes(StandardCharsets.US_ASCII);
        }
        return new Config(role, mode + "/" + cluster + "/" + id, env.getOrDefault("KV_BIND", "127.0.0.1"),
                integer(env, "KV_CLIENT_PORT", 7411, 0, 65535), peerPort,
                integer(env, "KV_HTTP_PORT", 7413, 0, 65535), policy,
                integer(env, "KV_MAX_KEYS", 50_000, 1, 500_000),
                mebibytes(env, "KV_STORAGE_MIB", 32, 512),
                mebibytes(env, "KV_WAL_MIB", 128, 4096),
                integer(env, "KV_WAL_ENTRIES", 200_000, 1, 1_000_000),
                Path.of(env.getOrDefault("KV_WAL", "data/node.wal")), credential, peers,
                Duration.ofMillis(integer(env, "KV_PEER_TIMEOUT_MS", 300, 50, 500)),
                Duration.ofMillis(integer(env, "KV_HEARTBEAT_MS", 500, 100, 5000)),
                integer(env, "KV_MAX_CONNECTIONS", 128, 1, 256),
                integer(env, "KV_CLIENT_WORKERS", 12, 1, 32),
                integer(env, "KV_CLIENT_QUEUE", 64, 1, 256),
                TlsConfig.clientListener(env), TlsConfig.peers(env));
    }

    private static String readToken(Path file) throws IOException {
        try (var stream = Files.newInputStream(file)) {
            byte[] data = stream.readNBytes(131);
            if (data.length > 130) throw new IllegalArgumentException("Peer token file is too large");
            return new String(data, StandardCharsets.US_ASCII).strip();
        }
    }

    private static Role clusterRole(String id) {
        return switch (id) {
            case "distributed-kv-0" -> Role.LEADER;
            case "distributed-kv-1", "distributed-kv-2" -> Role.FOLLOWER;
            default -> throw new IllegalArgumentException("Cluster requires a fixed StatefulSet identity");
        };
    }

    private static PeerAddress peer(Map<String, String> env, int slot, int port) {
        String id = "distributed-kv-" + slot;
        String host = env.getOrDefault("KV_PEER_HOST_" + slot, id);
        if (host.isBlank()) throw new IllegalArgumentException("Missing peer host");
        return new PeerAddress(id, host, integer(env, "KV_PEER_PORT_" + slot, port, 1, 65535));
    }

    private static long mebibytes(Map<String, String> env, String key, int initial, int max) {
        return integer(env, key, initial, 1, max) * 1024L * 1024L;
    }

    private static int integer(Map<String, String> env, String key, int initial, int min, int max) {
        int value = Integer.parseInt(env.getOrDefault(key, Integer.toString(initial)));
        if (value < min || value > max) throw new IllegalArgumentException("Out of range: " + key);
        return value;
    }
}

package com.distributedkv.client;

import com.distributedkv.hashing.HashRing;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/** Fixed client-side ownership. An unavailable owner never causes a key to be remapped. */
public final class StaticShardMap {
    private static final int MAX_SHARDS = 64;
    private final Map<String, URI> owners;
    private final HashRing ring = new HashRing(256);

    private StaticShardMap(Map<String, URI> owners) {
        this.owners = Map.copyOf(owners);
        owners.keySet().forEach(ring::add);
    }

    public static StaticShardMap read(Path path) throws IOException {
        var owners = new HashMap<String, URI>();
        var endpoints = new HashSet<URI>();
        try (var input = Files.newBufferedReader(path)) {
            String line;
            int lineNumber = 0;
            while ((line = input.readLine()) != null) {
                lineNumber++;
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int separator = line.indexOf('=');
                if (separator < 1) throw invalid(lineNumber);
                String id = line.substring(0, separator).strip();
                String authority = line.substring(separator + 1).strip();
                URI uri;
                try {
                    uri = URI.create("tcp://" + authority);
                } catch (IllegalArgumentException malformed) {
                    throw invalid(lineNumber);
                }
                if (!id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}")
                        || uri.getHost() == null || uri.getPort() < 1 || uri.getPort() > 65535
                        || uri.getUserInfo() != null || !uri.getPath().isEmpty()
                        || uri.getQuery() != null || uri.getFragment() != null
                        || owners.containsKey(id) || !endpoints.add(uri) || owners.size() == MAX_SHARDS) {
                    throw invalid(lineNumber);
                }
                owners.put(id, uri);
            }
        }
        if (owners.isEmpty()) throw new IOException("Shard map must declare at least one owner");
        return new StaticShardMap(owners);
    }

    private static IOException invalid(int line) {
        return new IOException("Invalid or duplicate shard ownership at line " + line);
    }

    public String owner(byte[] key) {
        return ring.owner(key).orElseThrow();
    }

    public InetSocketAddress endpoint(String id) {
        URI target = owners.get(id);
        if (target == null) throw new IllegalArgumentException("Unknown shard: " + id);
        return new InetSocketAddress(target.getHost(), target.getPort());
    }
}

package com.distributedkv.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.distributedkv.client.Client;
import com.distributedkv.client.StaticShardMap;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.server.Node;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StaticShardIT {
    @TempDir Path data;

    @Test void cliRoutesToIndependentDurableOwnersAndNeverFailsOverAKey() throws Exception {
        try (Node east = node("east")) {
            Path layout = data.resolve("shards.conf");
            String westKey;
            try (Node west = node("west")) {
                Files.writeString(layout, "east=127.0.0.1:" + east.port() + "\nwest=127.0.0.1:" + west.port() + "\n");
                StaticShardMap shards = StaticShardMap.read(layout);
                String eastKey = keyFor(shards, "east");
                westKey = keyFor(shards, "west");
                String uuid = UUID.randomUUID().toString();
                assertTrue(cli(layout, 0, "SET", eastKey, "east-value", "0", uuid).contains("status=OK index=1"));
                assertTrue(cli(layout, 0, "SET", eastKey, "east-value", "0", uuid).contains("status=OK index=1"));
                assertTrue(cli(layout, 0, "SET", westKey, "west-value").contains("status=OK index=1"));
                assertTrue(cli(layout, 0, "GET", westKey).contains("value_b64=d2VzdC12YWx1ZQ=="));
                assertEquals(Wire.Code.MISSING, directGet(east, westKey).code());
                assertEquals(Wire.Code.MISSING, directGet(west, eastKey).code());
            }
            String failure = cli(layout, 2, "SET", westKey, "new-value");
            assertTrue(failure.contains("shard=west"));
            assertEquals(Wire.Code.MISSING, directGet(east, westKey).code());
            assertEquals(1, east.database().progress().committed());
        }
    }

    @Test void rejectsDuplicateOrMalformedOwnership() throws Exception {
        Path layout = data.resolve("invalid.conf");
        for (String contents : List.of("", "a=localhost:42\na=localhost:43",
                "a=localhost:42\nb=localhost:42", "a=localhost:42/not-an-endpoint", "a=localhost:65536")) {
            Files.writeString(layout, contents);
            assertThrows(IOException.class, () -> StaticShardMap.read(layout));
        }
    }

    private Node node(String name) throws IOException {
        return new Node(Config.from(Map.of("KV_MODE", "durable", "KV_WAL", data.resolve(name + ".wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0")), Clock.systemUTC());
    }

    private static String keyFor(StaticShardMap shards, String owner) {
        for (int number = 0; number < 128; number++) {
            String key = "key-" + number;
            if (shards.owner(key.getBytes(StandardCharsets.UTF_8)).equals(owner)) return key;
        }
        throw new AssertionError("No test key for " + owner);
    }

    private static Wire.Response directGet(Node node, String key) throws IOException {
        try (Client client = new Client(new InetSocketAddress("127.0.0.1", node.port()), Duration.ofSeconds(3))) {
            return client.send(new Wire.Request(Wire.Op.GET, Wire.NO_ID, 0,
                    key.getBytes(StandardCharsets.UTF_8), new byte[0]));
        }
    }

    private String cli(Path layout, int exitCode, String... command) throws Exception {
        Path output = Files.createTempFile(data, "cli-", ".txt");
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", "target/distributed-kv-0.1.0.jar", "sharded", layout.toString()));
        args.addAll(List.of(command));
        Process process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "Sharded CLI timed out");
            String result = Files.readString(output);
            assertEquals(exitCode, process.exitValue(), result);
            return result;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

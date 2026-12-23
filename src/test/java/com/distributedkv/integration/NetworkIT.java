package com.distributedkv.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.protocol.Wire.Code;
import com.distributedkv.protocol.Wire.Op;
import com.distributedkv.protocol.Wire.Request;
import com.distributedkv.protocol.Wire.Response;
import com.distributedkv.server.NioServer;
import com.distributedkv.server.Node;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkIT {
    private static final byte[] EMPTY = new byte[0];
    private static final Pattern PORT = Pattern.compile("tcp=(\\d+)");
    @TempDir Path data;

    @Test void fragmentedBinaryFramesOrderedResponsesAndLargeRoundTrip() throws Exception {
        try (Node node = new Node(cache(), Clock.systemUTC()); Socket socket = socket(node.port())) {
            byte[] key = {0, -1, 1};
            byte[] value = new byte[Wire.MAX_VALUE];
            new java.util.Random(21).nextBytes(value);
            byte[] set = Wire.encode(new Request(Op.SET, UUID.randomUUID(), 0, key, value)).array();
            for (int i = 0; i < 8; i++) {
                socket.getOutputStream().write(set, i, 1);
                Thread.sleep(4);
            }
            socket.getOutputStream().write(set, 8, set.length - 8);
            socket.getOutputStream().write(Wire.encode(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).array());
            assertEquals(Code.OK, receive(socket).code());
            Thread.sleep(30);
            assertArrayEquals(value, receive(socket).value());
            byte[] malformed = Wire.encode(new Request(Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY)).array();
            malformed[4] = 99;
            socket.getOutputStream().write(malformed);
            assertEquals(Code.BAD_REQUEST, receive(socket).code());
            socket.getOutputStream().write(Wire.encode(new Request(Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY)).array());
            assertEquals(Code.OK, receive(socket).code());
        }
    }

    @Test void boundedConnectionsOversizedFrameAndSlowFrameDeadline() throws Exception {
        try (NioServer server = new NioServer(new InetSocketAddress("127.0.0.1", 0), 1, 1, 1,
                Duration.ofMillis(350), ignored -> Response.of(Code.OK))) {
            try (Socket slow = socket(server.port())) {
                slow.getOutputStream().write(0);
                ClusterIT.await(() -> server.connections() == 1);
                try (Socket overLimit = socket(server.port())) { assertEquals(-1, overLimit.getInputStream().read()); }
                assertEquals(-1, slow.getInputStream().read());
            }
            try (Socket oversized = socket(server.port())) {
                oversized.getOutputStream().write(ByteBuffer.allocate(4).putInt(Wire.MAX_FRAME + 1).array());
                assertEquals(-1, oversized.getInputStream().read());
            }
            try (Socket subsequent = socket(server.port())) {
                subsequent.getOutputStream().write(Wire.encode(new Request(Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY)).array());
                assertEquals(Code.OK, receive(subsequent).code());
            }
        }
    }

    @Test void concurrentReadsAndWritesOnIndependentConnections() throws Exception {
        try (Node node = new Node(cache(), Clock.systemUTC()); var threads = Executors.newFixedThreadPool(16)) {
            int port = node.port();
            byte[] shared = {27};
            var results = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 16; i++) {
                byte tag = (byte) i;
                results.add(threads.submit(() -> {
                    try (Client client = client(port)) {
                        for (int j = 0; j < 100; j++) {
                            byte[] value = new byte[64];
                            Arrays.fill(value, tag);
                            assertEquals(Code.OK, client.send(new Request(Op.SET, UUID.randomUUID(),
                                    0, shared, value)).code());
                            byte[] observed = client.send(new Request(Op.GET, Wire.NO_ID, 0, shared, EMPTY)).value();
                            assertEquals(64, observed.length);
                            for (byte item : observed) assertEquals(observed[0], item);
                        }
                    }
                    return null;
                }));
            }
            for (var result : results) result.get(10, TimeUnit.SECONDS);
            assertEquals(1, node.database().storageStats().entries());
        }
    }

    @Test void fullWorkerQueueRejectsWithoutBlockingTheSelector() throws Exception {
        var release = new CountDownLatch(1);
        try (NioServer server = new NioServer(new InetSocketAddress("127.0.0.1", 0), 4, 1, 1,
                Duration.ofSeconds(5), ignored -> {
                    try { release.await(3, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return Response.of(Code.OK);
                })) {
            byte[] ping = Wire.encode(new Request(Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY)).array();
            try (Socket first = socket(server.port()); Socket second = socket(server.port());
                 Socket excess = socket(server.port())) {
                first.getOutputStream().write(ping);
                ClusterIT.await(() -> server.activeWorkers() == 1);
                second.getOutputStream().write(ping);
                ClusterIT.await(() -> server.queuedRequests() == 1);
                excess.getOutputStream().write(ping);
                assertEquals(Code.UNAVAILABLE, receive(excess).code());
                assertEquals(1, server.workerRejections());
                release.countDown();
                assertEquals(Code.OK, receive(first).code());
                assertEquals(Code.OK, receive(second).code());
                assertEquals(2, server.dequeued());
                assertTrue(server.queueWaitNanos() > 0);
                assertTrue(server.workerBusyNanos() > 0);
            } finally {
                release.countDown();
            }
        }
    }

    @Test void loopbackStateAndMetricsReflectOnlyCommittedWork() throws Exception {
        Config config = Config.from(Map.of("KV_MODE", "durable", "KV_WAL", data.resolve("state.wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
        try (Node node = new Node(config, Clock.systemUTC());
             Client cli = client(node.port()); HttpClient http = HttpClient.newHttpClient()) {
            byte[] key = {42};
            var write = new Request(Op.SET, UUID.randomUUID(), 0, key, new byte[]{7});
            assertEquals(1, cli.send(write).index());
            assertEquals(1, cli.send(write).index());

            String base = "http://127.0.0.1:" + node.httpPort();
            var state = http.send(HttpRequest.newBuilder(URI.create(base + "/local/state")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, state.statusCode());
            assertEquals("committed=1 applied=1 last=1 sha256=" + node.database().stateHash() + "\n", state.body());

            var metrics = http.send(HttpRequest.newBuilder(URI.create(base + "/metrics")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            assertTrue(metrics.contains("kv_wal_syncs_total 2\n"));
            assertTrue(metrics.contains("kv_mutation_lock_attempts_total 2\n"));
            assertTrue(metrics.contains("kv_deduplicated_requests_total 1\n"));
            assertTrue(metrics.contains("kv_worker_rejections_total{listener=\"client\"} 0\n"));
            assertTrue(metrics.contains("kv_client_worker_queue_limit 64\n"));
            assertTrue(metrics.contains("kv_client_worker_dequeues_total 2\n"));
            assertFalse(metrics.contains(node.database().stateHash()));
        }
    }

    @Test void killedLeaderDoesNotExposeOrOverwriteUncommittedEntry() throws Exception {
        try (ServerSocket firstPeer = new ServerSocket(0); ServerSocket secondPeer = new ServerSocket(0)) {
            byte[] key = {8};
            var pending = new Request(Op.SET, UUID.randomUUID(), 0, key, new byte[]{9});
            Map<String, String> cluster = Map.of("KV_MODE", "cluster", "KV_ID", "distributed-kv-0",
                    "KV_PEER_TOKEN", UUID.randomUUID().toString(), "KV_PEER_HOST_1", "127.0.0.1",
                    "KV_PEER_HOST_2", "127.0.0.1", "KV_PEER_PORT_1", "" + firstPeer.getLocalPort(),
                    "KV_PEER_PORT_2", "" + secondPeer.getLocalPort(), "KV_PEER_TIMEOUT_MS", "80");
            Process first = start("before-commit", cluster);
            try {
                try (Client cli = client(discoveredPort(first, "before-commit"))) {
                    assertEquals(Code.UNKNOWN, cli.send(pending).code());
                    assertEquals(Code.MISSING, cli.send(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).code());
                }
            } finally {
                first.destroyForcibly();
                assertTrue(first.waitFor(5, TimeUnit.SECONDS));
            }
            Process restarted = start("pending-restart", cluster);
            try {
                try (Client cli = client(discoveredPort(restarted, "pending-restart"))) {
                    assertEquals(Code.MISSING, cli.send(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).code());
                    assertEquals(Code.UNAVAILABLE, cli.send(new Request(Op.DELETE, UUID.randomUUID(),
                            0, key, EMPTY)).code());
                    assertEquals(Code.UNKNOWN, cli.send(pending).code());
                }
            } finally {
                restarted.destroyForcibly();
                assertTrue(restarted.waitFor(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test void abruptlyKilledProcessPreservesAcknowledgedAndLostResponseMutations() throws Exception {
        byte[] key = {10};
        Request set = new Request(Op.SET, UUID.randomUUID(), 0, key, new byte[]{42});
        Request delete = new Request(Op.DELETE, UUID.randomUUID(), 0, key, EMPTY);
        Process first = start("first");
        try {
            int port = discoveredPort(first, "first");
            try (Client cli = client(port); Socket unobserved = socket(port)) {
                assertEquals(1, cli.send(set).index());
                unobserved.getOutputStream().write(Wire.encode(delete).array());
                // Observe the independent committed read while leaving the DELETE response unread.
                boolean missing = false;
                for (int attempt = 0; attempt < 100; attempt++) {
                    if (cli.send(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).code() == Code.MISSING) {
                        missing = true;
                        break;
                    }
                    Thread.sleep(10);
                }
                assertTrue(missing);
            }
        } finally {
            first.destroyForcibly();
            assertTrue(first.waitFor(5, TimeUnit.SECONDS));
        }
        Process restarted = start("restarted");
        try {
            try (Client cli = client(discoveredPort(restarted, "restarted"))) {
                assertEquals(Code.MISSING, cli.send(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).code());
                assertEquals(1, cli.send(set).index());
                assertEquals(2, cli.send(delete).index());
                assertEquals(Code.CONFLICT, cli.send(new Request(Op.SET, set.id(), 1, key, new byte[]{42})).code());
                assertEquals(Code.MISSING, cli.send(new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY)).code());
            }
        } finally {
            restarted.destroyForcibly();
            assertTrue(restarted.waitFor(5, TimeUnit.SECONDS));
        }
    }

    private static Config cache() throws IOException {
        return Config.from(Map.of("KV_MODE", "cache", "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
    }

    private Process start(String label) throws IOException {
        return start(label, Map.of());
    }

    private Process start(String label, Map<String, String> overrides) throws IOException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        String jar = Path.of("target", "distributed-kv-0.1.0.jar").toAbsolutePath().toString();
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-jar", jar, "server")
                .redirectErrorStream(true).redirectOutput(data.resolve(label + ".txt").toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("KV_"));
        builder.environment().putAll(Map.of("KV_MODE", "durable", "KV_WAL", data.resolve("process.wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
        builder.environment().putAll(overrides);
        return builder.start();
    }

    private int discoveredPort(Process process, String label) throws Exception {
        Path log = data.resolve(label + ".txt");
        for (int attempt = 0; attempt < 200 && process.isAlive(); attempt++) {
            var match = PORT.matcher(Files.readString(log));
            if (match.find()) return Integer.parseInt(match.group(1));
            Thread.sleep(25);
        }
        throw new AssertionError("Database process did not listen: " + Files.readString(log));
    }

    private static Socket socket(int port) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(3000);
        socket.setTcpNoDelay(true);
        return socket;
    }
    private static Client client(int port) throws IOException {
        return new Client(new InetSocketAddress("127.0.0.1", port), Duration.ofSeconds(4));
    }
    private static Response receive(Socket socket) throws IOException {
        var stream = new DataInputStream(socket.getInputStream());
        int size = stream.readInt();
        assertTrue(Wire.validFrameSize(size));
        return Wire.decodeResponse(ByteBuffer.wrap(stream.readNBytes(size)));
    }
}

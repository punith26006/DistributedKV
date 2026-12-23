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
import com.distributedkv.wal.Mutation;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClusterIT {
    private static final byte[] EMPTY = new byte[0];
    // A disposable per-run credential, intentionally never printed.
    private final String token = UUID.randomUUID().toString();
    @TempDir Path data;

    @Test void quorumLossHidesPendingAndRestartReconcilesWithoutOvertaking() throws Exception {
        try (ServerSocket firstDown = reserved(); ServerSocket secondDown = reserved()) {
            int firstPort = firstDown.getLocalPort();
            int secondPort = secondDown.getLocalPort();
            Config leaderConfig = config(0, firstPort, secondPort, 7412);
            Request initial = set("stable", "confirmed");
            Request uncertain = set("pending", "hidden-until-commit");
            try (Node leader = new Node(leaderConfig, Clock.systemUTC())) {
                release(firstDown);
                try (Node first = launch(1, firstPort)) {
                    assertEquals(1, send(leader.port(), initial).index());
                    await(() -> first.database().progress().applied() == 1);
                    assertEquals(Code.NOT_LEADER, send(first.port(), set("forbidden", "value")).code());
                }
                assertEquals(Code.UNKNOWN, send(leader.port(), uncertain).code());
                assertEquals(1, leader.database().progress().applied());
                assertEquals(2, leader.database().progress().last());
                assertEquals(Code.MISSING, send(leader.port(), request(Op.GET, "pending")).code());
                assertEquals(Code.UNAVAILABLE, send(leader.port(), set("later", "blocked")).code());
                assertEquals(Code.CONFLICT, send(leader.port(), new Request(Op.SET, uncertain.id(), 0,
                        bytes("pending"), bytes("different"))).code());
                await(() -> !leader.database().ready());
                assertEquals(200, http(leader, "/live").statusCode());
                assertEquals(503, http(leader, "/ready").statusCode());
            }
            release(secondDown);
            try (Node leader = new Node(leaderConfig, Clock.systemUTC()); Node second = launch(2, secondPort)) {
                await(() -> leader.database().progress().applied() == 2);
                assertEquals(2, send(leader.port(), uncertain).index());
                await(() -> second.database().progress().applied() == 2);
                try (Node first = launch(1, firstPort)) {
                    await(() -> first.database().progress().applied() == 2);
                    assertEquals(leader.database().progress(), first.database().progress());
                    assertEquals(leader.database().progress(), second.database().progress());
                    String digest = leader.database().stateHash();
                    assertEquals(digest, first.database().stateHash());
                    assertEquals(digest, second.database().stateHash());
                    assertArrayEquals(bytes("confirmed"), send(leader.port(), request(Op.GET, "stable")).value());
                    String metrics = http(leader, "/metrics").body();
                    assertTrue(metrics.contains("kv_applied_index 2"));
                    assertTrue(metrics.contains("kv_deduplicated_requests_total 1"));
                    assertTrue(metrics.contains("kv_requests_total{op=\"get\",code=\"ok\"} 1"));
                    assertFalse(metrics.contains(token));
                    assertFalse(metrics.contains(uncertain.id().toString()));
                }
            }
        }
    }

    @Test void followersAuthenticateAndRejectConflictingIndexes() throws Exception {
        try (ServerSocket socket = reserved()) {
            int port = socket.getLocalPort();
            release(socket);
            try (Node follower = launch(1, port)) {
                byte[] credentials = bytes("distributed-kv/distributed-kv-0:" + token);
                byte[] payload = Mutation.from(set("a", "b"), 10).encode();
                assertEquals(Code.UNAUTHORIZED, send(port, peer(Op.APPEND, 1, bytes("invalid"), payload)).code());
                assertEquals(Code.UNAUTHORIZED, send(follower.port(), peer(Op.APPEND, 1, credentials, payload)).code());
                assertEquals(Code.CONFLICT, send(port, peer(Op.APPEND, 2, credentials, payload)).code());
                assertEquals(Code.CONFLICT, send(port, peer(Op.COMMIT, 1, credentials, EMPTY)).code());
                assertEquals(Code.OK, send(port, peer(Op.APPEND, 1, credentials, payload)).code());
                assertEquals(Code.OK, send(port, peer(Op.APPEND, 1, credentials, payload)).code());
                byte[] other = Mutation.from(set("a", "c"), 10).encode();
                assertEquals(Code.CONFLICT, send(port, peer(Op.APPEND, 1, credentials, other)).code());
                assertEquals(0, follower.database().progress().applied());
                assertEquals(Code.OK, send(port, peer(Op.COMMIT, 1, credentials, EMPTY)).code());
                assertEquals(Code.OK, send(port, peer(Op.COMMIT, 1, credentials, EMPTY)).code());
                assertEquals(1, follower.database().progress().applied());
            }
        }
    }

    @Test void followerCatchesUpAcrossSeveralBatches() throws Exception {
        try (ServerSocket firstSlot = reserved(); ServerSocket secondSlot = reserved()) {
            int firstPort = firstSlot.getLocalPort();
            int secondPort = secondSlot.getLocalPort();
            release(firstSlot);
            try (Node first = launch(1, firstPort);
                 Node leader = new Node(config(0, firstPort, secondPort, 7412), Clock.systemUTC())) {
                for (int i = 1; i <= 25; i++) {
                    Response write = send(leader.port(), set("multi-" + i, "value-" + i));
                    assertEquals(Code.OK, write.code());
                    assertEquals(i, write.index());
                }
                await(() -> first.database().progress().applied() == 25);
                release(secondSlot);
                try (Node second = launch(2, secondPort)) {
                    await(() -> second.database().progress().applied() == 25);
                    assertEquals(leader.database().progress(), second.database().progress());
                    assertEquals(leader.database().stateHash(), second.database().stateHash());
                    await(() -> leader.database().peers().get(1).catchupNanos() > 0);
                }
            }
        }
    }

    @Test void delayedLiveFollowerTimesOutThenHealsWithoutDuplicateCommit() throws Exception {
        try (ServerSocket actual = reserved(); ServerSocket unavailable = reserved()) {
            int actualPort = actual.getLocalPort();
            release(actual);
            try (Node follower = launch(1, actualPort)) {
                AtomicBoolean delay = new AtomicBoolean();
                try (NioServer route = new NioServer(new InetSocketAddress("127.0.0.1", 0), 16, 4, 16,
                        Duration.ofSeconds(3), request -> {
                            if (delay.get() && request.op() == Op.APPEND) {
                                try { Thread.sleep(260); }
                                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            }
                            return follower.database().peer(request);
                        });
                     Node leader = new Node(config(0, route.port(), unavailable.getLocalPort(), 7412),
                             Clock.systemUTC())) {
                    await(() -> leader.database().ready());
                    delay.set(true);
                    Request write = set("during-partition", "ok");
                    assertEquals(Code.UNKNOWN, send(leader.port(), write).code());
                    assertEquals(Code.MISSING, send(leader.port(), request(Op.GET, "during-partition")).code());
                    await(() -> !leader.database().ready());
                    assertTrue(follower.database().healthy());
                    delay.set(false);
                    await(() -> leader.database().progress().applied() == 1);
                    await(() -> follower.database().progress().applied() == 1);
                    assertEquals(1, send(leader.port(), write).index());
                    assertEquals(leader.database().stateHash(), follower.database().stateHash());
                }
            }
        }
    }

    private Config config(int id, int one, int two, int peerPort) throws Exception {
        var env = new HashMap<>(Map.of("KV_MODE", "cluster", "KV_ID", "distributed-kv-" + id,
                "KV_PEER_TOKEN", token, "KV_WAL", data.resolve("node-" + id + ".wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0", "KV_HEARTBEAT_MS", "120",
                "KV_PEER_TIMEOUT_MS", "150", "KV_PEER_PORT", "" + peerPort));
        env.put("KV_PEER_HOST_1", "127.0.0.1");
        env.put("KV_PEER_HOST_2", "127.0.0.1");
        env.put("KV_PEER_PORT_1", "" + one);
        env.put("KV_PEER_PORT_2", "" + two);
        return Config.from(env);
    }

    private Node launch(int id, int peerPort) throws Exception {
        return new Node(config(id, 7412, 7412, peerPort), Clock.systemUTC());
    }

    private static ServerSocket reserved() throws Exception {
        return new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
    }

    private static void release(ServerSocket socket) throws Exception { socket.close(); }

    private static HttpResponse<String> http(Node node, String path) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + node.httpPort() + path))
                    .timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static Response send(int port, Request request) throws Exception {
        try (Client client = new Client(new InetSocketAddress("127.0.0.1", port), Duration.ofSeconds(4))) {
            return client.send(request);
        }
    }

    private static Request peer(Op op, long index, byte[] auth, byte[] payload) {
        return new Request(op, Wire.NO_ID, index, auth, payload);
    }
    private static Request request(Op op, String key) {
        return new Request(op, Wire.NO_ID, 0, bytes(key), EMPTY);
    }
    private static Request set(String key, String value) {
        return new Request(Op.SET, UUID.randomUUID(), 0, bytes(key), bytes(value));
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(7).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(condition.getAsBoolean(), "condition did not converge before deadline");
    }
}

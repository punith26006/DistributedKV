package com.distributedkv.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.protocol.Wire.*;
import com.distributedkv.server.NioServer;
import com.distributedkv.server.Node;
import com.distributedkv.transport.TlsConfig;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TlsIT {
    private static final byte[] EMPTY = new byte[0];
    private static final Request PING = new Request(Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    @TempDir static Path base;
    @TempDir Path data;

    @BeforeAll static void certificates() throws Exception { TlsTestCertificates.generate(base.resolve("certs")); }

    @Test void clientChecksTrustAndHostnameAndPlaintextIsRejected() throws Exception {
        var env = new HashMap<>(Map.of("KV_MODE", "durable", "KV_WAL", data.resolve("node.wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
        configure(env, "KV_CLIENT_TLS", "distributed-kv-0");
        try (var node = new Node(Config.from(env), Clock.systemUTC())) {
            var trusted = clientTrust("ca.pem");
            try (var client = new Client(endpoint(node.port()), TIMEOUT, trusted, null)) {
                byte[] value = new byte[Wire.MAX_VALUE];
                new java.util.Random(48).nextBytes(value);
                Request set = new Request(Op.SET, UUID.randomUUID(), 0, new byte[]{3}, value);
                assertEquals(Code.OK, client.send(set).code());
                assertArrayEquals(value, client.send(new Request(Op.GET, Wire.NO_ID, 0, set.key(), EMPTY)).value());
                assertEquals(Code.OK, client.send(PING).code());
            }
            assertThrows(IOException.class, () -> ping(endpoint(node.port()), clientTrust("untrusted.pem")));
            var wrong = InetAddress.getByAddress("wrong.invalid", new byte[]{127, 0, 0, 1});
            assertThrows(IOException.class, () -> ping(new InetSocketAddress(wrong, node.port()), trusted));
            assertThrows(IOException.class, () -> ping(endpoint(node.port()), null));
            assertThrows(IOException.class, () -> TlsConfig.clientTrust(Map.of("KV_CLIENT_TLS", "required")));
        }
    }

    @Test void saturatedTlsAdmissionLeavesEstablishedClientAndReleasesSlots() throws Exception {
        var environment = new HashMap<String, String>();
        configure(environment, "KV_CLIENT_TLS", "distributed-kv-0");
        try (var server = new NioServer(endpoint(0), 16, 2, 2, Duration.ofSeconds(8),
                     request -> Response.of(Code.OK), TlsConfig.clientListener(environment), null);
             var client = new Client(endpoint(server.port()), TIMEOUT, clientTrust("ca.pem"), null)) {
            var idle = new ArrayList<Socket>();
            try {
                for (int i = 0; i < 8; i++) idle.add(new Socket("127.0.0.1", server.port()));
                ClusterIT.await(() -> server.connections() == 9);
                try (var overflow = new Socket("127.0.0.1", server.port())) {
                    overflow.setSoTimeout(2000);
                    assertEquals(-1, overflow.getInputStream().read());
                }
                assertEquals(1, server.tlsHandshakeRejections());
                assertEquals(Code.OK, client.send(PING).code());
                for (Socket socket : idle) {
                    socket.setSoTimeout(6500);
                    assertEquals(-1, socket.getInputStream().read());
                }
                assertEquals(8, server.tlsHandshakeFailures());
            } finally {
                for (Socket socket : idle) socket.close();
            }
            ClusterIT.await(() -> server.connections() == 1);
            assertEquals(Code.OK, ping(endpoint(server.port()), clientTrust("ca.pem")).code());
        }
    }

    @Test void mutualTlsRejectsWrongRolesThenReplicatesAndRecoversQuorum() throws Exception {
        int[] peerPorts = new int[2];
        try (var first = new ServerSocket(0); var second = new ServerSocket(0)) {
            peerPorts[0] = first.getLocalPort();
            peerPorts[1] = second.getLocalPort();
        }
        String token = UUID.randomUUID().toString();
        Config[] configs = new Config[3];
        Node[] cluster = new Node[3];
        for (int i = 0; i < configs.length; i++) {
            String identity = "distributed-kv-" + i;
            var env = new HashMap<>(Map.of("KV_MODE", "cluster", "KV_ID", identity, "KV_PEER_TOKEN", token,
                    "KV_WAL", data.resolve(identity + ".wal").toString(), "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0",
                    "KV_PEER_TIMEOUT_MS", "500", "KV_HEARTBEAT_MS", "200"));
            if (i > 0) env.put("KV_PEER_PORT", "" + peerPorts[i - 1]);
            for (int peer = 1; peer <= 2; peer++) {
                env.put("KV_PEER_HOST_" + peer, "127.0.0.1");
                env.put("KV_PEER_PORT_" + peer, "" + peerPorts[peer - 1]);
            }
            configure(env, "KV_PEER_TLS", identity);
            configs[i] = Config.from(env);
        }
        byte[] credential = configs[0].credential();
        var status = new Request(Op.STATUS, Wire.NO_ID, 0, credential, EMPTY);
        try {
            cluster[1] = new Node(configs[1], Clock.systemUTC());
            cluster[2] = new Node(configs[2], Clock.systemUTC());
            var unauthorized = new HashMap<String, String>();
            configure(unauthorized, "KV_PEER_TLS", "unapproved");
            assertThrows(IOException.class, () -> {
                try (var client = new Client(endpoint(peerPorts[0]), TIMEOUT, TlsConfig.peers(unauthorized),
                        "distributed-kv-1")) { client.send(status); }
            });
            assertThrows(IOException.class, () -> {
                try (var client = new Client(endpoint(peerPorts[0]), TIMEOUT, clientTrust("ca.pem"),
                        "distributed-kv-1")) { client.send(status); }
            });
            try (var client = new Client(endpoint(peerPorts[0]), TIMEOUT, configs[0].peerTls(), "distributed-kv-1")) {
                assertEquals(Code.UNAUTHORIZED, client.send(new Request(Op.STATUS, Wire.NO_ID, 0, EMPTY, EMPTY)).code());
                assertEquals(Code.OK, client.send(status).code());
            }
            cluster[0] = new Node(configs[0], Clock.systemUTC());
            ClusterIT.await(() -> cluster[0].database().quorum());
            assertEquals(1, write(cluster[0], (byte) 1).index());
            ClusterIT.await(() -> cluster[1].database().progress().applied() == 1
                    && cluster[2].database().progress().applied() == 1);
            cluster[1].close();
            cluster[1] = null;
            assertEquals(2, write(cluster[0], (byte) 2).index());
            cluster[1] = new Node(configs[1], Clock.systemUTC());
            ClusterIT.await(() -> cluster[1].database().progress().applied() == 2);
            cluster[1].close();
            cluster[1] = null;
            cluster[2].close();
            cluster[2] = null;
            assertEquals(Code.UNKNOWN, write(cluster[0], (byte) 3).code());
            assertEquals(2, cluster[0].database().progress().applied());
            cluster[1] = new Node(configs[1], Clock.systemUTC());
            cluster[2] = new Node(configs[2], Clock.systemUTC());
            ClusterIT.await(() -> java.util.Arrays.stream(cluster).allMatch(n -> n.database().progress().applied() == 3));
            String digest = cluster[0].database().stateHash();
            assertEquals(digest, cluster[1].database().stateHash());
            assertEquals(digest, cluster[2].database().stateHash());
        } finally {
            for (Node node : cluster) if (node != null) node.close();
        }
    }

    private static Response write(Node node, byte key) throws IOException {
        try (var client = new Client(endpoint(node.port()), TIMEOUT)) {
            return client.send(new Request(Op.SET, UUID.randomUUID(), 0, new byte[]{key}, new byte[]{key}));
        }
    }

    private static Response ping(InetSocketAddress endpoint, TlsConfig config) throws IOException {
        try (var client = new Client(endpoint, TIMEOUT, config, null)) { return client.send(PING); }
    }

    private static InetSocketAddress endpoint(int port) { return new InetSocketAddress("127.0.0.1", port); }

    private static TlsConfig clientTrust(String filename) throws IOException {
        return TlsConfig.clientTrust(Map.of("KV_CLIENT_TLS", "required", "KV_CLIENT_TLS_CA_FILE",
                base.resolve("certs").resolve(filename).toString()));
    }

    private static void configure(Map<String, String> env, String prefix, String id) {
        Path root = base.resolve("certs").resolve(id);
        env.put(prefix, "required");
        env.put(prefix + "_KEYSTORE", root.resolve("identity.p12").toString());
        env.put(prefix + "_PASSWORD_FILE", root.resolve("password").toString());
        env.put(prefix + "_CA_FILE", root.resolve("ca.pem").toString());
    }
}

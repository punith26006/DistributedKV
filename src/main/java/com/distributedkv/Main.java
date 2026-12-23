package com.distributedkv;

import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.server.Node;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

public final class Main {
    private static final byte[] EMPTY = new byte[0];

    private Main() {}

    public static void main(String[] args) {
        try {
            if (args.length == 1 && args[0].equals("server")) {
                runServer();
            } else if (args.length >= 4 && args[0].equals("client")) {
                System.exit(runClient(args));
            } else {
                System.err.println("Usage: server | client HOST PORT PING|GET|SET|DELETE [KEY] [VALUE] [TTL_MS] [UUID]");
                System.exit(2);
            }
        } catch (Exception e) {
            System.err.println(e.getClass().getSimpleName() + ": " + e.getMessage());
            System.exit(2);
        }
    }

    private static void runServer() throws Exception {
        // Bound idle HTTP sockets in the JDK HTTP server before it is initialized.
        System.setProperty("sun.net.httpserver.maxConnections", "32");
        System.setProperty("sun.net.httpserver.maxReqTime", "5");
        System.setProperty("sun.net.httpserver.maxRspTime", "5");
        Config config = Config.from(System.getenv());
        Node node = new Node(config, Clock.systemUTC());
        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(() -> {
            try { node.close(); }
            catch (java.io.IOException e) { System.err.println("Node shutdown failed"); }
            finally { stopped.countDown(); }
        }));
        System.out.printf("role=%s tcp=%d http=%d%n", config.role(), node.port(), node.httpPort());
        stopped.await();
    }

    private static int runClient(String[] args) throws java.io.IOException {
        Wire.Op op = Wire.Op.valueOf(args[3].toUpperCase(Locale.ROOT));
        int maximum = switch (op) {
            case PING -> 4;
            case GET -> 5;
            case DELETE -> 6;
            case SET -> 8;
            default -> throw new IllegalArgumentException("Unsupported command");
        };
        int minimum = op == Wire.Op.SET ? 6 : (op == Wire.Op.PING ? 4 : 5);
        if (args.length < minimum || args.length > maximum) throw new IllegalArgumentException("Invalid arguments");
        byte[] key = args.length >= 5 ? bytes(args[4]) : EMPTY;
        byte[] value = op == Wire.Op.SET ? bytes(args[5]) : EMPTY;
        long ttl = op == Wire.Op.SET && args.length >= 7 ? Long.parseLong(args[6]) : 0;
        UUID id = switch (op) {
            case DELETE -> args.length == 6 ? UUID.fromString(args[5]) : UUID.randomUUID();
            case SET -> args.length == 8 ? UUID.fromString(args[7]) : UUID.randomUUID();
            default -> Wire.NO_ID;
        };
        if (op.mutation()) System.out.println("request_id=" + id);
        try (Client client = new Client(new InetSocketAddress(args[1], Integer.parseInt(args[2])),
                Duration.ofSeconds(10))) {
            Wire.Response response = client.send(new Wire.Request(op, id, ttl, key, value));
            System.out.printf("status=%s index=%d%n", response.code(), response.index());
            if (op == Wire.Op.GET && response.code() == Wire.Code.OK) {
                System.out.println("value_b64=" + Base64.getEncoder().encodeToString(response.value()));
            }
            return response.code() == Wire.Code.OK ? 0 : 1;
        }
    }

    private static byte[] bytes(String value) {
        return value.startsWith("b64:") ? Base64.getDecoder().decode(value.substring(4))
                : value.getBytes(StandardCharsets.UTF_8);
    }
}

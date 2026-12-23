package com.distributedkv;

import com.distributedkv.client.Client;
import com.distributedkv.client.StaticShardMap;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.server.Node;
import com.distributedkv.transport.TlsConfig;
import com.distributedkv.wal.Wal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
            } else if (args.length == 2 && args[0].equals("inspect-wal")) {
                var result = Wal.inspect(Path.of(args[1]));
                System.out.printf(Locale.ROOT, "{\"walVersion\":%d,\"ownerBase64\":\"%s\",\"committedIndex\":%d,"
                        + "\"lastIndex\":%d,\"bytes\":%d}%n", result.version(), result.ownerBase64(),
                        result.committed(), result.last(), result.bytes());
            } else if (args.length >= 4 && args[0].equals("client")) {
                Wire.Request request = parseRequest(args, 3);
                System.exit(exchange(new InetSocketAddress(args[1], Integer.parseInt(args[2])), request));
            } else if (args.length >= 3 && args[0].equals("sharded")) {
                Wire.Request request = parseRequest(args, 2);
                if (request.op() == Wire.Op.PING) throw new IllegalArgumentException("Shard routing requires a key");
                StaticShardMap shards = StaticShardMap.read(Path.of(args[1]));
                String owner = shards.owner(request.key());
                System.out.println("shard=" + owner);
                System.exit(exchange(shards.endpoint(owner), request));
            } else {
                System.err.println("Usage: server | client HOST PORT COMMAND [ARGS] | sharded OWNERS COMMAND [ARGS]"
                        + " | inspect-wal PATH");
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
            try {
                node.close();
                System.out.println("shutdown=complete");
            }
            catch (java.io.IOException e) { System.err.println("Node shutdown failed"); }
            finally { stopped.countDown(); }
        }));
        System.out.printf("role=%s tcp=%d http=%d%n", config.role(), node.port(), node.httpPort());
        stopped.await();
    }

    private static Wire.Request parseRequest(String[] args, int start) {
        Wire.Op op = Wire.Op.valueOf(args[start].toUpperCase(Locale.ROOT));
        int maximum = switch (op) {
            case PING -> 1;
            case GET -> 2;
            case DELETE -> 3;
            case SET -> 5;
            default -> throw new IllegalArgumentException("Unsupported command");
        };
        int minimum = op == Wire.Op.SET ? 3 : (op == Wire.Op.PING ? 1 : 2);
        int count = args.length - start;
        if (count < minimum || count > maximum) throw new IllegalArgumentException("Invalid arguments");
        byte[] key = count >= 2 ? bytes(args[start + 1]) : EMPTY;
        byte[] value = op == Wire.Op.SET ? bytes(args[start + 2]) : EMPTY;
        long ttl = op == Wire.Op.SET && count >= 4 ? Long.parseLong(args[start + 3]) : 0;
        UUID id = switch (op) {
            case DELETE -> count == 3 ? UUID.fromString(args[start + 2]) : UUID.randomUUID();
            case SET -> count == 5 ? UUID.fromString(args[start + 4]) : UUID.randomUUID();
            default -> Wire.NO_ID;
        };
        return new Wire.Request(op, id, ttl, key, value);
    }

    private static int exchange(InetSocketAddress target, Wire.Request request) throws java.io.IOException {
        if (request.op().mutation()) System.out.println("request_id=" + request.id());
        try (Client client = new Client(target, Duration.ofSeconds(10), TlsConfig.clientTrust(System.getenv()), null)) {
            Wire.Response response = client.send(request);
            System.out.printf("status=%s index=%d%n", response.code(), response.index());
            if (request.op() == Wire.Op.GET && response.code() == Wire.Code.OK) {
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

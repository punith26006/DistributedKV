package com.distributedkv.grpc;

import static org.junit.jupiter.api.Assertions.*;

import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.grpc.proto.DeleteRequest;
import com.distributedkv.grpc.proto.GetRequest;
import com.distributedkv.grpc.proto.KeyValueGrpc;
import com.distributedkv.grpc.proto.Outcome;
import com.distributedkv.grpc.proto.PingRequest;
import com.distributedkv.grpc.proto.SetRequest;
import com.distributedkv.protocol.Wire;
import com.distributedkv.server.NioServer;
import com.distributedkv.server.Node;
import com.google.protobuf.ByteString;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.nio.file.Files;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GrpcGatewayTest {
    @TempDir Path data;

    @Test
    void grpcAndNioShareCommittedStateAndRequestIdentity() throws Exception {
        Config config = Config.from(Map.of("KV_MODE", "durable", "KV_WAL", data.resolve("grpc.wal").toString(),
                "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
        try (Node node = new Node(config, Clock.systemUTC());
             GrpcGateway gateway = new GrpcGateway(0, address(node.port()));
             Client tcp = new Client(address(node.port()), Duration.ofSeconds(5))) {
            ManagedChannel channel = channel(gateway);
            try {
                var stub = KeyValueGrpc.newBlockingStub(channel);
                var key = ByteString.copyFrom(new byte[]{0, -1, 9});
                var value = ByteString.copyFrom(new byte[]{7, -2, 0});
                UUID id = UUID.randomUUID();
                var write = SetRequest.newBuilder().setKey(key).setValue(value).setRequestId(id.toString()).build();
                assertEquals(Outcome.OK, stub.withDeadlineAfter(5, TimeUnit.SECONDS)
                        .ping(PingRequest.getDefaultInstance()).getOutcome());
                assertEquals(1, stub.withDeadlineAfter(5, TimeUnit.SECONDS).set(write).getCommittedIndex());

                var duplicate = tcp.send(new Wire.Request(Wire.Op.SET, id, 0, key.toByteArray(), value.toByteArray()));
                assertEquals(Wire.Code.OK, duplicate.code());
                assertEquals(1, duplicate.index());
                var conflict = stub.withDeadlineAfter(5, TimeUnit.SECONDS)
                        .set(write.toBuilder().setValue(ByteString.EMPTY).build());
                assertEquals(Outcome.CONFLICT, conflict.getOutcome());
                var get = GetRequest.newBuilder().setKey(key).build();
                assertEquals(value, stub.withDeadlineAfter(5, TimeUnit.SECONDS).get(get).getValue());
                var rejected = assertThrows(StatusRuntimeException.class, () -> stub.withDeadlineAfter(5, TimeUnit.SECONDS)
                        .set(write.toBuilder().clearRequestId().build()));
                assertEquals(Status.Code.INVALID_ARGUMENT, rejected.getStatus().getCode());
                assertEquals(2, stub.withDeadlineAfter(5, TimeUnit.SECONDS).delete(DeleteRequest.newBuilder()
                        .setKey(key).setRequestId(UUID.randomUUID().toString()).build()).getCommittedIndex());
                assertEquals(Outcome.MISSING, stub.withDeadlineAfter(5, TimeUnit.SECONDS).get(get).getOutcome());
            } finally {
                channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void backendDelayProducesABoundedGrpcDeadline() throws Exception {
        var release = new CountDownLatch(1);
        var enteredBackend = new CountDownLatch(1);
        try (NioServer slow = new NioServer(address(0), 8, 2, 8, Duration.ofSeconds(5), request -> {
            if (request.op() == Wire.Op.GET) {
                enteredBackend.countDown();
                try { release.await(4, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return Wire.Response.of(Wire.Code.OK);
        }); GrpcGateway gateway = new GrpcGateway(0, address(slow.port()))) {
            ManagedChannel channel = channel(gateway);
            try {
                var stub = KeyValueGrpc.newBlockingStub(channel);
                assertEquals(Outcome.OK, stub.withDeadlineAfter(20, TimeUnit.SECONDS)
                        .ping(PingRequest.getDefaultInstance()).getOutcome());
                var timeout = assertThrows(StatusRuntimeException.class, () -> stub.withDeadlineAfter(1500, TimeUnit.MILLISECONDS)
                        .get(GetRequest.newBuilder().setKey(ByteString.copyFromUtf8("delayed")).build()));
                assertEquals(0, enteredBackend.getCount(), "The deadline must expire with a backend request in flight");
                assertEquals(Status.Code.DEADLINE_EXCEEDED, timeout.getStatus().getCode());
            } finally {
                release.countDown();
                channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            }
        }
    }

    private static InetSocketAddress address(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    @Test
    void tlsValidatesTheServerCertificateAndRejectsPlaintext() throws Exception {
        var keyStorePath = data.resolve("test.p12");
        var keyTool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        String password = "test-only";
        var generated = new ProcessBuilder(keyTool.toString(), "-genkeypair", "-alias", "gateway", "-keyalg", "RSA",
                "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", keyStorePath.toString(), "-storepass", password, "-noprompt").inheritIO().start();
        assertTrue(generated.waitFor(25, TimeUnit.SECONDS));
        assertEquals(0, generated.exitValue());
        var store = KeyStore.getInstance(keyStorePath.toFile(), password.toCharArray());
        var cert = writePem("CERTIFICATE", store.getCertificate("gateway").getEncoded(), "certificate.pem");
        var key = writePem("PRIVATE KEY", store.getKey("gateway", password.toCharArray()).getEncoded(), "key.pem");
        var forwarded = new AtomicInteger();
        try (var backend = new NioServer(address(0), 4, 1, 2, Duration.ofSeconds(5), request -> {
            forwarded.incrementAndGet();
            return Wire.Response.of(Wire.Code.OK);
        }); var gateway = new GrpcGateway(0, address(backend.port()), cert, key)) {
            var trusted = GrpcSslContexts.forClient().trustManager(cert.toFile()).build();
            assertPing(NettyChannelBuilder.forAddress("127.0.0.1", gateway.port()).sslContext(trusted).build(), true);
            assertPing(NettyChannelBuilder.forAddress("127.0.0.1", gateway.port()).sslContext(trusted)
                    .overrideAuthority("wrong.example").build(), false);
            assertPing(NettyChannelBuilder.forAddress("127.0.0.1", gateway.port()).useTransportSecurity().build(), false);
            assertPing(channel(gateway), false);
            assertEquals(1, forwarded.get());
        }
    }

    private Path writePem(String label, byte[] der, String name) throws java.io.IOException {
        String body = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der);
        return Files.writeString(data.resolve(name), "-----BEGIN " + label + "-----\n" + body
                + "\n-----END " + label + "-----\n");
    }

    private static void assertPing(ManagedChannel channel, boolean succeeds) throws InterruptedException {
        try {
            var stub = KeyValueGrpc.newBlockingStub(channel).withDeadlineAfter(10, TimeUnit.SECONDS);
            if (succeeds) assertEquals(Outcome.OK, stub.ping(PingRequest.getDefaultInstance()).getOutcome());
            else assertEquals(Status.Code.UNAVAILABLE, assertThrows(StatusRuntimeException.class,
                    () -> stub.ping(PingRequest.getDefaultInstance())).getStatus().getCode());
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static ManagedChannel channel(GrpcGateway gateway) {
        return ManagedChannelBuilder.forAddress("127.0.0.1", gateway.port()).usePlaintext().build();
    }
}

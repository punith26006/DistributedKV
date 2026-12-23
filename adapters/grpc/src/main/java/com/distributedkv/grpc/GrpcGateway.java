package com.distributedkv.grpc;

import com.distributedkv.client.Client;
import com.distributedkv.grpc.proto.DeleteRequest;
import com.distributedkv.grpc.proto.GetRequest;
import com.distributedkv.grpc.proto.KeyValueGrpc;
import com.distributedkv.grpc.proto.Outcome;
import com.distributedkv.grpc.proto.PingRequest;
import com.distributedkv.grpc.proto.Reply;
import com.distributedkv.grpc.proto.SetRequest;
import com.distributedkv.protocol.Wire;
import com.distributedkv.transport.TlsConfig;
import com.google.protobuf.ByteString;
import io.grpc.Context;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** An optional loopback-only transport. The TCP server makes every storage and replication decision. */
public final class GrpcGateway implements AutoCloseable {
    private static final long BACKEND_TIMEOUT_NANOS = Duration.ofSeconds(5).toNanos();
    private static final byte[] EMPTY = new byte[0];
    private final InetSocketAddress backend;
    private final TlsConfig backendTls;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(8, 8, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), Thread.ofPlatform().name("grpc-backend-", 0).factory());
    private final Server server;

    public GrpcGateway(int port, InetSocketAddress backend) throws IOException {
        this(port, backend, null, null);
    }

    public GrpcGateway(int port, InetSocketAddress backend, Path certificate, Path privateKey) throws IOException {
        this(port, backend, certificate, privateKey, null);
    }

    private GrpcGateway(int port, InetSocketAddress backend, Path certificate, Path privateKey, TlsConfig backendTls)
            throws IOException {
        if (backend.isUnresolved()) throw new IOException("Cannot resolve configured TCP backend");
        if ((certificate == null) != (privateKey == null)) {
            throw new IllegalArgumentException("Supply both TLS certificate and private key");
        }
        this.backend = backend;
        this.backendTls = backendTls;
        try {
            var transport = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", port));
            if (certificate != null) transport.useTransportSecurity(certificate.toFile(), privateKey.toFile());
            server = transport
                    .directExecutor()
                    .maxInboundMessageSize(Wire.MAX_FRAME + 1024)
                    .maxInboundMetadataSize(8192)
                    .maxConcurrentCallsPerConnection(16)
                    .addService(new KeyValueGrpc.KeyValueImplBase() {
                        @Override public void ping(PingRequest input, StreamObserver<Reply> output) {
                            submit(() -> new Wire.Request(Wire.Op.PING, Wire.NO_ID, 0, EMPTY, EMPTY), output);
                        }
                        @Override public void get(GetRequest input, StreamObserver<Reply> output) {
                            submit(() -> new Wire.Request(Wire.Op.GET, Wire.NO_ID, 0, key(input.getKey()), EMPTY), output);
                        }
                        @Override public void set(SetRequest input, StreamObserver<Reply> output) {
                            submit(() -> {
                                if (input.getTtlMs() < 0 || input.getTtlMs() > Wire.MAX_TTL
                                        || input.getValue().size() > Wire.MAX_VALUE) {
                                    throw new IllegalArgumentException("Invalid TTL or value length");
                                }
                                return new Wire.Request(Wire.Op.SET, id(input.getRequestId()), input.getTtlMs(),
                                        key(input.getKey()), input.getValue().toByteArray());
                            }, output);
                        }
                        @Override public void delete(DeleteRequest input, StreamObserver<Reply> output) {
                            submit(() -> new Wire.Request(Wire.Op.DELETE, id(input.getRequestId()), 0,
                                    key(input.getKey()), EMPTY), output);
                        }
                    }).build().start();
        } catch (IOException | RuntimeException e) {
            workers.shutdownNow();
            throw e;
        }
    }

    private void submit(Supplier<Wire.Request> decode, StreamObserver<Reply> output) {
        Context context = Context.current();
        try {
            workers.execute(context.wrap(() -> forward(context, decode, output)));
        } catch (RejectedExecutionException full) {
            output.onError(Status.RESOURCE_EXHAUSTED.withDescription("Gateway worker queue is full").asRuntimeException());
        }
    }

    private void forward(Context context, Supplier<Wire.Request> decode, StreamObserver<Reply> output) {
        if (context.isCancelled()) return;
        Wire.Request request;
        try {
            request = decode.get();
        } catch (IllegalArgumentException e) {
            output.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        }
        long remaining = context.getDeadline() == null
                ? BACKEND_TIMEOUT_NANOS : context.getDeadline().timeRemaining(TimeUnit.NANOSECONDS);
        if (remaining <= 0) {
            output.onError(Status.DEADLINE_EXCEEDED.asRuntimeException());
            return;
        }
        Wire.Response response;
        try (Client tcp = new Client(backend, Duration.ofNanos(Math.min(remaining, BACKEND_TIMEOUT_NANOS)),
                backendTls, null)) {
            if (context.isCancelled()) return;
            response = tcp.send(request);
        } catch (IOException e) {
            if (!context.isCancelled()) {
                Status status = e instanceof SocketTimeoutException ? Status.DEADLINE_EXCEEDED : Status.UNAVAILABLE;
                output.onError(status.withDescription("TCP backend outcome may be unknown").asRuntimeException());
            }
            return;
        }
        if (context.isCancelled()) return;
        output.onNext(Reply.newBuilder().setOutcome(Outcome.valueOf(response.code().name()))
                .setCommittedIndex(response.index()).setValue(ByteString.copyFrom(response.value())).build());
        output.onCompleted();
    }

    private static byte[] key(ByteString bytes) {
        if (bytes.isEmpty() || bytes.size() > Wire.MAX_KEY) throw new IllegalArgumentException("Invalid key length");
        return bytes.toByteArray();
    }

    private static UUID id(String value) {
        UUID result;
        try {
            result = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Mutations require a canonical nonzero request UUID");
        }
        if (!result.toString().equalsIgnoreCase(value) || result.equals(Wire.NO_ID)) {
            throw new IllegalArgumentException("Mutations require a canonical nonzero request UUID");
        }
        return result;
    }

    public int port() { return server.getPort(); }

    @Override
    public void close() {
        server.shutdownNow();
        workers.shutdownNow();
        try {
            server.awaitTermination(5, TimeUnit.SECONDS);
            workers.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 5) {
            throw new IllegalArgumentException("Usage: GRPC_PORT TCP_HOST TCP_PORT [CERTIFICATE_PEM PRIVATE_KEY_PEM]");
        }
        var gateway = new GrpcGateway(Integer.parseInt(args[0]),
                new InetSocketAddress(args[1], Integer.parseInt(args[2])),
                args.length == 5 ? Path.of(args[3]) : null, args.length == 5 ? Path.of(args[4]) : null,
                TlsConfig.clientTrust(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(gateway::close));
        System.out.printf("grpc=127.0.0.1:%d%n", gateway.port());
        gateway.server.awaitTermination();
    }
}

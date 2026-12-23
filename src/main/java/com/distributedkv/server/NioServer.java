package com.distributedkv.server;

import com.distributedkv.protocol.Wire;
import com.distributedkv.transport.TlsChannel;
import com.distributedkv.transport.TlsConfig;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;

public final class NioServer implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(NioServer.class.getName());
    private static final int MAX_TLS_HANDSHAKES = 8;
    private final Selector selector;
    private final ServerSocketChannel listener;
    private final Thread eventLoop;
    private final ThreadPoolExecutor workers;
    private final ThreadPoolExecutor tlsTasks;
    private final TlsConfig tlsConfig;
    private final String expectedPeer;
    private final Function<Wire.Request, Wire.Response> handler;
    private final ConcurrentLinkedQueue<Runnable> completions = new ConcurrentLinkedQueue<>();
    private final AtomicInteger connections = new AtomicInteger();
    private final LongAdder workerRejections = new LongAdder();
    private final LongAdder dequeued = new LongAdder();
    private final LongAdder queueWaitNanos = new LongAdder();
    private final LongAdder workerBusyNanos = new LongAdder();
    private final LongAdder partialSocketWrites = new LongAdder();
    private final LongAdder tlsHandshakeRejections = new LongAdder();
    private final LongAdder tlsHandshakeFailures = new LongAdder();
    private final int queueLimit;
    private final int maxConnections;
    private final long deadlineNanos;
    private volatile boolean draining;
    private volatile boolean stopped;
    private volatile long flushDeadline;
    private volatile long lastTick = System.nanoTime();
    private volatile boolean healthy = true;
    private int handshakes;

    private static final class Connection {
        final ByteBuffer length = ByteBuffer.allocate(4);
        ByteBuffer body;
        ByteBuffer output;
        TlsChannel tls;
        boolean handshaking;
        boolean busy;
        long deadline;
    }

    public NioServer(InetSocketAddress address, int maxConnections, int threads, int queue,
                     Duration deadline, Function<Wire.Request, Wire.Response> handler) throws IOException {
        this(address, maxConnections, threads, queue, deadline, handler, null, null);
    }

    public NioServer(InetSocketAddress address, int maxConnections, int threads, int queue,
                     Duration deadline, Function<Wire.Request, Wire.Response> handler,
                     TlsConfig tlsConfig, String expectedPeer) throws IOException {
        this.handler = handler;
        this.tlsConfig = tlsConfig;
        this.expectedPeer = expectedPeer;
        this.maxConnections = maxConnections;
        queueLimit = queue;
        deadlineNanos = deadline.toNanos();
        selector = Selector.open();
        try {
            listener = ServerSocketChannel.open();
        } catch (IOException e) {
            selector.close();
            throw e;
        }
        try {
            listener.configureBlocking(false);
            listener.bind(address, maxConnections);
            listener.register(selector, SelectionKey.OP_ACCEPT);
        } catch (IOException | RuntimeException e) {
            try { listener.close(); } finally { selector.close(); }
            throw e;
        }
        workers = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queue), Thread.ofPlatform().name("kv-worker-", 0).factory());
        tlsTasks = tlsConfig == null ? null : new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_TLS_HANDSHAKES), Thread.ofPlatform().daemon().name("kv-tls-", 0).factory());
        eventLoop = Thread.ofPlatform().name("kv-selector-" + port()).start(this::run);
    }

    public int port() throws IOException { return ((InetSocketAddress) listener.getLocalAddress()).getPort(); }
    public int connections() { return connections.get(); }
    public int activeWorkers() { return workers.getActiveCount(); }
    public int workerLimit() { return workers.getMaximumPoolSize(); }
    public int queuedRequests() { return workers.getQueue().size(); }
    public int queueLimit() { return queueLimit; }
    public long workerRejections() { return workerRejections.sum(); }
    public long dequeued() { return dequeued.sum(); }
    public long queueWaitNanos() { return queueWaitNanos.sum(); }
    public long workerBusyNanos() { return workerBusyNanos.sum(); }
    public long partialSocketWrites() { return partialSocketWrites.sum(); }
    public long tlsHandshakeRejections() { return tlsHandshakeRejections.sum(); }
    public long tlsHandshakeFailures() { return tlsHandshakeFailures.sum(); }
    public boolean healthy() {
        return healthy && !draining && System.nanoTime() - lastTick < TimeUnit.SECONDS.toNanos(5);
    }

    private void run() {
        try {
            while (!stopped) {
                lastTick = System.nanoTime();
                selector.select(100);
                Runnable completion;
                while ((completion = completions.poll()) != null) completion.run();
                var selected = selector.selectedKeys().iterator();
                while (selected.hasNext()) {
                    SelectionKey key = selected.next();
                    selected.remove();
                    if (key.isValid()) handle(key);
                }
                long now = System.nanoTime();
                for (SelectionKey key : selector.keys()) {
                    if (key.isValid() && key.attachment() instanceof Connection connection
                            && now - connection.deadline >= 0) disconnect(key);
                }
                if (draining) {
                    SelectionKey acceptKey = listener.keyFor(selector);
                    if (acceptKey != null && acceptKey.isValid()) acceptKey.interestOps(0);
                }
                if (flushDeadline != 0 && (now - flushDeadline >= 0 || drained())) stopped = true;
            }
        } catch (IOException | RuntimeException e) {
            healthy = false;
            LOG.log(System.Logger.Level.ERROR, "TCP event loop stopped unexpectedly");
        } finally {
            for (SelectionKey key : selector.keys()) disconnect(key);
            try { selector.close(); } catch (IOException ignored) { /* All channels already closed. */ }
        }
    }

    private boolean drained() {
        return completions.isEmpty() && selector.keys().stream().noneMatch(key ->
                key.attachment() instanceof Connection connection && connection.output != null);
    }

    private void handle(SelectionKey key) throws IOException {
        if (key.isAcceptable()) {
            if (!draining) accept();
            return;
        }
        try {
            Connection connection = (Connection) key.attachment();
            if (connection.tls != null) serviceTls(key);
            else if (key.isReadable()) read(key);
            else if (key.isWritable()) write(key);
        } catch (IOException e) {
            disconnect(key);
        }
    }

    private void accept() throws IOException {
        // Bound accepts per selector turn so existing connections also make progress.
        for (int i = 0; i < 16; i++) {
            SocketChannel channel = listener.accept();
            if (channel == null) return;
            try {
                if (connections.get() >= maxConnections || (tlsConfig != null && handshakes >= MAX_TLS_HANDSHAKES)) {
                    if (tlsConfig != null) tlsHandshakeRejections.increment();
                    channel.close();
                    continue;
                }
                channel.configureBlocking(false);
                channel.socket().setTcpNoDelay(true);
                Connection connection = new Connection();
                connection.deadline = System.nanoTime() + deadlineNanos;
                SelectionKey key = channel.register(selector, SelectionKey.OP_READ);
                if (tlsConfig != null) {
                    connection.tls = new TlsChannel(channel, tlsConfig.serverEngine(expectedPeer != null), expectedPeer,
                            task -> tlsTasks.execute(() -> {
                                task.run();
                                completions.add(() -> {
                                    if (key.isValid()) {
                                        try { serviceTls(key); }
                                        catch (IOException e) { disconnect(key); }
                                    }
                                });
                                selector.wakeup();
                            }));
                    connection.handshaking = true;
                    handshakes++;
                    connection.deadline = System.nanoTime() + Math.min(deadlineNanos, TimeUnit.SECONDS.toNanos(5));
                }
                key.attach(connection);
                connections.incrementAndGet();
            } catch (IOException e) {
                channel.close();
            }
        }
    }

    private void read(SelectionKey key) throws IOException {
        Connection c = (Connection) key.attachment();
        SocketChannel channel = (SocketChannel) key.channel();
        if (c.body == null) {
            if ((c.tls == null ? channel.read(c.length) : c.tls.read(c.length)) < 0) { disconnect(key); return; }
            if (c.length.hasRemaining()) return;
            int size = c.length.flip().getInt();
            if (!Wire.validFrameSize(size)) { disconnect(key); return; }
            c.body = ByteBuffer.allocate(size);
        }
        if ((c.tls == null ? channel.read(c.body) : c.tls.read(c.body)) < 0) { disconnect(key); return; }
        if (c.body.hasRemaining()) return;
        Wire.Request request;
        try {
            request = Wire.decodeRequest(c.body.flip());
        } catch (IOException malformed) {
            respond(key, Wire.Response.of(Wire.Code.BAD_REQUEST));
            return;
        }
        c.body = null;
        c.busy = true;
        key.interestOps(0);
        if (draining) {
            respond(key, Wire.Response.of(Wire.Code.UNAVAILABLE));
            return;
        }
        long deadline = c.deadline;
        long submitted = System.nanoTime();
        try {
            workers.execute(() -> {
                long started = System.nanoTime();
                queueWaitNanos.add(started - submitted);
                dequeued.increment();
                Wire.Response response;
                try {
                    response = started - deadline >= 0
                            ? Wire.Response.of(Wire.Code.UNAVAILABLE) : handler.apply(request);
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.ERROR, "Request handler failed unexpectedly");
                    response = Wire.Response.of(Wire.Code.STORAGE_ERROR);
                } finally {
                    workerBusyNanos.add(System.nanoTime() - started);
                }
                Wire.Response result = response;
                completions.add(() -> {
                    if (key.isValid()) respond(key, result);
                });
                selector.wakeup();
            });
        } catch (RejectedExecutionException full) {
            workerRejections.increment();
            respond(key, Wire.Response.of(Wire.Code.UNAVAILABLE));
        }
    }

    private static void respond(SelectionKey key, Wire.Response response) {
        Connection c = (Connection) key.attachment();
        c.body = null;
        c.output = Wire.encode(response);
        key.interestOps(SelectionKey.OP_WRITE);
    }

    private void write(SelectionKey key) throws IOException {
        Connection c = (Connection) key.attachment();
        ((SocketChannel) key.channel()).write(c.output);
        if (c.output.hasRemaining()) {
            partialSocketWrites.increment();
            return;
        }
        finishWrite(key, c);
        if (key.isValid()) key.interestOps(SelectionKey.OP_READ);
    }

    private void finishWrite(SelectionKey key, Connection c) {
        if (draining) { disconnect(key); return; }
        c.output = null;
        c.busy = false;
        c.length.clear();
        c.deadline = System.nanoTime() + deadlineNanos;
    }

    private void serviceTls(SelectionKey key) throws IOException {
        Connection c = (Connection) key.attachment();
        // Buffered requests that get immediate responses must still yield to other selected sockets.
        for (int pass = 0; pass < 16 && key.isValid(); pass++) {
            if (c.handshaking && System.nanoTime() - c.deadline >= 0) {
                disconnect(key);
                return;
            }
            int interest = c.tls.advance(c.output, !c.busy && c.output == null);
            if (c.handshaking && c.tls.verified()) {
                if (System.nanoTime() - c.deadline >= 0) {
                    disconnect(key);
                    return;
                }
                c.handshaking = false;
                handshakes--;
                c.deadline = System.nanoTime() + deadlineNanos;
            }
            if (c.output != null && !c.output.hasRemaining() && c.tls.flushed()) {
                finishWrite(key, c);
                continue;
            }
            if (c.tls.verified() && c.tls.hasApplication() && !c.busy && c.output == null) {
                read(key);
                continue;
            }
            key.interestOps(interest);
            return;
        }
        if (key.isValid()) key.interestOps(SelectionKey.OP_WRITE);
    }

    private void disconnect(SelectionKey key) {
        if (key.attachment() instanceof Connection connection) {
            if (connection.handshaking) {
                handshakes--;
                tlsHandshakeFailures.increment();
            }
            if (connection.tls != null) connection.tls.close();
            key.attach(null);
            connections.decrementAndGet();
        }
        key.cancel();
        try { key.channel().close(); } catch (IOException ignored) { /* Socket discarded. */ }
    }

    public void beginDrain() {
        draining = true;
        selector.wakeup();
    }

    @Override
    public void close() {
        beginDrain();
        workers.shutdown();
        boolean interrupted = false;
        try {
            if (!workers.awaitTermination(12, TimeUnit.SECONDS)) workers.shutdownNow();
            // Wait for handlers before callers can close their storage.
            while (!workers.awaitTermination(1, TimeUnit.SECONDS)) workers.shutdownNow();
        } catch (InterruptedException e) {
            workers.shutdownNow();
            interrupted = true;
            while (!workers.isTerminated()) {
                try { workers.awaitTermination(1, TimeUnit.SECONDS); }
                catch (InterruptedException again) { interrupted = true; }
            }
        } finally {
            if (tlsTasks != null) tlsTasks.shutdownNow();
            flushDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            selector.wakeup();
            while (eventLoop.isAlive()) {
                try { eventLoop.join(); }
                catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}

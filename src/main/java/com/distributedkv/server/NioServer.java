package com.distributedkv.server;

import com.distributedkv.protocol.Wire;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Iterator;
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
    private final Selector selector;
    private final ServerSocketChannel listener;
    private final Thread eventLoop;
    private final ThreadPoolExecutor workers;
    private final Function<Wire.Request, Wire.Response> handler;
    private final ConcurrentLinkedQueue<Runnable> completions = new ConcurrentLinkedQueue<>();
    private final AtomicInteger connections = new AtomicInteger();
    private final LongAdder workerRejections = new LongAdder();
    private final LongAdder dequeued = new LongAdder();
    private final LongAdder queueWaitNanos = new LongAdder();
    private final LongAdder workerBusyNanos = new LongAdder();
    private final LongAdder partialSocketWrites = new LongAdder();
    private final int queueLimit;
    private final int maxConnections;
    private final long deadlineNanos;
    private volatile boolean draining;
    private volatile boolean stopped;
    private volatile long flushDeadline;
    private volatile long lastTick = System.nanoTime();
    private volatile boolean healthy = true;

    private static final class Connection {
        final ByteBuffer length = ByteBuffer.allocate(4);
        ByteBuffer body;
        ByteBuffer output;
        long deadline;
    }

    public NioServer(InetSocketAddress address, int maxConnections, int threads, int queue,
                     Duration deadline, Function<Wire.Request, Wire.Response> handler) throws IOException {
        this.handler = handler;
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
            if (key.isReadable()) read(key);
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
                if (connections.get() >= maxConnections) {
                    channel.close();
                    continue;
                }
                channel.configureBlocking(false);
                channel.socket().setTcpNoDelay(true);
                Connection connection = new Connection();
                connection.deadline = System.nanoTime() + deadlineNanos;
                channel.register(selector, SelectionKey.OP_READ, connection);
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
            if (channel.read(c.length) < 0) { disconnect(key); return; }
            if (c.length.hasRemaining()) return;
            int size = c.length.flip().getInt();
            if (!Wire.validFrameSize(size)) { disconnect(key); return; }
            c.body = ByteBuffer.allocate(size);
        }
        if (channel.read(c.body) < 0) { disconnect(key); return; }
        if (c.body.hasRemaining()) return;
        Wire.Request request;
        try {
            request = Wire.decodeRequest(c.body.flip());
        } catch (IOException malformed) {
            respond(key, Wire.Response.of(Wire.Code.BAD_REQUEST));
            return;
        }
        c.body = null;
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
        if (draining) { disconnect(key); return; }
        c.output = null;
        c.length.clear();
        c.deadline = System.nanoTime() + deadlineNanos;
        key.interestOps(SelectionKey.OP_READ);
    }

    private void disconnect(SelectionKey key) {
        if (key.attachment() instanceof Connection) {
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

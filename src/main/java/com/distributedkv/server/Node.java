package com.distributedkv.server;

import com.distributedkv.config.Config;
import com.distributedkv.metrics.Metrics;
import com.distributedkv.replication.Database;
import com.distributedkv.replication.Database.Role;
import com.distributedkv.storage.Store;
import com.distributedkv.wal.Wal;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class Node implements AutoCloseable {
    private final Config config;
    private final Wal wal;
    private final Database database;
    private final Metrics metrics;
    private NioServer client;
    private NioServer peer;
    private HttpServer http;
    private ThreadPoolExecutor httpWorkers;
    private ScheduledExecutorService maintenance;
    private volatile boolean closing;

    public Node(Config config, Clock clock) throws IOException {
        this.config = config;
        long started = System.nanoTime();
        wal = config.role() == Role.CACHE ? null
                : new Wal(config.wal(), config.owner(), config.maxWalBytes(), config.maxLogEntries());
        metrics = new Metrics(config.policy());
        try {
            Store store = new Store(config.policy(), config.maxKeys(), config.maxStorageBytes(), clock);
            String owner = config.owner();
            database = new Database(config.role(), owner.substring(owner.lastIndexOf('/') + 1), store, wal,
                    clock, config.credential(), config.peers(), config.peerTimeout(), config.heartbeat(), started,
                    config.peerTls());
            Duration deadline = Duration.ofSeconds(15);
            if (config.role() == Role.FOLLOWER) {
                peer = new NioServer(address(config.peerPort()), 16, 2, 16, deadline,
                        metrics.instrument(database::peer), config.peerTls(), "distributed-kv-0");
            }
            client = new NioServer(address(config.clientPort()), config.maxConnections(),
                    config.clientWorkers(), config.clientQueue(), deadline, metrics.instrument(database::client),
                    config.clientTls(), null);
            http = HttpServer.create(address(config.httpPort()), 16);
            httpWorkers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16),
                    Thread.ofPlatform().name("kv-http-", 0).factory());
            http.setExecutor(httpWorkers);
            http.createContext("/live", exchange -> reply(exchange, healthy() ? 200 : 503, "ok\n"));
            http.createContext("/ready", exchange -> reply(exchange,
                    healthy() && database.ready() ? 200 : 503, "readiness\n"));
            http.createContext("/metrics", exchange -> reply(exchange, 200,
                    metrics.scrape(database, client, peer, healthy(), config.maxStorageBytes())));
            http.createContext("/local/state", this::localState);
            http.start();
            maintenance = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("kv-maintenance").factory());
            maintenance.scheduleWithFixedDelay(database::maintain, 0, config.heartbeat().toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (IOException | RuntimeException e) {
            try { close(); } catch (IOException closingError) { e.addSuppressed(closingError); }
            throw e;
        }
    }

    public int port() throws IOException { return client.port(); }
    public int httpPort() { return http.getAddress().getPort(); }
    public Database database() { return database; }

    private InetSocketAddress address(int port) { return new InetSocketAddress(config.bind(), port); }

    private boolean healthy() {
        return !closing && client.healthy() && (peer == null || peer.healthy()) && database.healthy();
    }

    private void localState(HttpExchange exchange) throws IOException {
        if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress() || database.role() == Role.CACHE) {
            reply(exchange, 404, "");
            return;
        }
        if (!exchange.getRequestURI().getPath().equals("/local/state") || !exchange.getRequestMethod().equals("GET")) {
            reply(exchange, 404, "");
            return;
        }
        var snapshot = database.tryCommittedSnapshot();
        if (snapshot == null) {
            reply(exchange, 503, "state unavailable\n");
            return;
        }
        var progress = snapshot.progress();
        reply(exchange, 200, "committed=" + progress.committed() + " applied=" + progress.applied()
                + " last=" + progress.last() + " sha256=" + snapshot.hash() + "\n");
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals(exchange.getHttpContext().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closing) return;
        closing = true;
        if (client != null) client.beginDrain();
        if (peer != null) peer.beginDrain();
        if (maintenance != null) awaitMaintenance();
        if (client != null) client.close();
        if (peer != null) peer.close();
        if (http != null) http.stop(0);
        if (httpWorkers != null) httpWorkers.shutdownNow();
        if (wal != null) wal.close();
    }

    private void awaitMaintenance() {
        // Let in-progress WAL writes finish before closing the channel.
        maintenance.shutdown();
        boolean interrupted = false;
        while (!maintenance.isTerminated()) {
            try { maintenance.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}

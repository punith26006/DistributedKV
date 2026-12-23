package com.distributedkv.metrics;

import com.distributedkv.protocol.Wire;
import com.distributedkv.replication.Database;
import com.distributedkv.server.NioServer;
import com.distributedkv.storage.Store;
import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;

public final class Metrics {
    private static final double[] SECONDS = {.0001, .00025, .0005, .001, .0025, .005, .01, .025,
            .05, .1, .25, .5, 1, 2.5, 5, 10};
    private final Operation[] operations = new Operation[Wire.Op.values().length];

    private static final class Operation {
        final LongAdder[] statuses = adders(Wire.Code.values().length);
        final LongAdder[] buckets = adders(SECONDS.length + 1);
        final LongAdder nanos = new LongAdder();
    }

    private static LongAdder[] adders(int size) {
        LongAdder[] counts = new LongAdder[size];
        for (int i = 0; i < size; i++) counts[i] = new LongAdder();
        return counts;
    }

    public Function<Wire.Request, Wire.Response> instrument(Function<Wire.Request, Wire.Response> next) {
        return request -> {
            long started = System.nanoTime();
            Wire.Code code = Wire.Code.STORAGE_ERROR;
            try {
                Wire.Response response = next.apply(request);
                code = response.code();
                return response;
            } finally {
                long elapsed = System.nanoTime() - started;
                Operation operation = operations[request.op().ordinal()];
                int bucket = 0;
                while (bucket < SECONDS.length && elapsed > SECONDS[bucket] * 1e9) bucket++;
                operation.statuses[code.ordinal()].increment();
                operation.nanos.add(elapsed);
                operation.buckets[bucket].increment();
            }
        };
    }

    public String scrape(Database db, NioServer tcp, NioServer peerServer, boolean healthy, long storageLimit) {
        StringBuilder out = new StringBuilder(12000);
        gauge(out, "node_health", healthy ? 1 : 0);
        gauge(out, "node_ready", healthy && db.ready() ? 1 : 0);
        gauge(out, "node_role{role=\"" + name(db.role()) + "\"}", 1);
        gauge(out, "quorum_available", db.quorum() ? 1 : 0);
        gauge(out, "active_connections", tcp.connections());
        gauge(out, "active_requests", tcp.activeWorkers());
        gauge(out, "client_worker_limit", tcp.workerLimit());
        gauge(out, "worker_queued_requests", tcp.queuedRequests());
        gauge(out, "client_worker_queue_limit", tcp.queueLimit());
        counter(out, "client_worker_dequeues", tcp.dequeued());
        counter(out, "client_worker_queue_wait_seconds", tcp.queueWaitNanos() / 1e9);
        counter(out, "client_worker_busy_seconds", tcp.workerBusyNanos() / 1e9);
        counter(out, "client_partial_socket_writes", tcp.partialSocketWrites());
        out.append("# TYPE kv_tls_admission_rejections_total counter\n");
        gauge(out, "tls_admission_rejections_total{listener=\"client\"}", tcp.tlsHandshakeRejections());
        if (peerServer != null) gauge(out, "tls_admission_rejections_total{listener=\"peer\"}",
                peerServer.tlsHandshakeRejections());
        out.append("# TYPE kv_tls_handshake_failures_total counter\n");
        gauge(out, "tls_handshake_failures_total{listener=\"client\"}", tcp.tlsHandshakeFailures());
        if (peerServer != null) gauge(out, "tls_handshake_failures_total{listener=\"peer\"}",
                peerServer.tlsHandshakeFailures());
        gauge(out, "peer_active_requests", peerServer == null ? 0 : peerServer.activeWorkers());
        out.append("# TYPE kv_worker_rejections_total counter\n");
        gauge(out, "worker_rejections_total{listener=\"client\"}", tcp.workerRejections());
        if (peerServer != null) gauge(out, "worker_rejections_total{listener=\"peer\"}", peerServer.workerRejections());
        var progress = db.progress();
        gauge(out, "committed_index", progress.committed());
        gauge(out, "applied_index", progress.applied());
        gauge(out, "last_log_index", progress.last());
        gauge(out, "wal_bytes", db.walBytes());
        counter(out, "wal_syncs", db.walSyncCount());
        counter(out, "wal_sync_seconds", db.walSyncNanos() / 1e9);
        counter(out, "mutation_lock_attempts", db.mutationLockAttempts());
        counter(out, "mutation_lock_wait_seconds", db.mutationLockNanos() / 1e9);
        counter(out, "mutation_lock_timeouts", db.mutationLockTimeouts());
        counter(out, "replication_rpcs", db.peerRpcCount());
        counter(out, "replication_rpc_seconds", db.peerRpcNanos() / 1e9);
        var stats = db.storageStats();
        gauge(out, "storage_entries", stats.entries());
        gauge(out, "storage_bytes", stats.bytes());
        gauge(out, "storage_limit_bytes", storageLimit);
        gauge(out, "recovery_duration_seconds", db.recoveryNanos() / 1e9);
        counter(out, "deduplicated_requests", db.deduplicated());
        counter(out, "ttl_expirations", stats.expirations());
        counter(out, "lru_evictions", db.role() == Database.Role.CACHE && policy == Store.Policy.LRU
                ? stats.evictions() : 0);
        counter(out, "lfu_evictions", db.role() == Database.Role.CACHE && policy == Store.Policy.LFU
                ? stats.evictions() : 0);
        var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        gauge(out, "jvm_heap_used_bytes", memory.getUsed());
        gauge(out, "jvm_heap_max_bytes", memory.getMax());
        gauge(out, "jvm_threads", ManagementFactory.getThreadMXBean().getThreadCount());
        long collections = 0;
        long collectionMillis = 0;
        for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            collections += Math.max(0, collector.getCollectionCount());
            collectionMillis += Math.max(0, collector.getCollectionTime());
        }
        counter(out, "jvm_gc_collections", collections);
        counter(out, "jvm_gc_collection_seconds", collectionMillis / 1e3);
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            out.append("# TYPE kv_process_cpu_seconds_total counter\n");
            gauge(out, "process_cpu_seconds_total", os.getProcessCpuTime() / 1e9);
        }
        for (var peer : db.peers()) {
            String label = "{peer=\"" + peer.id() + "\"}";
            gauge(out, "peer_heartbeat_up" + label, peer.up() ? 1 : 0);
            gauge(out, "replication_lag_entries" + label, Math.max(0, progress.committed() - peer.committed()));
            gauge(out, "peer_catchup_duration_seconds" + label, peer.catchupNanos() / 1e9);
        }
        out.append("# TYPE kv_request_duration_seconds histogram\n");
        out.append("# TYPE kv_requests_total counter\n");
        for (var op : Wire.Op.values()) {
            Operation operation = operations[op.ordinal()];
            String label = "op=\"" + name(op) + "\"";
            for (var code : Wire.Code.values()) {
                gauge(out, "requests_total{" + label + ",code=\"" + name(code) + "\"}",
                        operation.statuses[code.ordinal()].sum());
            }
            long count = 0;
            for (int i = 0; i <= SECONDS.length; i++) {
                count += operation.buckets[i].sum();
                String bound = i == SECONDS.length ? "+Inf" : Double.toString(SECONDS[i]);
                gauge(out, "request_duration_seconds_bucket{" + label + ",le=\"" + bound + "\"}", count);
            }
            gauge(out, "request_duration_seconds_count{" + label + "}", count);
            gauge(out, "request_duration_seconds_sum{" + label + "}", operation.nanos.sum() / 1e9);
        }
        return out.toString();
    }

    private final Store.Policy policy;

    public Metrics(Store.Policy policy) {
        this.policy = policy;
        for (int i = 0; i < operations.length; i++) operations[i] = new Operation();
    }

    private static String name(Enum<?> item) { return item.name().toLowerCase(Locale.ROOT); }
    private static void counter(StringBuilder out, String name, Number value) {
        out.append("# TYPE kv_").append(name).append("_total counter\n");
        gauge(out, name + "_total", value);
    }
    private static void gauge(StringBuilder out, String name, Number value) {
        out.append("kv_").append(name).append(' ').append(value).append('\n');
    }
}

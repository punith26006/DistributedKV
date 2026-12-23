import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.protocol.Wire.*;
import com.distributedkv.server.Node;
import com.distributedkv.transport.TlsConfig;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Runs only loopback nodes on newly allocated WAL paths. */
class ClusterSoak {
    private static final byte[] EMPTY = new byte[0];
    private final Node[] nodes = new Node[3];
    private final Config[] configs = new Config[3];
    private final byte[][] keys = new byte[64][];
    private final AtomicBoolean stop = new AtomicBoolean();
    private final AtomicBoolean fault = new AtomicBoolean();
    private final LongAdder reads = new LongAdder();
    private final LongAdder writes = new LongAdder();
    private final LongAdder faultResponses = new LongAdder();
    private final LongAdder timeouts = new LongAdder();
    private final LongAdder unexpected = new LongAdder();
    private final ConcurrentLinkedQueue<Long> timings = new ConcurrentLinkedQueue<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private final TlsConfig clientTls;

    ClusterSoak(Path directory, Path tlsDirectory) throws Exception {
        clientTls = tlsDirectory == null ? null : TlsConfig.clientTrust(Map.of("KV_CLIENT_TLS", "required",
                "KV_CLIENT_TLS_CA_FILE", tlsDirectory.resolve("ca.pem").toString()));
        int[] ports = new int[3];
        Set<Integer> chosen = new HashSet<>();
        for (int i = 0; i < ports.length; i++) {
            do {
                try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                    ports[i] = socket.getLocalPort();
                }
            } while (!chosen.add(ports[i]));
        }
        String token = UUID.randomUUID().toString();
        for (int i = 0; i < nodes.length; i++) {
            Map<String,String> settings = new HashMap<>(Map.of("KV_MODE", "cluster",
                    "KV_ID", "distributed-kv-" + i, "KV_PEER_TOKEN", token, "KV_CLIENT_PORT", "0",
                    "KV_HTTP_PORT", "0", "KV_PEER_PORT", "" + ports[i], "KV_WAL_MIB", "16",
                    "KV_WAL", directory.resolve("node-" + i + ".wal").toString(), "KV_HEARTBEAT_MS", "200"));
            for (int follower : new int[]{1, 2}) {
                settings.put("KV_PEER_HOST_" + follower, "127.0.0.1");
                settings.put("KV_PEER_PORT_" + follower, "" + ports[follower]);
            }
            if (tlsDirectory != null) {
                Path nodeTls = tlsDirectory.resolve("distributed-kv-" + i);
                for (String prefix : new String[]{"KV_CLIENT_TLS", "KV_PEER_TLS"}) {
                    settings.put(prefix, "required");
                    settings.put(prefix + "_KEYSTORE", nodeTls.resolve("identity.p12").toString());
                    settings.put(prefix + "_PASSWORD_FILE", nodeTls.resolve("password").toString());
                    settings.put(prefix + "_CA_FILE", nodeTls.resolve("ca.pem").toString());
                }
                settings.put("KV_PEER_TIMEOUT_MS", "500");
            }
            configs[i] = Config.from(settings);
        }
        for (int i = 0; i < keys.length; i++) keys[i] = ("soak-" + i).getBytes(StandardCharsets.US_ASCII);
    }

    public static void main(String[] args) throws Exception {
        int minutes = args.length == 0 ? 30 : Integer.parseInt(args[0]);
        if (minutes < 1 || minutes > 60 || args.length > 2) {
            throw new IllegalArgumentException("Usage: ClusterSoak [1–60 minutes] [TLS fixture directory]");
        }
        Path root = Files.createDirectories(Path.of(".local"));
        if (Files.getFileStore(root).getUsableSpace() < 512L * 1024 * 1024) {
            throw new IllegalStateException("Need at least 512 MiB free for three capped WALs");
        }
        var soak = new ClusterSoak(Files.createTempDirectory(root, "soak-"),
                args.length == 2 ? Path.of(args[1]) : null);
        System.out.println(args.length == 2 ? "mode=tls + mutual replica TLS" : "mode=plaintext");
        soak.run(minutes);
    }

    private void run(int minutes) throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            try {
                for (int slot : new int[]{1, 2, 0}) start(slot);
                waitForConvergence();
                try (var client = newClient()) {
                    for (byte[] key : keys) {
                        require(client.send(set(key)).code() == Code.OK, "Failed to prepare keyspace");
                    }
                }
                var tasks = new ArrayList<Future<?>>();
                for (int i = 0; i < 4; i++) {
                    int seed = i;
                    tasks.add(executor.submit(() -> traffic(seed)));
                }
                long began = System.nanoTime();
                long end = began + TimeUnit.MINUTES.toNanos(minutes);
                long nextFault = began + TimeUnit.SECONDS.toNanos(minutes == 1 ? 18 : 90);
                int drill = 0;
                do {
                    report(began);
                    if (System.nanoTime() >= nextFault) {
                        fault.set(true);
                        exercise(drill++);
                        fault.set(false);
                        nextFault += TimeUnit.SECONDS.toNanos(minutes == 1 ? 18 : 240);
                    }
                    Thread.sleep(5_000);
                } while (System.nanoTime() < end);
                stop.set(true);
                for (var task : tasks) task.get(10, TimeUnit.SECONDS);
                var before = waitForConvergence();
                for (int slot : new int[]{0, 2, 1}) stop(slot);
                for (int slot : new int[]{1, 2, 0}) start(slot);
                require(waitForConvergence().equals(before), "Post-soak restart changed the committed state");
                report(began);
                require(unexpected.sum() == 0 && timeouts.sum() == 0, "Unexpected workload failures");
                System.out.printf(Locale.ROOT, "SOAK PASS minutes=%d faults=%d committed=%d digest=%s%n",
                        minutes, drill, before.progress().committed(), before.hash());
            } finally {
                stop.set(true);
                executor.shutdownNow();
                executor.awaitTermination(10, TimeUnit.SECONDS);
                for (int slot : new int[]{0, 2, 1}) stop(slot);
            }
        }
    }

    private void traffic(int seed) {
        var random = new Random(seed);
        try (var client = newClient()) {
            while (!stop.get()) {
                byte[] key = keys[random.nextInt(keys.length)];
                boolean mutation = random.nextInt(100) < 20;
                var request = mutation ? set(key) : new Request(Op.GET, Wire.NO_ID, 0, key, EMPTY);
                long began = System.nanoTime();
                boolean undergoingFault = fault.get();
                try {
                    var result = client.send(request);
                    if (result.code() == Code.OK) {
                        if (mutation) writes.increment(); else reads.increment();
                        timings.add(System.nanoTime() - began);
                    } else if (mutation && (undergoingFault || fault.get())
                            && (result.code() == Code.UNKNOWN || result.code() == Code.UNAVAILABLE)) {
                        faultResponses.increment();
                    } else {
                        unexpected.increment();
                        System.out.println("UNEXPECTED " + request.op() + " " + result.code());
                    }
                } catch (SocketTimeoutException e) {
                    timeouts.increment();
                    return;
                }
                Thread.sleep(100);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!stop.get()) {
                unexpected.increment();
                System.out.println("UNEXPECTED " + e.getClass().getSimpleName());
            }
        }
    }

    private void exercise(int drill) throws Exception {
        if ((drill & 1) == 0) {
            int slot = drill % 4 == 0 ? 1 : 2;
            stop(slot);
            Thread.sleep(3_000);
            start(slot);
            System.out.println("Follower restart slot=" + slot);
        } else {
            stop(1);
            stop(2);
            try (var client = newClient()) {
                var before = nodes[0].database().progress();
                var result = client.send(set(keys[0]));
                require(result.code() == Code.UNAVAILABLE || result.code() == Code.UNKNOWN, "Minority acknowledged a mutation");
                require(nodes[0].database().progress().committed() == before.committed(), "Minority changed the committed index");
            }
            Thread.sleep(4_000);
            start(1);
            start(2);
            System.out.println("Quorum loss rejected new commits; both followers restored");
        }
        // The workload is deliberately light enough to permit a simultaneous matching snapshot.
        var snapshot = waitForConvergence();
        System.out.println("Replica convergence index=" + snapshot.progress().committed());
    }

    private com.distributedkv.replication.Database.Snapshot waitForConvergence() throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        do {
            var a = nodes[0].database().tryCommittedSnapshot();
            var b = nodes[1].database().tryCommittedSnapshot();
            var c = nodes[2].database().tryCommittedSnapshot();
            if (a != null && a.progress().last() == a.progress().committed() &&
                    a.equals(b) && a.equals(c) && nodes[0].database().quorum()) return a;
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        throw new IllegalStateException("Replicas did not converge");
    }

    private void report(long began) throws Exception {
        var durations = new ArrayList<Long>();
        Long sample;
        while ((sample = timings.poll()) != null) durations.add(sample);
        durations.sort(Long::compare);
        var metrics = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + nodes[0].httpPort()
                + "/metrics")).timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.ofString()).body();
        var selected = metrics.lines().filter(line -> line.matches(
                "kv_(jvm_heap_used_bytes|jvm_gc_collections_total|jvm_gc_collection_seconds_total|worker_queued_requests|active_connections|wal_bytes|replication_lag_entries|worker_rejections_total|tls_handshake_failures_total|tls_admission_rejections_total).*"))
                .toList();
        System.out.printf(Locale.ROOT, "elapsed_s=%d reads=%d writes=%d expected_fault_responses=%d timeouts=%d unexpected=%d "
                        + "window_samples=%d p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f %s%n",
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began), reads.sum(), writes.sum(),
                faultResponses.sum(), timeouts.sum(), unexpected.sum(), durations.size(),
                percentile(durations, .50), percentile(durations, .95), percentile(durations, .99),
                String.join("; ", selected));
    }

    private static double percentile(List<Long> durations, double rank) {
        if (durations.isEmpty()) return 0;
        return durations.get((int) Math.ceil(rank * durations.size()) - 1) / 1e6;
    }

    private static Request set(byte[] key) {
        return new Request(Op.SET, UUID.randomUUID(), 0, key, new byte[512]);
    }

    private Client newClient() throws Exception {
        return new Client(new InetSocketAddress("127.0.0.1", nodes[0].port()), Duration.ofSeconds(12), clientTls, null);
    }

    private void start(int index) throws Exception { nodes[index] = new Node(configs[index], Clock.systemUTC()); }
    private void stop(int index) throws Exception {
        if (nodes[index] == null) return;
        nodes[index].close();
        nodes[index] = null;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}

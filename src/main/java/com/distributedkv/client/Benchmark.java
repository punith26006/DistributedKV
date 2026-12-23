package com.distributedkv.client;

import com.distributedkv.protocol.Wire;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class Benchmark {
    private static final int SUB_BUCKETS = 64;
    private static final int BUCKETS = 64 * SUB_BUCKETS;
    private static final byte[] EMPTY = new byte[0];
    private static final Duration TIMEOUT = Duration.ofSeconds(4);

    private Benchmark() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 9 || args.length > 10 || (args.length == 10 && !args[9].equals("reuse"))) {
            throw new IllegalArgumentException("Expected host port clients readPercent warmMs sampleMs keys valueBytes seed [reuse]");
        }
        InetSocketAddress address = new InetSocketAddress(args[0], Integer.parseInt(args[1]));
        int clients = Integer.parseInt(args[2]);
        int readPercent = Integer.parseInt(args[3]);
        long warmMs = Long.parseLong(args[4]);
        long sampleMs = Long.parseLong(args[5]);
        int keys = Integer.parseInt(args[6]);
        int size = Integer.parseInt(args[7]);
        long seed = Long.parseLong(args[8]);
        if (clients < 1 || clients > 128 || readPercent < 0 || readPercent > 100
                || warmMs < 0 || warmMs > 60_000 || sampleMs < 100 || sampleMs > 300_000
                || keys < 1 || keys > 50_000 || size < 0 || size > Wire.MAX_VALUE) {
            throw new IllegalArgumentException("Benchmark parameters out of range");
        }
        byte[][] keyset = new byte[keys][];
        byte[] value = new byte[size];
        new SplittableRandom(seed).nextBytes(value);
        UUID nonce = UUID.randomUUID();
        for (int i = 0; i < keys; i++) keyset[i] = ByteBuffer.allocate(4).putInt(i).array();
        if (args.length == 9) populate(address, keyset, value, nonce);
        Run run = new Run(address, keyset, value, readPercent, warmMs, sampleMs, seed, nonce);
        Sample total = new Sample();
        try (var workers = Executors.newFixedThreadPool(clients)) {
            var jobs = new ArrayList<Future<Sample>>(clients);
            for (int i = 0; i < clients; i++) {
                final int worker = i;
                jobs.add(workers.submit(() -> run.sample(worker)));
            }
            run.release();
            for (var job : jobs) total.add(job.get());
        }
        double seconds = (Math.max(run.end, total.ended) - run.start) / 1e9;
        System.out.printf(Locale.ROOT,
                "%d,%d,%d,%d,%d,%d,%d,%.6f,%d,%d,%d,%.3f,%.3f,%.3f,%.3f%n",
                clients, readPercent, warmMs, sampleMs, keys, size, seed, seconds,
                total.ok, total.errors, total.timeouts, total.ok / seconds,
                total.percentile(0.50), total.percentile(0.95), total.percentile(0.99));
    }

    private static void populate(InetSocketAddress address, byte[][] keyset, byte[] value, UUID nonce)
            throws IOException, InterruptedException {
        Client client = null;
        try {
            for (int i = 0; i < keyset.length; i++) {
                var request = new Wire.Request(Wire.Op.SET,
                        new UUID(nonce.getMostSignificantBits(), nonce.getLeastSignificantBits() + i),
                        0, keyset[i], value);
                long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
                while (true) {
                    Wire.Response response = null;
                    try {
                        if (client == null) client = new Client(address, TIMEOUT);
                        response = client.send(request);
                    } catch (IOException e) {
                        if (client != null) client.close();
                        client = null;
                    }
                    if (response != null) {
                        if (response.code() == Wire.Code.OK) break;
                        if (response.code() != Wire.Code.UNKNOWN && response.code() != Wire.Code.UNAVAILABLE) {
                            throw new IOException("Dataset load rejected: " + response.code());
                        }
                    }
                    if (System.nanoTime() >= deadline) throw new IOException("Dataset load retry budget exceeded");
                    Thread.sleep(25);
                }
            }
        } finally {
            if (client != null) client.close();
        }
    }

    private static final class Run {
        private final CountDownLatch startSignal = new CountDownLatch(1);
        private final InetSocketAddress address;
        private final byte[][] keys;
        private final byte[] value;
        private final int readPercent;
        private final long warmMs;
        private final long sampleMs;
        private final long seed;
        private final UUID nonce;
        private long start;
        private long end;

        Run(InetSocketAddress address, byte[][] keys, byte[] value, int readPercent,
            long warmMs, long sampleMs, long seed, UUID nonce) {
            this.address = address;
            this.keys = keys;
            this.value = value;
            this.readPercent = readPercent;
            this.warmMs = warmMs;
            this.sampleMs = sampleMs;
            this.seed = seed;
            this.nonce = nonce;
        }

        void release() {
            // Leave a short interval for scheduled workers to reach the common start.
            start = System.nanoTime() + (warmMs + 50) * 1_000_000;
            end = start + sampleMs * 1_000_000;
            startSignal.countDown();
        }

        Sample sample(int worker) throws Exception {
            Sample sample = new Sample();
            SplittableRandom random = new SplittableRandom(seed ^ (worker * 0x9e3779b97f4a7c15L));
            long sequence = nonce.getLeastSignificantBits();
            long prefix = nonce.getMostSignificantBits() ^ (worker + 1L);
            startSignal.await();
            Client client = null;
            try {
                long now;
                while ((now = System.nanoTime()) < end) {
                    boolean measure = now >= start;
                    byte[] key = keys[random.nextInt(keys.length)];
                    boolean read = random.nextInt(100) < readPercent;
                    var request = read ? new Wire.Request(Wire.Op.GET, Wire.NO_ID, 0, key, EMPTY)
                            : new Wire.Request(Wire.Op.SET, new UUID(prefix, sequence++), 0, key, value);
                    try {
                        if (client == null) client = new Client(address, TIMEOUT);
                        var response = client.send(request);
                        if (measure) {
                            if (response.code() == Wire.Code.OK) sample.success(System.nanoTime() - now);
                            else sample.errors++;
                        }
                    } catch (IOException failure) {
                        if (measure) {
                            if (failure instanceof SocketTimeoutException) sample.timeouts++;
                            else sample.errors++;
                        }
                        if (client != null) client.close();
                        client = null;
                        Thread.sleep(1);
                    }
                    if (measure) sample.ended = System.nanoTime();
                }
            } finally {
                if (client != null) client.close();
            }
            return sample;
        }
    }

    private static final class Sample {
        private final long[] histogram = new long[BUCKETS];
        private long ok;
        private long errors;
        private long timeouts;
        private long ended;

        void success(long elapsed) {
            int exponent = 63 - Long.numberOfLeadingZeros(Math.max(1, elapsed));
            long base = 1L << exponent;
            long width = Math.max(1, base / SUB_BUCKETS);
            int bucket = (int) ((elapsed - base) / width);
            histogram[exponent * SUB_BUCKETS + Math.max(0, bucket)]++;
            ok++;
        }

        void add(Sample other) {
            ok += other.ok;
            errors += other.errors;
            timeouts += other.timeouts;
            ended = Math.max(ended, other.ended);
            for (int i = 0; i < histogram.length; i++) histogram[i] += other.histogram[i];
        }

        double percentile(double quantile) {
            if (ok == 0) return Double.NaN;
            long rank = (long) Math.ceil(ok * quantile);
            long seen = 0;
            for (int i = 0; i < histogram.length; i++) {
                seen += histogram[i];
                if (seen >= rank) {
                    long base = 1L << (i / SUB_BUCKETS);
                    long width = Math.max(1, base / SUB_BUCKETS);
                    return (base + (i % SUB_BUCKETS + 1) * width) / 1000.0;
                }
            }
            throw new IllegalStateException("Latency sample count mismatch");
        }
    }
}

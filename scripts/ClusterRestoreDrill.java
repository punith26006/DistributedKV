import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire.*;
import com.distributedkv.protocol.Wire;
import com.distributedkv.replication.Database.Snapshot;
import com.distributedkv.server.Node;
import com.distributedkv.wal.Mutation;
import com.distributedkv.wal.Wal;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

class ClusterRestoreDrill {
    static final byte[] EMPTY = new byte[0];
    static final String CLUSTER = "release-drill";
    static final long LIMIT = 128L << 20;
    static final int MAX_ENTRIES = 200_000;
    static final Request FIRST = request("first", "preserved");
    static final Request SECOND = request("second", "committed");
    static final Clock CLOCK = Clock.systemUTC();

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass the PowerShell 7 executable as the only argument");
        Path root = Files.createTempDirectory(Files.createDirectories(Path.of(".local")), "cluster-restore-drill-");
        restore(root, args[0]);
    }

    static void restore(Path root, String pwsh) throws Exception {
        var original = members(root, "original");
        var restored = members(root, "restored");
        var backups = members(root, "backups");
        var fork = members(root, "fork");
        var stale = members(root, "stale");
        Snapshot before;
        try (var cluster = new Cluster(original)) {
            check(cluster.send(FIRST).index() == 1, "initial entry was not committed");
            check(cluster.send(SECOND).index() == 2, "second entry was not committed");
            before = cluster.converge(2);
        }
        System.out.printf("Original group fenced: index=%d digest=%s%n", before.progress().committed(), before.hash());
        for (int i = 0; i < 3; i++) {
            run(pwsh, "scripts/backup.ps1", "-SourceWal", original[i].toString(),
                    "-BackupFile", backups[i].toString(), "-CommittedIndex", "2", "-Quiesced");
            run(pwsh, "scripts/restore.ps1", "-BackupFile", backups[i].toString(), "-NewWal", restored[i].toString());
        }
        validateSet(restored, 2);
        rejectSet(new Path[] {restored[0], restored[1]}, "three WALs");
        writeFixture(stale[2], 2, FIRST);
        writeFixture(fork[2], 2, FIRST, request("second", "different"));
        rejectSet(new Path[] {restored[0], restored[1], stale[2]}, "unexpected committed index");
        rejectSet(new Path[] {restored[0], restored[1], fork[2]}, "divergent log");
        rejectSet(new Path[] {restored[0], restored[1], restored[1]}, "replica owner");
        try (var cluster = new Cluster(restored)) {
            Snapshot recovered = cluster.converge(2);
            check(recovered.hash().equals(before.hash()), "restored digest changed");
            var found = cluster.send(new Request(Op.GET, Wire.NO_ID, 0, SECOND.key(), EMPTY));
            check(found.code() == Code.OK && Arrays.equals(found.value(), SECOND.value()), "restored key mismatch");
            check(cluster.send(SECOND).index() == 2, "deduplication index changed");
            check(cluster.converge(2).hash().equals(before.hash()), "retry changed committed state");
            check(cluster.send(request("post-restore", "successful")).index() == 3, "recovery did not preserve write quorum");
            System.out.printf("RESTORE PASS: restored index=2 digest=%s, original retry index=2, new quorum write index=%d%n",
                    recovered.hash(), cluster.converge(3).progress().committed());
        }
    }

    static void validateSet(Path[] files, long expected) throws IOException {
        if (files.length != 3) throw new IOException("restore needs three WALs");
        for (int i = 0; i < files.length; i++) {
            var details = Wal.inspect(files[i]);
            var id = new String(java.util.Base64.getDecoder().decode(details.ownerBase64()), StandardCharsets.UTF_8);
            if (!id.equals(owner(i))) throw new IOException("replica owner mismatch");
            if (details.last() != expected || details.committed() != expected) throw new IOException("unexpected committed index");
        }
        try (var first = new Wal(files[0], owner(0), LIMIT, MAX_ENTRIES);
             var second = new Wal(files[1], owner(1), LIMIT, MAX_ENTRIES);
             var third = new Wal(files[2], owner(2), LIMIT, MAX_ENTRIES)) {
            for (long index = 1; index <= expected; index++) {
                var mutation = first.entry(index);
                if (!mutation.identical(second.entry(index)) || !mutation.identical(third.entry(index))) {
                    throw new IOException("divergent log at index " + index);
                }
            }
        }
    }

    static void rejectSet(Path[] files, String reason) throws IOException {
        try { validateSet(files, 2); }
        catch (IOException e) {
            if (!e.getMessage().contains(reason)) throw e;
            System.out.println("Fenced restore preflight rejected " + e.getMessage());
            return;
        }
        throw new IllegalStateException("Preflight accepted " + reason);
    }

    static void writeFixture(Path path, int slot, Request... requests) throws IOException {
        try (var wal = new Wal(path, owner(slot), LIMIT, MAX_ENTRIES)) {
            for (int i = 0; i < requests.length; i++) {
                check(wal.append(i + 1, Mutation.from(requests[i], 0)), "fixture rejected");
                wal.commit(i + 1);
            }
        }
    }

    static Path[] members(Path root, String set) throws IOException {
        Path path = Files.createDirectory(root.resolve(set));
        return new Path[]{path.resolve("0.wal"), path.resolve("1.wal"), path.resolve("2.wal")};
    }

    static String owner(int slot) { return "cluster/" + CLUSTER + "/distributed-kv-" + slot; }

    static Request request(String key, String value) {
        return new Request(Op.SET, UUID.randomUUID(), 0, key.getBytes(StandardCharsets.UTF_8),
                value.getBytes(StandardCharsets.UTF_8));
    }

    static Client client(Node node) throws IOException {
        return new Client(new InetSocketAddress("127.0.0.1", node.port()), Duration.ofSeconds(8));
    }

    static void run(String pwsh, String script, String... args) throws Exception {
        var cmd = new java.util.ArrayList<>(java.util.List.of(pwsh, "-NoProfile", "-File", script));
        cmd.addAll(Arrays.asList(args));
        var process = new ProcessBuilder(cmd).inheritIO().start();
        try { check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0, "Script failed: " + script); }
        finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    static class Cluster implements AutoCloseable {
        final Node[] nodes = new Node[3];

        Cluster(Path[] paths) throws Exception {
            int[] ports = new int[3];
            var used = new HashSet<Integer>();
            for (int i = 0; i < 3; i++) {
                do {
                    try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
                        ports[i] = socket.getLocalPort();
                    }
                } while (!used.add(ports[i]));
            }
            String peerToken = UUID.randomUUID().toString();
            try {
                for (int slot : new int[]{1, 2, 0}) {
                    Map<String, String> environment = new HashMap<>(Map.of("KV_MODE", "cluster", "KV_CLUSTER", CLUSTER,
                            "KV_ID", "distributed-kv-" + slot, "KV_PEER_TOKEN", peerToken,
                            "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0", "KV_WAL", paths[slot].toString(),
                            "KV_HEARTBEAT_MS", "100", "KV_PEER_PORT", "" + ports[slot]));
                    for (int i : new int[]{1, 2}) {
                        environment.put("KV_PEER_HOST_" + i, "127.0.0.1");
                        environment.put("KV_PEER_PORT_" + i, "" + ports[i]);
                    }
                    nodes[slot] = new Node(Config.from(environment), CLOCK);
                }
                awaitQuorum();
            } catch (Exception e) {
                try { close(); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
                throw e;
            }
        }

        void awaitQuorum() throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!nodes[0].database().quorum() && System.nanoTime() < until) Thread.sleep(20);
            check(nodes[0].database().quorum(), "leader did not find a quorum");
        }

        Response send(Request request) throws IOException {
            try (var client = client(nodes[0])) { return client.send(request); }
        }

        Snapshot converge(long index) throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            do {
                Snapshot first = nodes[0].database().tryCommittedSnapshot();
                Snapshot second = nodes[1].database().tryCommittedSnapshot();
                Snapshot third = nodes[2].database().tryCommittedSnapshot();
                if (first != null && second != null && third != null &&
                        first.progress().committed() == index && first.progress().applied() == index &&
                        first.progress().last() == index && first.equals(second) && first.equals(third)) return first;
                Thread.sleep(25);
            } while (System.nanoTime() < until);
            throw new IllegalStateException("Replicas did not converge at index " + index);
        }

        @Override public void close() throws IOException {
            IOException failure = null;
            for (Node node : nodes) {
                if (node == null) continue;
                try { node.close(); }
                catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            }
            if (failure != null) throw failure;
        }
    }
}

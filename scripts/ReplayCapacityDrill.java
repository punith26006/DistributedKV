import com.distributedkv.client.Client;
import com.distributedkv.config.Config;
import com.distributedkv.protocol.Wire;
import com.distributedkv.protocol.Wire.*;
import com.distributedkv.replication.Database.Snapshot;
import com.distributedkv.server.Node;
import com.distributedkv.wal.Mutation;
import com.distributedkv.wal.Wal;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Exercises replay and configured limits without relying on physical disk exhaustion. */
class ReplayCapacityDrill {
    private static final long MIB = 1L << 20;
    private static final int ENTRIES = 12_288;
    private static final byte[] EMPTY = new byte[0];

    public static void main(String[] args) throws Exception {
        var local = Files.createDirectories(Path.of(".local"));
        if (Files.getFileStore(local).getUsableSpace() < 512 * MIB) {
            throw new IllegalStateException("Need at least 512 MiB free space for the capped 64 MiB fixture");
        }
        var directory = Files.createTempDirectory(local, "replay-capacity-");
        replay(directory.resolve("long.wal"));
        capacity(directory.resolve("wal-cap.wal"), true);
        capacity(directory.resolve("live-cap.wal"), false);
    }

    private static void replay(Path path) throws Exception {
        try (var wal = new Wal(path, "durable/distributed-kv/local", 64 * MIB, 200_000)) {
            for (int index = 1; index <= ENTRIES; index++) {
                var request = fixture(index);
                require(wal.append(index, Mutation.from(request, 0)), "Fixture exceeded its WAL cap");
                wal.commit(index);
            }
        }
        var config = settings(path, 64, 2);
        String hash;
        long began = System.nanoTime();
        try (var node = new Node(config, Clock.systemUTC()); var client = connect(node)) {
            var snapshot = snapshot(node);
            require(snapshot.progress().applied() == ENTRIES && snapshot.progress().committed() == ENTRIES,
                    "Replay index mismatch");
            hash = snapshot.hash();
            for (int index = ENTRIES - 127; index <= ENTRIES; index += 13) {
                var expected = fixture(index);
                var observed = client.send(new Request(Op.GET, Wire.NO_ID, 0, expected.key(), EMPTY));
                require(observed.code() == Code.OK && Arrays.equals(expected.value(), observed.value()),
                        "Replay value mismatch");
            }
            var duplicate = client.send(fixture(1));
            require(duplicate.code() == Code.OK && duplicate.index() == 1, "Early request deduplication changed");
            require(snapshot(node).hash().equals(hash), "Deduplication changed the digest");
            System.out.printf(Locale.ROOT, "LARGE REPLAY PASS entries=%d bytes=%d startup_and_checks_seconds=%.3f digest=%s%n",
                    ENTRIES, Files.size(path), (System.nanoTime() - began) / 1e9, hash);
        }
        try (var node = new Node(config, Clock.systemUTC())) {
            require(snapshot(node).hash().equals(hash), "Second startup changed the digest");
        }
    }

    private static void capacity(Path path, boolean walFirst) throws Exception {
        var config = settings(path, walFirst ? 1 : 4, 1);
        Snapshot before;
        try (var node = new Node(config, Clock.systemUTC()); var client = connect(node)) {
            for (int index = 1; index <= 100; index++) {
                byte[] key = ByteBuffer.allocate(4).putInt(walFirst ? 0 : index).array();
                Request request = new Request(Op.SET, UUID.randomUUID(), 0, key, new byte[32 << 10]);
                var result = client.send(request);
                if (result.code() == Code.CAPACITY) break;
                require(result.code() == Code.OK && result.index() == index, "Unexpected result at capacity");
            }
            before = snapshot(node);
            require(before.progress().committed() == 31 && before.progress().last() == 31,
                    "Limit failed to preserve committed and last index");
            require(client.send(new Request(Op.GET, Wire.NO_ID, 0,
                    ByteBuffer.allocate(4).putInt(walFirst ? 0 : 1).array(), EMPTY)).code() == Code.OK,
                    "Capacity failure blocked committed reads");
        }
        try (var node = new Node(config, Clock.systemUTC())) {
            require(snapshot(node).equals(before), "Capacity rejection altered restored state");
        }
        System.out.printf("%s CAPACITY PASS index=31 bytes=%d digest=%s%n",
                walFirst ? "WAL" : "LIVE STORE", Files.size(path), before.hash());
    }

    private static Config settings(Path path, int walMib, int storageMib) throws Exception {
        return Config.from(Map.of("KV_MODE", "durable", "KV_WAL", path.toString(), "KV_WAL_MIB", "" + walMib,
                "KV_STORAGE_MIB", "" + storageMib, "KV_CLIENT_PORT", "0", "KV_HTTP_PORT", "0"));
    }

    private static Client connect(Node node) throws Exception {
        return new Client(new InetSocketAddress("127.0.0.1", node.port()), Duration.ofSeconds(5));
    }

    private static Snapshot snapshot(Node node) throws Exception {
        for (int poll = 0; poll < 100; poll++) {
            Snapshot snapshot = node.database().tryCommittedSnapshot();
            if (snapshot != null) return snapshot;
            Thread.sleep(5);
        }
        throw new IllegalStateException("Could not read a committed snapshot");
    }

    private static Request fixture(int index) {
        byte[] key = {(byte) (index % 128)};
        byte[] value = ByteBuffer.allocate(4096).putInt(index).array();
        return new Request(Op.SET, new UUID(17, index), 0, key, value);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}

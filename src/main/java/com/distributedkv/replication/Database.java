package com.distributedkv.replication;

import com.distributedkv.client.Client;
import com.distributedkv.transport.TlsConfig;
import com.distributedkv.protocol.Wire;
import com.distributedkv.protocol.Wire.Code;
import com.distributedkv.protocol.Wire.Op;
import com.distributedkv.protocol.Wire.Request;
import com.distributedkv.protocol.Wire.Response;
import com.distributedkv.storage.Store;
import com.distributedkv.wal.Mutation;
import com.distributedkv.wal.Wal;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

public final class Database {
    public enum Role { CACHE, STANDALONE, LEADER, FOLLOWER }
    public record PeerAddress(String id, String host, int port) {}
    public record PeerHealth(String id, boolean up, long committed, long catchupNanos) {}
    public record Progress(long committed, long applied, long last) {}
    public record Snapshot(Progress progress, String hash) {}

    private static final System.Logger LOG = System.getLogger(Database.class.getName());
    private static final byte[] EMPTY = new byte[0];
    private static final int CATCHUP_BATCH = 8;
    private final ReentrantLock mutationLock = new ReentrantLock(true);
    private final Store store;
    private final Wal wal;
    private final Role role;
    private final byte[] nodeId;
    private final Clock clock;
    private final byte[] credential;
    private final List<Peer> peers;
    private final Duration peerTimeout;
    private final TlsConfig peerTls;
    private final long heartbeatExpiry;
    private final long recoveryNanos;
    private final LongAdder mutationLockAttempts = new LongAdder();
    private final LongAdder mutationLockNanos = new LongAdder();
    private final LongAdder mutationLockTimeouts = new LongAdder();
    private final LongAdder peerRpcCount = new LongAdder();
    private final LongAdder peerRpcNanos = new LongAdder();
    private volatile long applied;
    private volatile boolean failed;
    private volatile long deduplicated;

    private static final class Peer {
        final PeerAddress address;
        volatile long lastSuccess;
        volatile long committed;
        volatile long catchupNanos;
        volatile boolean reachable;
        long catchupStarted;

        Peer(PeerAddress address) { this.address = address; }
    }

    public Database(Role role, String nodeId, Store store, Wal wal, Clock clock, byte[] credential,
                    List<PeerAddress> addresses, Duration timeout, Duration heartbeatInterval,
                    long startupNanos, TlsConfig peerTls) throws IOException {
        this.role = role;
        this.nodeId = nodeId.getBytes(StandardCharsets.US_ASCII);
        this.store = store;
        this.wal = wal;
        this.clock = clock;
        this.credential = credential.clone();
        peers = addresses.stream().map(Peer::new).toList();
        peerTimeout = timeout;
        this.peerTls = peerTls;
        heartbeatExpiry = Math.max(3 * heartbeatInterval.toNanos(), 4 * timeout.toNanos());
        if (wal != null) {
            for (long index = 1; index <= wal.committed(); index++) apply(index, wal.entry(index));
        }
        recoveryNanos = System.nanoTime() - startupNanos;
    }

    public Response client(Request request) {
        if (request.op().peer()) return Response.of(Code.UNAUTHORIZED);
        if (!healthy()) return Response.of(Code.STORAGE_ERROR);
        if (request.op() == Op.PING) return Response.of(Code.OK);
        if (role == Role.FOLLOWER) return Response.of(Code.NOT_LEADER);
        if (request.op() == Op.GET) {
            byte[] value = store.get(request.key());
            return value == null ? Response.of(Code.MISSING) : new Response(Code.OK, 0, value);
        }
        if (role == Role.CACHE) {
            Mutation mutation = Mutation.from(request, clock.millis());
            if (mutation.op() == Op.DELETE) store.delete(mutation.key());
            else if (!store.put(mutation.key(), mutation.value(), mutation.expiresAt())) {
                return Response.of(Code.CAPACITY);
            }
            return Response.of(Code.OK);
        }
        try {
            if (!lockForMutation()) return Response.of(Code.UNAVAILABLE);
            try {
                return mutate(request);
            } finally {
                mutationLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Response.of(Code.UNKNOWN);
        } catch (IOException e) {
            failStorage();
            return Response.of(Code.UNKNOWN);
        }
    }

    private boolean lockForMutation() throws InterruptedException {
        long started = System.nanoTime();
        try {
            if (mutationLock.tryLock(1500, TimeUnit.MILLISECONDS)) return true;
            mutationLockTimeouts.increment();
            return false;
        } finally {
            mutationLockNanos.add(System.nanoTime() - started);
            mutationLockAttempts.increment();
        }
    }

    private Response mutate(Request request) throws IOException {
        if (!healthy()) return Response.of(Code.STORAGE_ERROR);
        long existing = wal.requestIndex(request.id());
        if (existing != 0) {
            Mutation prior = wal.entry(existing);
            if (!prior.matches(request)) return Response.of(Code.CONFLICT);
            deduplicated++;
            if (existing <= applied || finishPending(prior)) return committed(existing);
            return Response.of(Code.UNKNOWN);
        }
        if (wal.last() != applied) return Response.of(Code.UNAVAILABLE);
        Mutation mutation = Mutation.from(request, clock.millis());
        if (request.op() == Op.SET && !store.canPut(request.key(), request.value())) {
            return Response.of(Code.CAPACITY);
        }
        long index = wal.last() + 1;
        if (!wal.append(index, mutation)) return Response.of(Code.CAPACITY);
        return finishPending(mutation) ? committed(index) : Response.of(Code.UNKNOWN);
    }

    private boolean finishPending(Mutation mutation) throws IOException {
        long index = wal.last();
        if (role == Role.LEADER) {
            boolean majority = false;
            for (Peer peer : peers) {
                if (replicate(peer, mutation)) { majority = true; break; }
                if (failed) return false;
            }
            if (!majority) return false;
        }
        wal.commit(index);
        apply(index, mutation);
        return true;
    }

    private void apply(long index, Mutation mutation) throws IOException {
        if (mutation.op() == Op.DELETE) store.delete(mutation.key());
        else if (!store.put(mutation.key(), mutation.value(), mutation.expiresAt())) {
            throw new IOException("Committed data exceeds configured storage capacity");
        }
        applied = index;
    }

    private static Response committed(long index) { return new Response(Code.OK, index, EMPTY); }

    public Response peer(Request request) {
        if (role != Role.FOLLOWER || !request.op().peer() || !request.id().equals(Wire.NO_ID)
                || !MessageDigest.isEqual(credential, request.key())) return Response.of(Code.UNAUTHORIZED);
        if (!mutationLock.tryLock()) return Response.of(Code.UNAVAILABLE);
        try {
            if (!healthy()) return Response.of(Code.STORAGE_ERROR);
            return switch (request.op()) {
                case STATUS -> status(request);
                case APPEND -> append(request);
                case COMMIT -> commit(request);
                default -> Response.of(Code.BAD_REQUEST);
            };
        } catch (IOException e) {
            failStorage();
            return Response.of(Code.STORAGE_ERROR);
        } finally {
            mutationLock.unlock();
        }
    }

    private Response status(Request request) {
        if (request.argument() != 0 || request.value().length != 0) return Response.of(Code.BAD_REQUEST);
        return new Response(Code.OK, wal.committed(),
                ByteBuffer.allocate(8 + nodeId.length).putLong(wal.last()).put(nodeId).array());
    }

    private Response append(Request request) throws IOException {
        Mutation mutation;
        try { mutation = Mutation.decode(ByteBuffer.wrap(request.value())); }
        catch (IOException malformed) { return Response.of(Code.BAD_REQUEST); }
        long index = request.argument();
        if (index <= 0 || index > wal.last() + 1) return Response.of(Code.CONFLICT);
        if (index <= wal.last()) {
            return wal.entry(index).identical(mutation) ? committed(index) : Response.of(Code.CONFLICT);
        }
        if (wal.last() != wal.committed() || wal.requestIndex(mutation.id()) != 0) {
            return Response.of(Code.CONFLICT);
        }
        if (mutation.op() == Op.SET && !store.canPut(mutation.key(), mutation.value())) {
            return Response.of(Code.CAPACITY);
        }
        return wal.append(index, mutation) ? committed(index) : Response.of(Code.CAPACITY);
    }

    private Response commit(Request request) throws IOException {
        long index = request.argument();
        if (request.value().length != 0) return Response.of(Code.BAD_REQUEST);
        if (index <= 0 || index > wal.last()) return Response.of(Code.CONFLICT);
        if (index <= applied) return committed(index);
        Mutation mutation = wal.entry(index);
        wal.commit(index);
        apply(index, mutation);
        return committed(index);
    }

    public void maintain() {
        if (!healthy()) return;
        if (role != Role.FOLLOWER) store.expire(128);
        if (wal == null || role == Role.FOLLOWER || !mutationLock.tryLock()) return;
        try {
            if (!healthy()) return;
            if (wal.last() > applied) finishPending(wal.entry(wal.last()));
            for (Peer peer : peers) {
                if (healthy()) replicate(peer, null);
            }
        } catch (IOException e) {
            failStorage();
        } finally {
            mutationLock.unlock();
        }
    }

    /**
     * Copy a bounded committed prefix, then optionally append the one pending mutation.
     * A follower's existing rightmost entry is checked before building on its append-only log.
     */
    private boolean replicate(Peer peer, Mutation pending) throws IOException {
        PeerAddress address = peer.address;
        Client client = null;
        try {
            client = connect(address);
            Response status = rpc(client, Op.STATUS, 0, EMPTY);
            byte[] expectedId = address.id().getBytes(StandardCharsets.US_ASCII);
            if (status.code() != Code.OK || status.value().length != 8 + expectedId.length
                    || !java.util.Arrays.equals(status.value(), 8, status.value().length,
                    expectedId, 0, expectedId.length)) {
                peer.reachable = false;
                return false;
            }
            long committed = status.index();
            long last = ByteBuffer.wrap(status.value()).getLong();
            if (committed < 0 || last < committed || last - committed > 1
                    || committed > wal.committed() || last > wal.last()) return divergent(peer);
            if (last != 0) {
                Response witness = rpc(client, Op.APPEND, last, wal.entry(last).encode());
                if (witness.code() == Code.CONFLICT) return divergent(peer);
                if (!accepted(witness, last)) { peer.reachable = false; return false; }
            }
            peer.committed = committed;
            peer.lastSuccess = System.nanoTime();
            peer.reachable = true;
            if (committed < wal.committed() && peer.catchupStarted == 0) {
                peer.catchupStarted = System.nanoTime();
            }
            long end = Math.min(wal.committed(), committed + CATCHUP_BATCH);
            for (long index = committed + 1; index <= end; index++) {
                if (index > last) {
                    Response append = rpc(client, Op.APPEND, index, wal.entry(index).encode());
                    if (append.code() == Code.CONFLICT) return divergent(peer);
                    if (!accepted(append, index)) { peer.reachable = false; return false; }
                }
                Response commit = rpc(client, Op.COMMIT, index, EMPTY);
                if (commit.code() == Code.CONFLICT) return divergent(peer);
                if (!accepted(commit, index)) { peer.reachable = false; return false; }
                peer.committed = index;
            }
            if (peer.committed != wal.committed()) return false;
            if (peer.catchupStarted != 0) {
                peer.catchupNanos = System.nanoTime() - peer.catchupStarted;
                peer.catchupStarted = 0;
            }
            if (pending == null) return true;
            long index = wal.last();
            if (last == index) return true; // The witness above acknowledged an identical durable entry.
            Response appended = rpc(client, Op.APPEND, index, pending.encode());
            if (appended.code() == Code.CONFLICT) return divergent(peer);
            if (!accepted(appended, index)) { peer.reachable = false; return false; }
            return true;
        } catch (PeerUnavailable e) {
            peer.reachable = false;
            return false;
        } finally {
            if (client != null) {
                try { client.close(); } catch (IOException ignored) { /* Result already determined. */ }
            }
        }
    }

    private Client connect(PeerAddress address) throws PeerUnavailable {
        try {
            return new Client(new InetSocketAddress(address.host(), address.port()), peerTimeout, peerTls, address.id());
        } catch (IOException | java.nio.channels.UnresolvedAddressException e) {
            throw new PeerUnavailable(e);
        }
    }

    private Response rpc(Client client, Op op, long index, byte[] value) throws PeerUnavailable {
        long started = System.nanoTime();
        try {
            return client.send(new Request(op, Wire.NO_ID, index, credential, value));
        } catch (IOException e) {
            throw new PeerUnavailable(e);
        } finally {
            peerRpcNanos.add(System.nanoTime() - started);
            peerRpcCount.increment();
        }
    }

    private static final class PeerUnavailable extends IOException {
        private static final long serialVersionUID = 1L;
        PeerUnavailable(Exception cause) { super(cause); }
    }

    private static boolean accepted(Response response, long index) {
        return response.code() == Code.OK && response.index() == index && response.value().length == 0;
    }

    private boolean divergent(Peer peer) {
        peer.reachable = false;
        failed = true;
        LOG.log(System.Logger.Level.ERROR, "Replication log conflict; operator recovery required");
        return false;
    }

    private void failStorage() {
        if (!failed) LOG.log(System.Logger.Level.ERROR, "Storage operation failed; operator recovery required");
        failed = true;
    }

    public Role role() { return role; }
    public boolean healthy() { return !failed && (wal == null || wal.healthy()); }
    public boolean ready() { return healthy() && (role != Role.LEADER || quorum()); }
    public boolean quorum() {
        return healthy() && (role == Role.STANDALONE || role == Role.CACHE
                || (role == Role.LEADER && peers.stream().anyMatch(this::peerUp)));
    }
    private boolean peerUp(Peer peer) {
        return peer.reachable && System.nanoTime() - peer.lastSuccess < heartbeatExpiry;
    }
    public List<PeerHealth> peers() {
        return peers.stream().map(p -> new PeerHealth(p.address.id(), peerUp(p), p.committed,
                p.catchupNanos)).toList();
    }
    public Progress progress() {
        return wal == null ? new Progress(0, 0, 0) : new Progress(wal.committed(), applied, wal.last());
    }
    public long walBytes() { return wal == null ? 0 : wal.size(); }
    public long walSyncCount() { return wal == null ? 0 : wal.syncCount(); }
    public long walSyncNanos() { return wal == null ? 0 : wal.syncNanos(); }
    public long mutationLockAttempts() { return mutationLockAttempts.sum(); }
    public long mutationLockNanos() { return mutationLockNanos.sum(); }
    public long mutationLockTimeouts() { return mutationLockTimeouts.sum(); }
    public long peerRpcCount() { return peerRpcCount.sum(); }
    public long peerRpcNanos() { return peerRpcNanos.sum(); }
    public long recoveryNanos() { return recoveryNanos; }
    public long deduplicated() { return deduplicated; }
    public Store.Stats storageStats() { return store.stats(); }
    public String stateHash() { return store.stateHash(); }

    public Snapshot tryCommittedSnapshot() {
        if (wal == null || !mutationLock.tryLock()) return null;
        try {
            return healthy() ? new Snapshot(progress(), stateHash()) : null;
        } finally {
            mutationLock.unlock();
        }
    }
}

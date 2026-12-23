package com.distributedkv.transport;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLPeerUnverifiedException;

/** An owner-thread SSLEngine pump over an existing nonblocking socket. */
public final class TlsChannel {
    @FunctionalInterface
    public interface Tasks {
        void submit(Runnable task);
    }

    private static final ByteBuffer EMPTY = ByteBuffer.allocate(0).asReadOnlyBuffer();
    private static final int MAX_BUFFER = 64 * 1024;
    private final SocketChannel socket;
    private final SSLEngine engine;
    private final String expectedPeer;
    private final Tasks tasks;
    private ByteBuffer netInput;
    private ByteBuffer netOutput;
    private ByteBuffer application;
    private volatile boolean working;
    private volatile RuntimeException taskFailure;
    private boolean verified;

    public TlsChannel(SocketChannel socket, SSLEngine engine, String expectedPeer, Tasks tasks) throws SSLException {
        this.socket = socket;
        this.engine = engine;
        this.expectedPeer = expectedPeer;
        this.tasks = tasks;
        netInput = allocate(engine.getSession().getPacketBufferSize());
        netOutput = allocate(engine.getSession().getPacketBufferSize()).flip();
        application = allocate(engine.getSession().getApplicationBufferSize()).flip();
        engine.beginHandshake();
    }

    public boolean verified() { return verified; }
    public boolean hasApplication() { return application.hasRemaining(); }
    public boolean flushed() { return !netOutput.hasRemaining(); }

    public int read(ByteBuffer target) {
        int count = Math.min(application.remaining(), target.remaining());
        if (count != 0) {
            int limit = application.limit();
            application.limit(application.position() + count);
            target.put(application);
            application.limit(limit);
        }
        return count;
    }

    /** Drive pending work and return the socket interest needed for further progress. */
    public int advance(ByteBuffer outbound, boolean acceptApplication) throws IOException {
        if (working) return 0;
        if (taskFailure != null) throw new SSLException("TLS delegated task failed", taskFailure);
        for (int i = 0; i < 128; i++) {
            if (netOutput.hasRemaining()) {
                socket.write(netOutput);
                if (netOutput.hasRemaining()) return SelectionKey.OP_WRITE;
            }
            switch (engine.getHandshakeStatus()) {
                case NEED_TASK -> {
                    scheduleTasks();
                    if (working) return 0;
                    if (taskFailure != null) throw new SSLException("TLS delegated task failed", taskFailure);
                }
                case NEED_WRAP -> checkOpen(wrap(EMPTY.duplicate()));
                case NEED_UNWRAP, NEED_UNWRAP_AGAIN -> {
                    if (hasApplication()) throw new SSLException("Unexpected TLS application data during handshake");
                    if (!unwrap()) return SelectionKey.OP_READ;
                }
                case FINISHED, NOT_HANDSHAKING -> {
                    if (!verified) {
                        verifyIdentity();
                        verified = true;
                    }
                    if (outbound != null && outbound.hasRemaining()) {
                        checkOpen(wrap(outbound));
                    } else if (acceptApplication && !hasApplication()) {
                        if (!unwrap()) return SelectionKey.OP_READ;
                    } else {
                        return 0;
                    }
                }
            }
        }
        throw new SSLException("TLS progress limit exceeded");
    }

    private SSLEngineResult wrap(ByteBuffer source) throws SSLException {
        netOutput.clear();
        var result = engine.wrap(source, netOutput);
        while (result.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
            netOutput = grow(netOutput, engine.getSession().getPacketBufferSize());
            result = engine.wrap(source, netOutput);
        }
        netOutput.flip();
        return result;
    }

    private boolean unwrap() throws IOException {
        application.clear();
        netInput.flip();
        var result = engine.unwrap(netInput, application);
        while (result.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
            application = grow(application, engine.getSession().getApplicationBufferSize());
            result = engine.unwrap(netInput, application);
        }
        netInput.compact();
        application.flip();
        checkOpen(result);
        if (result.getStatus() != SSLEngineResult.Status.BUFFER_UNDERFLOW) return true;
        if (!netInput.hasRemaining()) netInput = grow(netInput, engine.getSession().getPacketBufferSize());
        int count = socket.read(netInput);
        if (count < 0) throw new EOFException("TLS connection ended");
        return count > 0;
    }

    private void scheduleTasks() throws SSLException {
        var batch = new ArrayList<Runnable>();
        Runnable task;
        while ((task = engine.getDelegatedTask()) != null) batch.add(task);
        if (batch.isEmpty()) throw new SSLException("TLS provider did not supply a required task");
        working = true;
        try {
            tasks.submit(() -> {
                try { batch.forEach(Runnable::run); }
                catch (RuntimeException e) { taskFailure = e; }
                finally { working = false; }
            });
        } catch (RuntimeException e) {
            working = false;
            throw new SSLException("TLS delegated task rejected", e);
        }
    }

    private void verifyIdentity() throws SSLPeerUnverifiedException {
        if (expectedPeer == null) return;
        var peer = engine.getSession().getPeerCertificates();
        try {
            if (peer.length != 0 && peer[0] instanceof X509Certificate leaf) {
                var names = leaf.getSubjectAlternativeNames();
                if (names != null && names.stream().anyMatch(name -> Integer.valueOf(2).equals(name.get(0))
                        && expectedPeer.equalsIgnoreCase(String.valueOf(name.get(1))))) return;
            }
        } catch (CertificateParsingException e) {
            throw new SSLPeerUnverifiedException("Invalid peer certificate subject alternatives");
        }
        throw new SSLPeerUnverifiedException("TLS certificate does not identify the configured replica");
    }

    private static void checkOpen(SSLEngineResult result) throws EOFException {
        if (result.getStatus() == SSLEngineResult.Status.CLOSED) throw new EOFException("TLS connection closed");
    }

    private static ByteBuffer allocate(int size) throws SSLException {
        if (size > MAX_BUFFER) throw new SSLException("TLS buffer exceeds its limit");
        return ByteBuffer.allocate(size);
    }

    private static ByteBuffer grow(ByteBuffer source, int requested) throws SSLException {
        if (source.capacity() >= MAX_BUFFER) throw new SSLException("TLS buffer exceeds its limit");
        int size = Math.max(Math.min(source.capacity() * 2, MAX_BUFFER), requested);
        return allocate(size).put(source.flip());
    }

    /** Send close_notify when it fits in an immediate socket write. */
    public void close() {
        if (working || !verified || netOutput.hasRemaining()) return;
        try {
            engine.closeOutbound();
            wrap(EMPTY.duplicate());
            socket.write(netOutput);
        } catch (IOException ignored) { /* Socket teardown must finish even after peer loss. */ }
    }
}

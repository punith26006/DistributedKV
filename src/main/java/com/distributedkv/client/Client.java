package com.distributedkv.client;

import com.distributedkv.protocol.Wire;
import com.distributedkv.transport.TlsChannel;
import com.distributedkv.transport.TlsConfig;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.time.Duration;

/** One ordered request at a time. Create one client per calling thread. */
public final class Client implements AutoCloseable {
    private final SocketChannel channel;
    private final Selector selector;
    private final SelectionKey key;
    private final long timeoutNanos;
    private final TlsChannel tls;

    public Client(InetSocketAddress address, Duration timeout) throws IOException {
        this(address, timeout, null, null);
    }

    public Client(InetSocketAddress address, Duration timeout, TlsConfig security, String expectedPeer) throws IOException {
        timeoutNanos = timeout.toNanos();
        if (timeoutNanos <= 0) throw new IllegalArgumentException("Timeout must be positive");
        selector = Selector.open();
        try {
            channel = SocketChannel.open();
        } catch (IOException | RuntimeException e) {
            selector.close();
            throw e;
        }
        try {
            channel.configureBlocking(false);
            channel.socket().setTcpNoDelay(true);
            key = channel.register(selector, 0);
            long deadline = System.nanoTime() + timeoutNanos;
            if (!channel.connect(address)) {
                while (!channel.finishConnect()) await(SelectionKey.OP_CONNECT, deadline);
            }
            tls = security == null ? null : new TlsChannel(channel,
                    security.clientEngine(address.getHostString(), address.getPort()), expectedPeer, Runnable::run);
            if (tls != null) {
                while (!tls.verified()) {
                    checkDeadline(deadline);
                    int interest = tls.advance(null, false);
                    checkDeadline(deadline);
                    if (interest != 0) await(interest, deadline);
                }
            }
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    public Wire.Response send(Wire.Request request) throws IOException {
        long deadline = System.nanoTime() + timeoutNanos;
        ByteBuffer output = Wire.encode(request);
        try {
            while (output.hasRemaining() || (tls != null && !tls.flushed())) {
                checkDeadline(deadline);
                if (tls == null) {
                    if (channel.write(output) == 0) await(SelectionKey.OP_WRITE, deadline);
                } else {
                    int interest = tls.advance(output, false);
                    if (interest != 0) await(interest, deadline);
                }
            }
            ByteBuffer length = ByteBuffer.allocate(4);
            read(length, deadline);
            int size = length.flip().getInt();
            if (!Wire.validFrameSize(size)) throw new IOException("Invalid response frame size");
            ByteBuffer body = ByteBuffer.allocate(size);
            read(body, deadline);
            return Wire.decodeResponse(body.flip());
        } catch (IOException e) {
            try { close(); } catch (IOException closing) { e.addSuppressed(closing); }
            throw e;
        }
    }

    private void read(ByteBuffer buffer, long deadline) throws IOException {
        while (buffer.hasRemaining()) {
            checkDeadline(deadline);
            if (tls != null) {
                int interest = tls.advance(null, true);
                tls.read(buffer);
                if (buffer.hasRemaining() && interest != 0) await(interest, deadline);
                continue;
            }
            int count = channel.read(buffer);
            if (count < 0) throw new EOFException("Connection closed");
            if (count == 0) await(SelectionKey.OP_READ, deadline);
        }
    }

    private void await(int operation, long deadline) throws IOException {
        key.interestOps(operation);
        selector.select(1 + checkDeadline(deadline) / 1_000_000);
        selector.selectedKeys().clear();
    }

    private static long checkDeadline(long deadline) throws SocketTimeoutException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new SocketTimeoutException("TCP deadline exceeded");
        return remaining;
    }

    @Override
    public void close() throws IOException {
        if (tls != null) tls.close();
        try { channel.close(); } finally { selector.close(); }
    }
}

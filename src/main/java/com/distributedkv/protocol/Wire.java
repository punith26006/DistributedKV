package com.distributedkv.protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;

public final class Wire {
    public static final int VERSION = 1;
    public static final int MAX_KEY = 512;
    public static final int MAX_VALUE = 256 * 1024;
    public static final int MAX_FRAME = MAX_KEY + MAX_VALUE + 512;
    public static final long MAX_TTL = 365L * 24 * 60 * 60 * 1000;
    public static final UUID NO_ID = new UUID(0, 0);
    private static final int REQUEST_HEADER = 34;
    private static final int RESPONSE_HEADER = 14;

    private Wire() {}

    public enum Op {
        PING(1), GET(2), SET(3), DELETE(4), STATUS(16), APPEND(17), COMMIT(18);

        final int code;

        Op(int code) { this.code = code; }

        public boolean peer() { return code >= 16; }
        public boolean mutation() { return this == SET || this == DELETE; }
    }

    public enum Code {
        OK(0), MISSING(1), BAD_REQUEST(2), NOT_LEADER(3), CAPACITY(4),
        UNAVAILABLE(5), UNKNOWN(6), CONFLICT(7), UNAUTHORIZED(8), STORAGE_ERROR(9);

        final int code;

        Code(int code) { this.code = code; }
    }

    public record Request(Op op, UUID id, long argument, byte[] key, byte[] value) {}

    public record Response(Code code, long index, byte[] value) {
        public static Response of(Code code) { return new Response(code, 0, new byte[0]); }
    }

    public static ByteBuffer encode(Request r) {
        int size = REQUEST_HEADER + r.key.length + r.value.length;
        checkSize(size);
        return ByteBuffer.allocate(4 + size).putInt(size).put((byte) VERSION).put((byte) r.op.code)
                .putLong(r.id.getMostSignificantBits()).putLong(r.id.getLeastSignificantBits())
                .putLong(r.argument).putInt(r.key.length).putInt(r.value.length)
                .put(r.key).put(r.value).flip();
    }

    public static ByteBuffer encode(Response r) {
        int size = RESPONSE_HEADER + r.value.length;
        checkSize(size);
        return ByteBuffer.allocate(4 + size).putInt(size).put((byte) VERSION)
                .put((byte) r.code.code).putLong(r.index).putInt(r.value.length).put(r.value).flip();
    }

    public static Request decodeRequest(ByteBuffer in) throws IOException {
        if (in.remaining() < REQUEST_HEADER || in.get() != VERSION) throw malformed();
        int opcode = Byte.toUnsignedInt(in.get());
        Op op = null;
        for (Op candidate : Op.values()) {
            if (candidate.code == opcode) op = candidate;
        }
        if (op == null) throw malformed();
        UUID id = new UUID(in.getLong(), in.getLong());
        long arg = in.getLong();
        int keys = in.getInt();
        int values = in.getInt();
        if (keys < 0 || keys > MAX_KEY || values < 0 || values > MAX_FRAME
                || in.remaining() != keys + values) throw malformed();
        byte[] key = new byte[keys];
        byte[] value = new byte[values];
        in.get(key).get(value);
        if (!op.peer()) validateClient(op, id, arg, keys, values);
        return new Request(op, id, arg, key, value);
    }

    private static void validateClient(Op op, UUID id, long arg, int keys, int values) throws IOException {
        if ((op == Op.PING ? keys != 0 : keys == 0) || (op.mutation() && id.equals(NO_ID))) {
            throw malformed();
        }
        if (op == Op.SET) {
            if (arg < 0 || arg > MAX_TTL || values > MAX_VALUE) throw malformed();
        } else if (arg != 0 || values != 0) {
            throw malformed();
        }
    }

    public static Response decodeResponse(ByteBuffer in) throws IOException {
        if (in.remaining() < RESPONSE_HEADER || in.get() != VERSION) throw malformed();
        int status = Byte.toUnsignedInt(in.get());
        Code code = null;
        for (Code candidate : Code.values()) {
            if (candidate.code == status) code = candidate;
        }
        long index = in.getLong();
        int size = in.getInt();
        if (code == null || size < 0 || size != in.remaining()) throw malformed();
        byte[] value = new byte[size];
        in.get(value);
        return new Response(code, index, value);
    }

    public static boolean validFrameSize(int size) { return size > 0 && size <= MAX_FRAME; }

    private static void checkSize(int size) {
        if (!validFrameSize(size)) throw new IllegalArgumentException("Invalid frame size");
    }

    private static IOException malformed() { return new IOException("Malformed protocol frame"); }
}

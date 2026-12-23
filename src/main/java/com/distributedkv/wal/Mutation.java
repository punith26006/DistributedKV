package com.distributedkv.wal;

import com.distributedkv.protocol.Wire;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;

public record Mutation(UUID id, Wire.Op op, long ttl, long expiresAt, byte[] key, byte[] value) {
    private static final int HEADER = 41;

    public static Mutation from(Wire.Request request, long now) {
        long expiry = request.argument() == 0 ? 0 : Math.addExact(now, request.argument());
        return new Mutation(request.id(), request.op(), request.argument(), expiry,
                request.key(), request.value());
    }

    public boolean matches(Wire.Request request) {
        return id.equals(request.id()) && op == request.op() && ttl == request.argument()
                && Arrays.equals(key, request.key()) && Arrays.equals(value, request.value());
    }

    public boolean identical(Mutation other) {
        return expiresAt == other.expiresAt
                && matches(new Wire.Request(other.op, other.id, other.ttl, other.key, other.value));
    }

    public byte[] encode() {
        return ByteBuffer.allocate(HEADER + key.length + value.length)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                .put((byte) (op == Wire.Op.SET ? 1 : 2)).putLong(ttl).putLong(expiresAt)
                .putInt(key.length).putInt(value.length).put(key).put(value).array();
    }

    public static Mutation decode(ByteBuffer data) throws IOException {
        if (data.remaining() < HEADER) throw invalid();
        UUID id = new UUID(data.getLong(), data.getLong());
        int operation = data.get();
        long ttl = data.getLong();
        long expiry = data.getLong();
        int keySize = data.getInt();
        int valueSize = data.getInt();
        if (id.equals(Wire.NO_ID) || (operation != 1 && operation != 2)
                || keySize <= 0 || keySize > Wire.MAX_KEY || valueSize < 0 || valueSize > Wire.MAX_VALUE
                || data.remaining() != keySize + valueSize || ttl < 0 || ttl > Wire.MAX_TTL
                || (ttl == 0 ? expiry != 0 : expiry <= 0)
                || (operation == 2 && (ttl != 0 || valueSize != 0))) throw invalid();
        byte[] key = new byte[keySize];
        byte[] value = new byte[valueSize];
        data.get(key).get(value);
        return new Mutation(id, operation == 1 ? Wire.Op.SET : Wire.Op.DELETE, ttl, expiry, key, value);
    }

    private static IOException invalid() { return new IOException("Invalid mutation payload"); }
}

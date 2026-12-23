package com.distributedkv.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class StoreTest {
    private static final byte[] A = {1};
    private static final byte[] B = {2};
    private static final byte[] C = {3};
    private static final byte[] VALUE = {0, -1};

    private static final class MutableClock extends Clock {
        long now = 100;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    }

    @Test void expirationBoundariesAndIndexedOverwrite() {
        MutableClock clock = new MutableClock();
        Store store = new Store(Store.Policy.LRU, 2, 1024, clock);
        for (int i = 0; i < 1000; i++) assertTrue(store.put(A, VALUE, 200 + i));
        assertEquals(1, store.stats().scheduled());
        clock.now = 1198;
        assertArrayEquals(VALUE, store.get(A));
        clock.now = 1199;
        assertNull(store.get(A));
        assertEquals(1, store.stats().expirations());
        store.put(A, VALUE, 1200);
        store.put(A, VALUE, 0);
        clock.now = 1200;
        assertEquals(0, store.expire(5));
        assertArrayEquals(VALUE, store.get(A));
        store.put(B, VALUE, 1201);
        store.delete(B);
        assertEquals(0, store.stats().scheduled());
    }

    @Test void lruUsesAccessOrderingAndUpdates() {
        Store store = new Store(Store.Policy.LRU, 2, 1024, Clock.systemUTC());
        store.put(A, VALUE, 0);
        store.put(B, VALUE, 0);
        store.put(A, C, 0);
        store.put(C, VALUE, 0);
        assertNull(store.get(B));
        assertArrayEquals(C, store.get(A));
        assertEquals(1, store.stats().evictions());
    }

    @Test void lfuUsesFrequencyThenRecency() {
        Store store = new Store(Store.Policy.LFU, 2, 1024, Clock.systemUTC());
        store.put(A, VALUE, 0);
        store.put(B, VALUE, 0);
        store.get(A);
        store.get(B);
        store.put(C, VALUE, 0);
        assertNull(store.get(A));
        store.put(A, VALUE, 0);
        assertNull(store.get(C));
        assertArrayEquals(VALUE, store.get(B));
        assertEquals(2, store.stats().evictions());
    }

    @Test void byteCapacityAndDurableNoEviction() {
        MutableClock clock = new MutableClock();
        Store store = new Store(Store.Policy.KEEP, 1, 131, clock);
        assertTrue(store.put(A, VALUE, 101));
        assertFalse(store.put(B, VALUE, 0));
        assertFalse(store.put(A, new byte[3], 0));
        clock.now = 101;
        String digest = store.stateHash();
        assertEquals(1, store.expire(5));
        assertNull(store.get(A));
        assertEquals(digest, store.stateHash());
        assertEquals(1, store.stats().entries());
        assertEquals(0, store.stats().evictions());
        store.delete(A);
        assertTrue(store.put(B, VALUE, 0));
    }

    @Test void defensiveCopiesAndConcurrentSameKeyUnderBothPolicies() throws Exception {
        for (Store.Policy policy : Store.Policy.values()) {
            Store store = new Store(policy, 32, 100_000, Clock.systemUTC());
            byte[] key = {1};
            byte[] value = {9, 9};
            store.put(key, value, 0);
            key[0] = 7;
            value[0] = 7;
            assertArrayEquals(new byte[]{9, 9}, store.get(A));
            try (var threads = Executors.newFixedThreadPool(8)) {
                var futures = new ArrayList<java.util.concurrent.Future<?>>();
                for (int i = 0; i < 8; i++) {
                    byte tag = (byte) i;
                    futures.add(threads.submit(() -> {
                        for (int n = 0; n < 1000; n++) {
                            assertTrue(store.put(A, new byte[]{tag, tag}, 0));
                            byte[] result = store.get(A);
                            assertEquals(result[0], result[1]);
                            result[0] = 99;
                        }
                    }));
                }
                for (var future : futures) future.get();
            }
            assertEquals(1, store.stats().entries());
        }
    }
}

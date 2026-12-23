package com.distributedkv.hashing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import org.junit.jupiter.api.Test;

class HashRingTest {
    @Test void emptyDeterminismAndMeasuredRemapping() {
        HashRing ring = new HashRing(256);
        assertTrue(ring.owner(bytes("x")).isEmpty());
        ring.add("a");
        ring.add("b");
        ring.add("c");
        var counts = new HashMap<String, Integer>();
        String[] before = new String[20_000];
        for (int i = 0; i < before.length; i++) {
            before[i] = ring.owner(bytes("key-" + i)).orElseThrow();
            counts.merge(before[i], 1, Integer::sum);
        }
        assertEquals(3, counts.size());
        counts.values().forEach(count -> assertTrue(count > 4500 && count < 9000));
        ring.add("d");
        int moved = 0;
        for (int i = 0; i < before.length; i++) {
            String after = ring.owner(bytes("key-" + i)).orElseThrow();
            if (!after.equals(before[i])) {
                assertEquals("d", after);
                moved++;
            }
        }
        assertTrue(moved > 3000 && moved < 7000);
        System.out.println("hash_ring_keys=20000 distribution=" + counts + " moved_to_added_node=" + moved);
        ring.remove("d");
        for (int i = 0; i < before.length; i++) {
            assertEquals(before[i], ring.owner(bytes("key-" + i)).orElseThrow());
        }
    }

    @Test void unsignedWraparoundAndCollisionRemoval() {
        HashRing ring = new HashRing(1, input -> switch (new String(input, StandardCharsets.UTF_8)) {
            case "0/a", "0/b" -> 5;
            case "0/c" -> 10;
            default -> -1;
        });
        ring.add("b");
        ring.add("a");
        ring.add("c");
        assertEquals("a", ring.owner(bytes("wrap")).orElseThrow());
        ring.remove("a");
        assertEquals("b", ring.owner(bytes("wrap")).orElseThrow());
        ring.remove("b");
        assertEquals("c", ring.owner(bytes("wrap")).orElseThrow());
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}

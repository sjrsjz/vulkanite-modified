package me.cortex.vulkanite.acceleration;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.Test;

import static org.junit.Assert.*;

public class DhCoverageTest {
    @Test public void collisionNegativeCoordinatesAndTeleport() {
        var columns = new LongOpenHashSet();
        int[] empty = DhCoverage.encode(columns);
        assertFalse(covered(empty, 0, 0));
        for (int x : new int[]{-1, 0, 16, 1_800_000}) {
            columns.add(Integer.toUnsignedLong(x) | (-12L << 32));
        }
        int[] table = DhCoverage.encode(columns);
        assertEquals(16, table.length);
        assertTrue(covered(table, -1, -12));
        assertTrue(covered(table, 0, -12));
        assertTrue(covered(table, 16, -12));
        assertTrue(covered(table, 1_800_000, -12));
        assertFalse(covered(table, 32, -12));
        assertFalse(covered(table, 16, 12));
        columns.remove(16L | (-12L << 32));
        assertFalse(covered(DhCoverage.encode(columns), 16, -12));
    }

    private static boolean covered(int[] data, int x, int z) {
        int mask = data.length / 2 - 1;
        int index = (x * 0x9e3779b1 ^ z * 0x85ebca77) & mask;
        for (int i = 0; i <= mask; i++) {
            if (data[2 * index] == Integer.MIN_VALUE) return false;
            if (data[2 * index] == x && data[2 * index + 1] == z) return true;
            index = (index + 1) & mask;
        }
        throw new AssertionError("Full coverage table");
    }
}

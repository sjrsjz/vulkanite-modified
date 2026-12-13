package me.cortex.vulkanite.acceleration;

import it.unimi.dsi.fastutil.longs.LongSet;

import java.util.Arrays;

/** Open addressing keeps storage bounded even across teleports. See distant_horizons.glsl. */
final class DhCoverage {
    private DhCoverage() {}

    static long column(int x, int z) {
        return Integer.toUnsignedLong(x) | ((long) z << 32);
    }

    static boolean covered(LongSet columns, int originX, int originZ, int width) {
        int size = width >> 4;
        if ((long) size * size > columns.size()) return false;
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                if (!columns.contains(column((originX >> 4) + x, (originZ >> 4) + z))) return false;
            }
        }
        return true;
    }

    static int[] encode(LongSet columns) {
        int capacity = Integer.highestOneBit(Math.max(1, columns.size() * 2 - 1)) << 1;
        int[] data = new int[capacity * 2];
        Arrays.fill(data, Integer.MIN_VALUE);
        for (var iter = columns.iterator(); iter.hasNext();) {
            long pos = iter.nextLong();
            int x = (int) pos;
            int z = (int) (pos >>> 32);
            int index = (x * 0x9e3779b1 ^ z * 0x85ebca77) & (capacity - 1);
            while (data[index * 2] != Integer.MIN_VALUE) index = (index + 1) & (capacity - 1);
            data[index * 2] = x;
            data[index * 2 + 1] = z;
        }
        return data;
    }
}

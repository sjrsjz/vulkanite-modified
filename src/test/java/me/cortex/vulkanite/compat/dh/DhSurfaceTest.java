package me.cortex.vulkanite.compat.dh;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static me.cortex.vulkanite.compat.dh.DhVertices.QUAD_BYTES;
import static org.junit.Assert.*;

public class DhSurfaceTest {
    private static byte[] terrain(int scale) {
        ByteBuffer buffer = ByteBuffer.allocate(64 * 64 * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int z = 0; z < 64; z++) {
            for (int x = 0; x < 64; x++) {
                for (int i = 0; i < 4; i++) {
                    buffer.putShort((short) ((x + (i >= 2 ? 1 : 0)) * scale));
                    buffer.putShort((short) (x < 32 ? 80 : 92));
                    buffer.putShort((short) ((z + (i == 1 || i == 2 ? 1 : 0)) * scale));
                    buffer.putShort((short) 15).putInt(0xff766554);
                    buffer.put((byte) 12).put((byte) 1).putShort((short) 43);
                    buffer.putInt(224 << 8).putInt(0);
                }
            }
        }
        return buffer.array();
    }

    @Test public void preservesAreaFractionalWaterHeightAndMaterialAcrossScales() {
        for (int detail : new int[]{0, 2, 5}) {
            int step = 1 << detail;
            byte[] data = terrain(step);
            byte[] result = DhSurface.simplify(data, detail);
            assertTrue(result.length < data.length / 4);
            var in = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
            int area = 0, risers = 0;
            for (int i = 0; i < result.length; i += QUAD_BYTES) {
                if (result[i + 13] == 1) {
                    assertEquals(12, result[i + 12]);
                    assertEquals(224, result[i + 17] & 255);
                    assertEquals(15, result[i + 6]);
                    assertEquals(0xff766554, in.getInt(i + 8));
                    assertEquals(0, in.getShort(i + 14));
                    area += (in.getChar(i + 48) - in.getChar(i)) * (in.getChar(i + 52) - in.getChar(i + 4));
                } else if (result[i + 13] == 4 && in.getChar(i) == 32 * step) {
                    risers++;
                }
            }
            assertEquals(64 * 64 * step * step, area);
            assertEquals(16, risers);
        }
    }

    @Test public void emptyAndIncompleteMeshesCannotGrowFictitiousGround() {
        byte[] empty = new byte[0];
        assertSame(empty, DhSurface.simplify(empty, 0));
        byte[] data = terrain(1);
        var partial = Arrays.copyOf(data, data.length - QUAD_BYTES);
        var surface = ByteBuffer.wrap(DhSurface.simplify(partial, 0)).order(ByteOrder.LITTLE_ENDIAN);
        int area = 0;
        for (int i = 0; i < surface.limit(); i += QUAD_BYTES) {
            if (surface.get(i + 13) != 1) continue;
            int endX = surface.getChar(i + 48), endZ = surface.getChar(i + 52);
            assertFalse(endX == 64 && endZ == 64);
            area += (endX - surface.getChar(i)) * (endZ - surface.getChar(i + 4));
        }
        assertEquals(64 * 64 - 1, area);
        for (int i = 0; i < data.length; i += QUAD_BYTES) data[i + 19] = 1;
        assertSame(data, DhSurface.simplify(data, 0));
    }
}

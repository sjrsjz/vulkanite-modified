package me.cortex.vulkanite.compat.dh;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.Assert.*;

public class DhVerticesTest {
    @Test public void copyDoesNotConsumeOrRetainPooledInput() {
        var opaque = ByteBuffer.allocateDirect(120).position(16).limit(112);
        var transparent = ByteBuffer.allocate(96);
        var cutout = ByteBuffer.allocate(96);
        opaque.put(16, (byte) 31);
        transparent.put(12, (byte) 12);
        cutout.put(19, (byte) 1);
        var data = DhVertices.copy(List.of(List.of(opaque), List.of(transparent), List.of(cutout)));
        opaque.put(16, (byte) 0);
        assertEquals(16, opaque.position());
        assertEquals(112, opaque.limit());
        assertEquals(288, data.length);
        assertEquals(31, data[0]);
        assertEquals(12, data[96 + 12]);
        assertEquals(1, data[192 + 19]);
        assertEquals(0, DhVertices.copy(List.of(List.of(ByteBuffer.allocate(95)))).length);
    }

    @Test public void registryResetInvalidatesEvenWhenTileIdsAreReused() {
        var capture = new DhCapture();
        var container = new Object();
        var buffer = ByteBuffer.allocate(96).putShort(14, (short) 1);
        capture.capture(container, 0, List.of(List.of(buffer)));
        assertNotNull(capture.get(container));
        long before = capture.generation();
        capture.clear();
        assertNotEquals(before, capture.generation());
        assertNull(capture.get(container));
        var replacement = new Object();
        capture.capture(replacement, 0, List.of(List.of(buffer)));
        assertNotNull(capture.get(replacement));
        assertNull(capture.get(container));
    }

    @Test public void decodesSignedModelOffsetsAndUnsignedTerrainWithoutFp16Rounding() {
        var input = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        input.putShort(0, (short) -1).putShort(2, (short) 90).putShort(4, (short) 1024);
        input.put(7, (byte) 0b110001).put(16, (byte) 128).put(17, (byte) 224).put(19, (byte) 1);
        input.putShort(24, (short) -1).put(24 + 18, (byte) 255);
        var output = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        DhVertices.positions(input.array(), output);
        assertEquals(-0.49f, output.getFloat(0), 1e-6f);
        assertEquals(90.875f, output.getFloat(4), 0f);
        assertEquals(1023.99f, output.getFloat(8), 0f);
        assertEquals(65535f, output.getFloat(12), 0f);
        assertEquals(255f / 256f, output.getFloat(20), 0f);
        var bounds = DhVertices.bounds(input.array());
        assertEquals(output.getFloat(0), bounds.minX(), 0f);
        assertEquals(output.getFloat(12), bounds.maxX(), 0f);
        assertEquals(output.getFloat(4), bounds.maxY(), 0f);
        assertEquals(output.getFloat(20), bounds.minZ(), 0f);
        assertEquals(output.getFloat(8), bounds.maxZ(), 0f);
    }
}

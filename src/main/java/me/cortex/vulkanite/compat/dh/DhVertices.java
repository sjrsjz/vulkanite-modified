package me.cortex.vulkanite.compat.dh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public final class DhVertices {
    public static final int STRIDE = 24;
    public static final int QUAD_BYTES = 4 * STRIDE;

    private DhVertices() {}

    public static byte[] copy(List<? extends List<ByteBuffer>> passes) {
        long size = 0;
        for (var pass : passes) {
            for (var buffer : pass) {
                if (buffer.remaining() % QUAD_BYTES != 0) return new byte[0];
                size += buffer.remaining();
            }
        }
        if (size > Integer.MAX_VALUE) return new byte[0];
        var vertices = new byte[(int) size];
        int offset = 0;
        for (var pass : passes) {
            for (var buffer : pass) {
                buffer.get(buffer.position(), vertices, offset, buffer.remaining());
                offset += buffer.remaining();
            }
        }
        return vertices;
    }

    public record Bounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {}

    // Compute once on the DH upload worker, while the original mesh is available.
    static Bounds bounds(byte[] vertices) {
        if (vertices.length == 0) return new Bounds(0, 0, 0, 0, 0, 0);
        var input = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
        float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (int i = 0; i < vertices.length; i += STRIDE) {
            float x = coordinate(input, i, 0), y = coordinate(input, i, 1), z = coordinate(input, i, 2);
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    // Match DH's model coordinates, water height and two-bit per-axis anti-z-fighting offsets.
    private static float coordinate(ByteBuffer input, int i, int axis) {
        short value = input.getShort(i + axis * 2);
        float position = (input.get(i + 19) & 1) != 0 ? value : Short.toUnsignedInt(value);
        int micro = input.get(i + 7) >> (2 * axis);
        float bias = (micro & 1) == 0 ? 0 : (micro & 2) == 0 ? 0.01f : -0.01f;
        return position + (input.get(i + 16 + axis) & 255) / 256f + bias;
    }

    public static void positions(byte[] vertices, ByteBuffer output) {
        var input = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < vertices.length; i += STRIDE) {
            for (int axis = 0; axis < 3; axis++) output.putFloat(coordinate(input, i, axis));
        }
    }
}

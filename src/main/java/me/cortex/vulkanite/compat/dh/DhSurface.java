package me.cortex.vulkanite.compat.dh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static me.cortex.vulkanite.compat.dh.DhVertices.QUAD_BYTES;
import static me.cortex.vulkanite.compat.dh.DhVertices.STRIDE;

/** A cheaper surface for a real DH upload. Built on DH's mesh worker, never on the render thread. */
final class DhSurface {
    private static final int WIDTH = 64; // Native cells in one DH render section.
    private static final int STEP = 4;
    private static final int GRID = WIDTH / STEP;
    private static final int FULL = 0xffff; // Occupancy of a 4 x 4 patch, row-major.
    private static final int ROW = 0xf;

    private DhSurface() {}

    static byte[] simplify(byte[] data, int detail) {
        if (data.length <= GRID * GRID * QUAD_BYTES || detail < 0 || detail > 9) return data;
        var in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int[] tops = new int[WIDTH * WIDTH];
        Arrays.fill(tops, -1);
        for (int i = 0; i < data.length; i += QUAD_BYTES) {
            // Only DH box tops describe a whole column. Ignore crossed plants and model UVs.
            if (data[i + 13] != 1 || (data[i + 19] & 1) != 0 || data[i + 11] == 0) continue;
            int x0 = in.getChar(i) >>> detail;
            int z0 = in.getChar(i + 4) >>> detail;
            int x1 = in.getChar(i + 2 * STRIDE) >>> detail;
            int z1 = in.getChar(i + 2 * STRIDE + 4) >>> detail;
            if (Math.max(x0, x1) > WIDTH || Math.max(z0, z1) > WIDTH) return data;
            int y = height(in, i);
            for (int z = Math.min(z0, z1); z < Math.max(z0, z1); z++) {
                for (int x = Math.min(x0, x1); x < Math.max(x0, x1); x++) {
                    int idx = z * WIDTH + x;
                    if (tops[idx] < 0 || height(in, tops[idx]) < y) tops[idx] = i;
                }
            }
        }

        // Pick the real surface closest to each patch's mean height. Do not extend terrain
        // across a hole in an incomplete section or across a void in an island dimension.
        int[] cells = new int[GRID * GRID];
        int[] masks = new int[cells.length];
        int maxFaces = 0;
        for (int z = 0; z < GRID; z++) {
            for (int x = 0; x < GRID; x++) {
                int base = STEP * (z * WIDTH + x);
                int sum = 0, count = 0, mask = 0;
                for (int v = 0; v < STEP; v++) {
                    for (int u = 0; u < STEP; u++) {
                        int face = tops[base + v * WIDTH + u];
                        if (face < 0) continue;
                        mask |= 1 << (v * STEP + u);
                        sum += height(in, face);
                        count++;
                    }
                }
                masks[z * GRID + x] = mask;
                // A partial patch has at most eight top runs and two runs along each edge.
                if (count != 0) maxFaces += mask == FULL ? 5 : 16;
                int best = -1, error = Integer.MAX_VALUE;
                if (count != 0) {
                    for (int v = 0; v < STEP; v++) {
                        for (int u = 0; u < STEP; u++) {
                            int face = tops[base + v * WIDTH + u];
                            if (face < 0) continue;
                            int delta = Math.abs(height(in, face) - sum / count);
                            if (delta < error) {
                                error = delta;
                                best = face;
                            }
                        }
                    }
                }
                cells[z * GRID + x] = best;
            }
        }

        if (maxFaces == 0) return data;
        var out = ByteBuffer.allocate(maxFaces * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int step = STEP << detail;
        for (int i = 0; i < cells.length; i++) {
            int face = cells[i];
            if (face < 0) continue;
            int x = i % GRID * step, z = i / GRID * step;
            int y = height(in, face);
            int mask = masks[i];
            int unit = 1 << detail;
            if (mask == FULL) {
                write(out, in, face, 1, x, z, x + step, z + step, y, y);
            } else {
                // Split the top into occupied runs so a single missing column doesn't force
                // an entire partially generated region back to its full-resolution mesh.
                for (int row = 0; row < STEP; row++) {
                    int bits = (mask >>> (row * STEP)) & ROW;
                    while (bits != 0) {
                        int start = Integer.numberOfTrailingZeros(bits);
                        int end = start + Integer.numberOfTrailingZeros(~(bits >>> start));
                        write(out, in, face, 1, x + start * unit, z + row * unit,
                                x + end * unit, z + (row + 1) * unit, y, y);
                        bits &= -1 << end;
                    }
                }
            }
            // Vertical risers between samples and short skirts where two LOD scales meet.
            int edge = Math.max(0, y - (step * 2 << 8));
            int north = i < GRID ? edge : height(in, cells[i - GRID]);
            int south = i >= cells.length - GRID ? edge : height(in, cells[i + GRID]);
            int west = i % GRID == 0 ? edge : height(in, cells[i - 1]);
            int east = i % GRID == GRID - 1 ? edge : height(in, cells[i + 1]);
            if (north < y) wall(out, in, face, 2, x, z, unit, north, y, mask & ROW);
            if (south < y) wall(out, in, face, 3, x, z + step, unit, south, y, mask >>> 12);
            if (west < y) wall(out, in, face, 4, x, z, unit, west, y, column(mask));
            if (east < y) wall(out, in, face, 5, x + step, z, unit, east, y, column(mask >>> 3));
        }
        // A sparse or non-height-field upload must still have a representation.
        if (out.position() == 0 || out.position() >= data.length) return data;
        return Arrays.copyOf(out.array(), out.position());
    }

    private static int column(int mask) {
        return (mask & 1) | ((mask >>> 3) & 2) | ((mask >>> 6) & 4) | ((mask >>> 9) & 8);
    }

    private static void wall(ByteBuffer out, ByteBuffer in, int face, int normal,
                             int x, int z, int unit, int low, int high, int bits) {
        while (bits != 0) {
            int start = Integer.numberOfTrailingZeros(bits);
            int end = start + Integer.numberOfTrailingZeros(~(bits >>> start));
            if (normal < 4) write(out, in, face, normal, x + start * unit, z, x + end * unit, z, low, high);
            else write(out, in, face, normal, x, z + start * unit, x, z + end * unit, low, high);
            bits &= -1 << end;
        }
    }

    private static int height(ByteBuffer in, int face) {
        if (face < 0) return Integer.MAX_VALUE;
        return (in.getChar(face + 2) << 8) | (in.get(face + 17) & 255);
    }

    private static void write(ByteBuffer out, ByteBuffer in, int face, int normal,
                              int x0, int z0, int x1, int z1, int bottom, int top) {
        for (int i = 0; i < 4; i++) {
            int x = i < 2 ? x0 : x1;
            int z = normal == 1 ? (i == 1 || i == 2 ? z1 : z0) : (i < 2 ? z0 : z1);
            int y = i == 1 || i == 2 ? top : bottom;
            // Use the baked average color, light and DH material. A coarse patch has no
            // single corresponding tile and must not punch alpha-tested gaps into the ground.
            out.putShort((short) x).putShort((short) (y >>> 8)).putShort((short) z);
            out.put(in.get(face + 6)).put((byte) 0).putInt(in.getInt(face + 8));
            out.put(in.get(face + 12)).put((byte) normal).putShort((short) 0);
            out.putInt(((y & 255) << 8) | (4 << 24)).putInt(0); // Flag bit 2 identifies a reduced surface.
        }
    }
}

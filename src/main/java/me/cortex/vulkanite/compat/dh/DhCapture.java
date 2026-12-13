package me.cortex.vulkanite.compat.dh;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.WeakHashMap;

/** Per-pipeline copies of pooled DH data. Keys have the lifetime of the corresponding DH upload. */
public final class DhCapture {
    public record Mesh(byte[] full, byte[] surface, DhVertices.Bounds bounds) {
        public Mesh(byte[] full, byte[] surface) {
            this(full, surface, DhVertices.bounds(full));
        }
    }

    private final WeakHashMap<Object, Mesh> meshes = new WeakHashMap<>();
    private volatile long generation;

    public long generation() { return generation; }

    public void capture(Object container, int detail, List<? extends List<ByteBuffer>> passes) {
        long start = generation;
        byte[] copy = DhVertices.copy(passes);
        var mesh = new Mesh(copy, DhSurface.simplify(copy, detail));
        synchronized (this) {
            if (start == generation) meshes.put(container, mesh);
        }
    }

    public synchronized Mesh get(Object container) {
        return meshes.get(container);
    }

    public synchronized void clear() {
        // DH reuses tile numbers after a registry clear. Invalidate the geometry at the same time.
        generation++;
        meshes.clear();
    }
}

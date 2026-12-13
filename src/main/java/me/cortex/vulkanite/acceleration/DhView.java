package me.cortex.vulkanite.acceleration;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.cortex.vulkanite.compat.dh.DhVertices;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

/** Per-position history. No DH buffers or GPU allocations survive here. */
final class DhView {
    private static final long EDGE_GRACE_NS = 500_000_000L;
    private final Long2ObjectOpenHashMap<Section> sections = new Long2ObjectOpenHashMap<>();
    private final Matrix4f clip = new Matrix4f();
    private final Vector4f[] sides = {new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f()};
    private double x, y, z, anchorX, anchorY, anchorZ;
    private long frame, now;
    private boolean changed;

    static final class Section {
        private long sampled, lastSeen, lastSeenNanos;
        private boolean pinned, detailed;
        private double distanceSquared;

        boolean pinned() { return pinned; }
        long lastSeen() { return lastSeen; }
        double priorityDistance() { return detailed ? distanceSquared * 0.81 : distanceSquared; }
    }

    void begin(Matrix4fc projection, Matrix4fc rotation, double x, double y, double z, long now) {
        frame++;
        this.now = now;
        this.x = x;
        this.y = y;
        this.z = z;
        double dx = x - anchorX, dy = y - anchorY, dz = z - anchorZ;
        changed = dx * dx + dy * dy + dz * dz >= 16;
        // Only side planes. Vanilla's far clip is much nearer than DH's ray range.
        clip.set(projection).mul(rotation);
        for (int i = 0; i < sides.length; i++) clip.frustumPlane(Matrix4fc.PLANE_NX + i, sides[i]);
    }

    Section sample(long pos, int originX, int originY, int originZ, DhVertices.Bounds bounds) {
        var section = sections.computeIfAbsent(pos, ignored -> new Section());
        if (section.sampled == frame) return section;
        section.sampled = frame;
        // Subtract in double precision before applying the camera-relative projection.
        double minX = originX - x + bounds.minX(), maxX = originX - x + bounds.maxX();
        double minY = originY - y + bounds.minY(), maxY = originY - y + bounds.maxY();
        double minZ = originZ - z + bounds.minZ(), maxZ = originZ - z + bounds.maxZ();
        double dx = Math.max(0, Math.max(minX, -maxX));
        double dy = Math.max(0, Math.max(minY, -maxY));
        double dz = Math.max(0, Math.max(minZ, -maxZ));
        section.distanceSquared = dx * dx + dy * dy + dz * dz;

        double margin = Double.POSITIVE_INFINITY;
        for (var p : sides) {
            double distance = p.x * (p.x < 0 ? minX : maxX) + p.y * (p.y < 0 ? minY : maxY)
                    + p.z * (p.z < 0 ? minZ : maxZ) + p.w;
            margin = Math.min(margin, distance);
        }
        boolean visible = margin >= 0;
        if (visible) {
            section.lastSeen = frame;
            section.lastSeenNanos = now;
        }
        // Hold a detailed mesh across edge jitter, but a deliberate turn frees it immediately.
        boolean pinned = visible || (section.detailed && section.lastSeen != 0
                && now - section.lastSeenNanos < EDGE_GRACE_NS
                && margin * margin <= 4 + section.distanceSquared * 0.0016);
        changed |= pinned != section.pinned;
        section.pinned = pinned;
        return section;
    }

    boolean changed() { return changed; }

    void planned() {
        anchorX = x;
        anchorY = y;
        anchorZ = z;
        sections.values().removeIf(section -> section.sampled != frame);
    }

    void uploaded(long pos, boolean detailed) {
        sections.get(pos).detailed = detailed;
    }

    void clear() {
        sections.clear();
    }
}

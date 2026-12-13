package me.cortex.vulkanite.acceleration;

import me.cortex.vulkanite.compat.dh.DhCapture;
import me.cortex.vulkanite.compat.dh.DhVertices;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** All live sections get a surface. Only the extra cost of upgrading competes for the remaining budget. */
final class DhLodPlan {
    record Candidate<T>(T key, long pos, DhCapture.Mesh mesh, DhView.Section view, int residentBytes,
                        boolean replacement, boolean covered) {
        long priority() {
            if (covered) return Long.MIN_VALUE;
            return view.pinned() ? Long.MAX_VALUE : view.lastSeen();
        }
    }

    record Upload<T>(T key, byte[] vertices, boolean urgent, boolean detailed) {}
    record Plan<T>(List<Upload<T>> uploads, int detailed, long quads, long originalQuads) {}

    static <T> Plan<T> schedule(List<Candidate<T>> candidates, int budget) {
        // Visible first. Outside the view, spend spare capacity on the most recently seen sections.
        candidates.sort(Comparator.<Candidate<T>>comparingLong(Candidate::priority).reversed()
                .thenComparingDouble(c -> c.view.priorityDistance()).thenComparingLong(Candidate::pos));
        long target = (long) budget * DhVertices.QUAD_BYTES;
        long bytes = 0, original = 0;
        for (var c : candidates) {
            bytes += c.mesh.surface().length;
            original += c.mesh.full().length;
        }
        int detailed = 0;
        var urgent = new ArrayList<Upload<T>>();
        var missing = new ArrayList<Upload<T>>();
        var reduce = new ArrayList<Upload<T>>();
        var refine = new ArrayList<Upload<T>>();
        for (var c : candidates) {
            var mesh = c.mesh;
            int extra = mesh.full().length - mesh.surface().length;
            boolean full = extra == 0 || (!c.covered && bytes + extra <= target);
            if (full) {
                bytes += extra;
                detailed++;
            }
            if (c.residentBytes == 0) {
                // Never flash a simplified mesh while a visible full-resolution replacement waits.
                boolean direct = full && c.view.pinned();
                (c.replacement ? urgent : missing).add(new Upload<>(c.key,
                        direct ? mesh.full() : mesh.surface(), c.replacement, direct && extra > 0));
                if (direct) continue;
            }
            if (full && extra > 0 && c.residentBytes != mesh.full().length) {
                refine.add(new Upload<>(c.key, mesh.full(), false, true));
            } else if (!full && c.residentBytes > mesh.surface().length) {
                reduce.add(new Upload<>(c.key, mesh.surface(), false, false));
            }
        }
        urgent.addAll(missing);
        urgent.addAll(reduce.reversed());
        urgent.addAll(refine);
        return new Plan<>(urgent, detailed, bytes / DhVertices.QUAD_BYTES, original / DhVertices.QUAD_BYTES);
    }

    private DhLodPlan() {}
}

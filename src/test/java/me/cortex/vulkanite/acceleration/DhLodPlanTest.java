package me.cortex.vulkanite.acceleration;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.cortex.vulkanite.compat.dh.DhCapture;
import me.cortex.vulkanite.compat.dh.DhVertices;
import org.joml.Matrix4f;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class DhLodPlanTest {
    private static final DhCapture.Mesh MESH = new DhCapture.Mesh(
            new byte[100 * DhVertices.QUAD_BYTES], new byte[10 * DhVertices.QUAD_BYTES]);

    private final DhView view = new DhView();
    private final Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 96);

    public DhLodPlanTest() {
        look(0, 0);
    }

    private void look(int yaw, long millis) {
        view.begin(projection, new Matrix4f().rotationY((float) Math.toRadians(yaw)), 0, 0, 0, millis * 1_000_000L);
    }

    private DhLodPlan.Candidate<Integer> candidate(int id, int resident, boolean swapping, boolean hidden) {
        return candidate(id, 0, id, resident, swapping, hidden);
    }

    private DhLodPlan.Candidate<Integer> candidate(int id, int x, int z, int resident, boolean swapping, boolean hidden) {
        var visibility = view.sample(id, x, 0, z, MESH.bounds());
        if (resident > 0) view.uploaded(id, resident == 100);
        return new DhLodPlan.Candidate<>(id, id, MESH, visibility,
                resident * DhVertices.QUAD_BYTES, swapping, hidden);
    }

    @Test public void coveragePrecedesDetailAndTheBudgetCannotCutOffTheHorizon() {
        var input = new ArrayList<DhLodPlan.Candidate<Integer>>();
        for (int i = 0; i < 30_000; i++) input.add(candidate(i, 0, false, false));
        var plan = DhLodPlan.schedule(input, 2_000_000);
        assertEquals(3_000_000L, plan.originalQuads());
        assertTrue(plan.quads() <= 2_000_000);
        assertTrue(plan.detailed() > 0);
        assertEquals(30_000, plan.uploads().subList(0, 30_000).stream()
                .map(DhLodPlan.Upload::key).collect(Collectors.toSet()).size());
        assertSame(MESH.surface(), plan.uploads().get(29_999).vertices());
        assertSame(MESH.full(), plan.uploads().get(30_000).vertices());
        var tiny = DhLodPlan.schedule(input, 1);
        assertEquals(30_000, tiny.uploads().size());
        assertEquals(0, tiny.detailed());
    }

    @Test public void replacementsBeatNewMeshesAndRefinements() {
        var input = new ArrayList<>(List.of(candidate(1, 0, false, false),
                candidate(2, 10, false, false), candidate(3, 0, true, false)));
        var plan = DhLodPlan.schedule(input, 300);
        assertTrue(plan.uploads().getFirst().urgent());
        assertEquals(3, plan.uploads().getFirst().key().intValue());
        assertFalse(plan.uploads().get(1).urgent());
        assertEquals(1, plan.uploads().get(1).key().intValue());
        assertEquals(3, plan.detailed());
    }

    @Test public void fullyCoveredSectionsKeepASurfaceButYieldDetailBudget() {
        var input = new ArrayList<>(List.of(candidate(1, 100, false, true),
                candidate(2, 10, false, false), candidate(3, 10, false, false)));
        var plan = DhLodPlan.schedule(input, 120);
        assertEquals(1, plan.detailed());
        assertSame(MESH.surface(), plan.uploads().get(0).vertices());
        assertEquals(2, plan.uploads().get(1).key().intValue());
        assertSame(MESH.full(), plan.uploads().get(1).vertices());

        var columns = new LongOpenHashSet();
        for (int x = -4; x < 0; x++) for (int z = 0; z < 4; z++) columns.add(DhCoverage.column(x, z));
        assertTrue(DhCoverage.covered(columns, -64, 0, 64));
        columns.remove(DhCoverage.column(-2, 1));
        assertFalse(DhCoverage.covered(columns, -64, 0, 64));
    }

    @Test public void turningInPlaceReplacesOffscreenDetailBeforeVisibleDetail() {
        var front = candidate(1, 0, -1000, 100, false, false);
        var back = candidate(2, 0, 20, 10, false, false);
        assertTrue(DhLodPlan.schedule(new ArrayList<>(List.of(front, back)), 110).uploads().isEmpty());
        view.planned();
        look(180, 10);
        var input = new ArrayList<>(List.of(candidate(1, 0, -1000, 100, false, false),
                candidate(2, 0, 20, 10, false, false)));
        assertTrue(view.changed());
        var plan = DhLodPlan.schedule(input, 110);
        assertEquals(2, plan.uploads().size());
        assertEquals(1, plan.uploads().getFirst().key().intValue());
        assertSame(MESH.surface(), plan.uploads().getFirst().vertices());
        assertEquals(2, plan.uploads().getLast().key().intValue());
        assertSame(MESH.full(), plan.uploads().getLast().vertices());
    }

    @Test public void leastRecentlyVisibleIsFirstToLoseDetailEvenWhenCloser() {
        candidate(1, 0, -10, 100, false, false);
        look(90, 10);
        candidate(2, 200, 0, 100, false, false);
        look(180, 20);
        var input = new ArrayList<>(List.of(candidate(1, 0, -10, 100, false, false),
                candidate(2, 200, 0, 100, false, false), candidate(3, 0, 1000, 10, false, false)));
        var plan = DhLodPlan.schedule(input, 210);
        assertEquals(2, plan.detailed());
        assertEquals(2, plan.uploads().size());
        assertEquals(1, plan.uploads().getFirst().key().intValue());
        assertEquals(3, plan.uploads().getLast().key().intValue());
        var tighter = DhLodPlan.schedule(input, 120);
        assertEquals(List.of(1, 2, 3), tighter.uploads().stream().map(DhLodPlan.Upload::key).toList());
    }

    @Test public void visibleReplacementKeepsDetailWithoutAnInterveningSurface() {
        candidate(1, 0, -101, 100, false, false);
        view.planned();
        look(0, 1);
        var input = new ArrayList<>(List.of(candidate(1, 0, -101, 0, true, false),
                candidate(2, 0, -100, 10, false, false)));
        var jobs = DhLodPlan.schedule(input, 110).uploads();
        assertEquals(1, jobs.size());
        assertEquals(1, jobs.getFirst().key().intValue());
        assertTrue(jobs.getFirst().urgent());
        assertSame(MESH.full(), jobs.getFirst().vertices());
    }

    @Test public void visibleNearMeshesWinWhenTheEntireViewDoesNotFit() {
        var input = new ArrayList<>(List.of(candidate(1, 0, -1000, 100, false, false),
                candidate(2, 0, -100, 10, false, false), candidate(3, 0, -10, 100, false, true)));
        var plan = DhLodPlan.schedule(input, 120);
        assertEquals(1, plan.detailed());
        assertEquals(120, plan.quads());
        assertEquals(List.of(3, 1, 2), plan.uploads().stream().map(DhLodPlan.Upload::key).toList());
        assertTrue(plan.uploads().getLast().detailed());
    }

    @Test public void repeatedEdgeCrossingsDoNotReuploadTheNearMesh() {
        // Space for only one full mesh. Force a fresh plan each frame as if DH were streaming
        // new buffers, even when this amount of camera jitter would normally reuse the queue.
        var rotation = new Matrix4f();
        int resident = 0;
        for (int frame = 0; frame < 600; frame++) {
            view.begin(projection, rotation, (frame & 1) == 0 ? 1 : -1, 0, 0, frame * 16_000_000L);
            var input = new ArrayList<>(List.of(candidate(1, 100, -100, resident, false, false),
                    candidate(2, 0, -200, 10, false, false), candidate(3, 0, 10, 10, false, false)));
            view.planned();
            var jobs = DhLodPlan.schedule(input, 120).uploads();
            if (frame == 0) {
                assertEquals(1, jobs.size());
                assertEquals(1, jobs.getFirst().key().intValue());
                assertSame(MESH.full(), jobs.getFirst().vertices());
                view.uploaded(1, jobs.getFirst().detailed());
                resident = 100;
            } else {
                assertTrue("Unexpected detail change at frame " + frame, jobs.isEmpty());
            }
        }

        // Staying outside the view should still hand the slot to the visible alternative.
        view.begin(projection, rotation, -1, 0, 0, 10_200_000_000L);
        var input = new ArrayList<>(List.of(candidate(1, 100, -100, resident, false, false),
                candidate(2, 0, -200, 10, false, false), candidate(3, 0, 10, 10, false, false)));
        var jobs = DhLodPlan.schedule(input, 120).uploads();
        assertEquals(List.of(1, 2), jobs.stream().map(DhLodPlan.Upload::key).toList());
        assertSame(MESH.surface(), jobs.getFirst().vertices());
        assertSame(MESH.full(), jobs.getLast().vertices());
    }

    @Test public void slightPlayerMovementDoesNotChurnTheDetailBoundary() {
        var input = new ArrayList<>(List.of(candidate(100, 10, false, false),
                candidate(101, 100, false, false)));
        assertTrue(DhLodPlan.schedule(input, 110).uploads().isEmpty());
    }
}

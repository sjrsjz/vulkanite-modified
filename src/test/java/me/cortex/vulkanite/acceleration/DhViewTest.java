package me.cortex.vulkanite.acceleration;

import me.cortex.vulkanite.compat.dh.DhVertices;
import org.joml.Matrix4f;
import org.junit.Test;

import static org.junit.Assert.*;

public class DhViewTest {
    private static final DhVertices.Bounds BOX = new DhVertices.Bounds(0, 0, 0, 16, 16, 16);
    private final DhView view = new DhView();
    private final Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 96, true);

    @Test public void onlySidePlanesClipIncludingAtLargeWorldCoordinates() {
        view.begin(projection, new Matrix4f(), 29_000_000.5, -32, -20_000_000.25, 0);
        var distant = view.sample(1, 29_000_000, -32, -20_004_096, BOX);
        assertTrue(distant.pinned());
        assertEquals(4079.75 * 4079.75, distant.priorityDistance(), 0.001);
        assertFalse(view.sample(2, 29_000_000, -32, -19_999_900, BOX).pinned());
        assertFalse(view.sample(3, 29_000_000, 80, -20_000_100, BOX).pinned());
        assertTrue(view.sample(4, 29_000_099, -32, -20_000_100, BOX).pinned());
        assertFalse(view.sample(5, 29_000_101, -32, -20_000_100, BOX).pinned());
    }

    @Test public void changingFovAndPitchChangesVisibilityWithoutTranslation() {
        view.begin(projection, new Matrix4f(), 0, 0, 0, 0);
        assertTrue(view.sample(1, 80, 0, -100, BOX).pinned());
        view.planned();
        var zoom = new Matrix4f().perspective((float) Math.toRadians(30), 1, 0.05f, 96);
        view.begin(zoom, new Matrix4f(), 0, 0, 0, 1);
        assertFalse(view.sample(1, 80, 0, -100, BOX).pinned());
        assertTrue(view.changed());
        assertFalse(view.sample(2, 0, -100, 0, BOX).pinned());
        view.planned();
        view.begin(zoom, new Matrix4f().rotationX((float) Math.PI / 2), 0, 0, 0, 2);
        assertTrue(view.sample(2, 0, -100, 0, BOX).pinned());
        assertTrue(view.changed());
    }

    @Test public void guardBandDoesNotRefreshRecencyOrRequireMovementToExpire() {
        view.begin(projection, new Matrix4f(), 0, 0, 0, 0);
        var resident = view.sample(1, 99, 0, -100, BOX);
        view.uploaded(1, true);
        long seen = resident.lastSeen();
        view.planned();
        for (int i = 1; i < 500; i++) {
            view.begin(projection, new Matrix4f(), -2, 0, 0, i * 1_000_000L);
            assertTrue(view.sample(1, 99, 0, -100, BOX).pinned());
            assertFalse(view.changed());
            assertEquals(seen, resident.lastSeen());
        }
        view.begin(projection, new Matrix4f(), -2, 0, 0, 500_000_000L);
        assertFalse(view.sample(1, 99, 0, -100, BOX).pinned());
        assertTrue(view.changed());
    }

    @Test public void leavingTheActiveSetOrClearingTheWorldDropsHistory() {
        view.begin(projection, new Matrix4f(), 0, 0, 0, 0);
        view.sample(1, 0, 0, -100, BOX);
        view.uploaded(1, true);
        view.sample(2, 0, 0, -200, BOX);
        view.planned();
        view.begin(projection, new Matrix4f(), 0, 0, 0, 1);
        view.sample(2, 0, 0, -200, BOX);
        view.planned();
        view.begin(projection, new Matrix4f().rotationY((float) Math.PI), 0, 0, 0, 2);
        assertEquals(0, view.sample(1, 0, 0, -100, BOX).lastSeen());
        assertTrue(view.sample(2, 0, 0, -200, BOX).lastSeen() > 0);
        view.clear();
        view.begin(projection, new Matrix4f().rotationY((float) Math.PI), 0, 0, 0, 3);
        assertEquals(0, view.sample(2, 0, 0, -200, BOX).lastSeen());
    }
}

package me.cortex.vulkanite.acceleration;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftClientWrapper;
import me.cortex.vulkanite.compat.dh.DhCapture;
import me.cortex.vulkanite.compat.dh.DhTileSource;
import me.cortex.vulkanite.compat.dh.DhVertices;
import me.cortex.vulkanite.lib.base.VContext;
import me.cortex.vulkanite.lib.cmd.VCmdBuff;
import me.cortex.vulkanite.lib.descriptors.DescriptorUpdateBuilder;
import me.cortex.vulkanite.lib.memory.VBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.util.NativeBuffer;
import net.irisshaders.iris.compat.dh.DHCompat;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;
import static org.lwjgl.vulkan.VK10.*;

/** Loaded only for an opted-in pipeline with the matching DH implementation installed. */
public final class DhScene {
    public static final int COVERAGE = 11;
    public static final int TILES = 12;
    private static final int BUILDS_PER_FRAME = 16;
    private static final int QUADS_PER_FRAME = 65536;
    private static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger("Vulkanite/DH");
    private final int detailBudget;
    private LongOpenHashSet columns;
    private boolean reportedPressure;
    private int surfaceCount;
    private long originalQuads, plannedQuads;
    private boolean descriptorWarning;

    final DhCapture capture = new DhCapture();
    private final VContext context;
    private final ArrayList<LodRenderSection> sections = new ArrayList<>();
    private final ArrayList<LodBufferContainer> snapshot = new ArrayList<>();
    private final Set<LodBufferContainer> previous = Collections.newSetFromMap(new IdentityHashMap<>());
    private long lastGeneration = -1;
    private final DhView view = new DhView();
    private int cursor;
    private final ArrayList<DhLodPlan.Candidate<LodBufferContainer>> candidates = new ArrayList<>();
    private List<DhLodPlan.Upload<LodBufferContainer>> uploads = List.of();
    private final Set<LodBufferContainer> active = Collections.newSetFromMap(new IdentityHashMap<>());
    private VBuffer coverage;
    private VBuffer tiles;
    private int tileCount;
    private byte[] lastTile;
    private boolean requestedReload;

    public DhScene(VContext context) {
        this.context = context;
        // About 1/16 of the largest local heap for DH detail (96 attribute bytes plus
        // conservative space for the BLAS and allocator overhead). Coverage takes precedence.
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(context.device.getPhysicalDevice(), memory);
            long local = 0;
            for (int i = 0; i < memory.memoryHeapCount(); i++) {
                var heap = memory.memoryHeaps(i);
                if ((heap.flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) local = Math.max(local, heap.size());
            }
            int automatic = (int) Math.clamp(local / 16 / 256, 256_000L, 8_000_000L);
            detailBudget = Math.clamp(Integer.getInteger("vulkanite.dhDetailQuads", automatic), 0, 8_000_000);
        }
    }

    void record(VCmdBuff command, AccelerationBlasBuilder builder, AccelerationTLASManager tlas,
                Set<RenderSection> pending, Camera camera) {
        boolean changed = false;
        if (coverage == null || tlas.coverageDirty()) {
            var next = tlas.coverage(pending);
            if (columns == null || !next.equals(columns)) {
                columns = next;
                int[] data = DhCoverage.encode(next);
                coverage = replace(command, coverage, data.length * Integer.BYTES, out -> out.asIntBuffer().put(data));
                changed = true;
            }
        }
        select(tlas, changed, camera);
        int built = 0;
        int quads = 0;
        while (cursor < uploads.size()) {
            var job = uploads.get(cursor);
            if (!job.urgent() && (built >= BUILDS_PER_FRAME || quads >= QUADS_PER_FRAME)) break;
            if (!tlas.hasLodCapacity()) {
                if (!descriptorWarning) LOGGER.warn("Geometry descriptors full, {} DH builds pending", uploads.size() - cursor);
                descriptorWarning = true;
                break;
            }
            descriptorWarning = false;
            var origin = job.key().minCornerBlockPos;
            var mesh = build(command, builder, job.vertices());
            tlas.addLod(job.key(), mesh, origin.x, origin.y, origin.z);
            view.uploaded(job.key().pos, job.detailed());
            built++;
            cursor++;
            quads += job.vertices().length / DhVertices.QUAD_BYTES;
        }
        syncTiles(command);
    }

    private void select(AccelerationTLASManager tlas, boolean coverageChanged, Camera camera) {
        long generation = capture.generation();
        if (lastGeneration != generation) view.clear();
        var state = CapturedRenderingState.INSTANCE;
        var eye = camera.position();
        view.begin(state.getGbufferProjection(), state.getGbufferModelView(), eye.x, eye.y, eye.z, System.nanoTime());
        snapshot.clear();
        snapshotEnabled();
        if (!coverageChanged && lastGeneration == generation && previous.size() == snapshot.size()
                && previous.containsAll(snapshot)) {
            // Refresh recency on every frame, but keep the upload queue intact for stable views.
            for (var candidate : candidates) {
                var origin = candidate.key().minCornerBlockPos;
                view.sample(candidate.pos(), origin.x, origin.y, origin.z, candidate.mesh().bounds());
            }
            if (!view.changed()) return;
        }
        lastGeneration = generation;
        previous.clear();
        previous.addAll(snapshot);
        candidates.clear();
        cursor = 0;
        var replaced = new LongOpenHashSet();
        var merging = new LongOpenHashSet();
        for (var old : active) {
            if (previous.contains(old) || tlas.lodBytes(old) == 0) continue;
            replaced.add(old.pos);
            merging.add(DhSectionPos.getParentPos(old.pos));
        }
        active.clear();
        for (var container : snapshot) {
            var mesh = capture.get(container);
            if (mesh == null) {
                // A shader reload may enable RT after DH has already recycled the CPU vertices.
                if (!requestedReload && DhApi.Delayed.renderProxy != null) {
                    requestedReload = true;
                    DhApi.Delayed.renderProxy.reloadRenderDataCache();
                    candidates.clear();
                    active.clear();
                    view.clear();
                    break;
                }
            } else if (mesh.full().length != 0 && active.add(container)) {
                var origin = container.minCornerBlockPos;
                boolean covered = DhCoverage.covered(columns, origin.x, origin.z, 64 << container.getDetailLevel());
                boolean replacement = replaced.contains(container.pos) || merging.contains(container.pos)
                        || replaced.contains(DhSectionPos.getParentPos(container.pos));
                var visibility = view.sample(container.pos, origin.x, origin.y, origin.z, mesh.bounds());
                candidates.add(new DhLodPlan.Candidate<>(container, container.pos, mesh, visibility,
                        tlas.lodBytes(container), replacement, covered));
            }
        }
        view.planned();
        var plan = DhLodPlan.schedule(candidates, detailBudget);
        uploads = plan.uploads();
        surfaceCount = candidates.size() - plan.detailed();
        originalQuads = plan.originalQuads();
        plannedQuads = plan.quads();
        if (!reportedPressure && plan.originalQuads() > detailBudget) {
            reportedPressure = true;
            LOGGER.info("DH detail budget {} quads, {} original quads, {} planned across all {} sections ({} detailed)",
                    detailBudget, plan.originalQuads(), plan.quads(), candidates.size(), plan.detailed());
        }
        // Never retain an unloaded buffer. Replacements run before the regular build quota.
        tlas.retainLods(active);
    }

    private void snapshotEnabled() {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || !DHCompat.hasRenderingEnabled()) return;
        var world = SharedApi.tryGetDhClientWorld();
        if (world == null) return;
        var wrapper = SingletonInjector.INSTANCE.get(IMinecraftClientWrapper.class).getWrappedClientLevel();
        if (wrapper == null || wrapper.getWrappedMcObject() != mc.level) return;
        var level = world.getClientLevel(wrapper);
        var handler = level == null ? null : level.getRenderBufferHandler();
        if (handler == null) return;
        // Keep off-camera geometry for shadows and secondary rays. DH owns parent/child selection.
        handler.lodQuadTree.populateListWithEnabledRenderSections(sections);
        for (var section : sections) {
            var container = section.renderBufferContainer;
            if (section.getRenderingEnabled() && container != null && container.buffersUploaded) snapshot.add(container);
        }
        sections.clear();
    }

    private static AccelerationBlasBuilder.Mesh build(VCmdBuff command, AccelerationBlasBuilder builder, byte[] data) {
        int quads = data.length / DhVertices.QUAD_BYTES;
        NativeBuffer positions = new NativeBuffer(quads * 4 * 12);
        try {
            NativeBuffer attributes = new NativeBuffer(data.length);
            try {
                DhVertices.positions(data, positions.getDirectBuffer());
                attributes.getDirectBuffer().put(data);
                // Always invoke any-hit for near-column rejection, including opaque LOD faces.
                var geometry = new AccelerationBlasBuilder.Geometry(quads, positions, attributes, 0, false, true);
                return builder.build(command, List.of(geometry), VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR);
            } finally {
                attributes.free();
            }
        } finally {
            positions.free();
        }
    }

    private void syncTiles(VCmdBuff command) {
        // Snapshot immutable ratio tiles under the registry lock. The pending-upload queue
        // belongs to DH's raster renderer and must never be drained by the RT extension.
        var registry = BlockRenderRegistry.INSTANCE;
        byte[][] pixels;
        synchronized (registry) {
            var source = ((DhTileSource) (Object) registry).vulkanite$tiles();
            if (tiles != null && source.size() == tileCount && source.getLast() == lastTile) return;
            pixels = source.toArray(byte[][]::new);
        }
        tiles = replace(command, tiles, 4 + pixels.length * BlockRenderRegistry.TILE_BYTE_COUNT, out -> {
            out.putInt(pixels.length);
            for (var tile : pixels) out.put(tile);
        });
        tileCount = pixels.length;
        lastTile = pixels[tileCount - 1];
    }

    // Both lookups are hot in any-hit. Write directly into staging, then keep immutable
    // device-local snapshots until the last command referencing them has completed.
    private VBuffer replace(VCmdBuff command, VBuffer old, int size, Consumer<ByteBuffer> writer) {
        var buffer = context.memory.createBuffer(size, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        try {
            command.upload(context, buffer, size, address -> writer.accept(MemoryUtil.memByteBuffer(address, size)));
        } catch (RuntimeException | Error failure) {
            buffer.free();
            throw failure;
        }
        if (old != null) context.retire(old::free);
        return buffer;
    }

    public void bind(DescriptorUpdateBuilder descriptors) {
        descriptors.buffer(COVERAGE, coverage).buffer(TILES, tiles);
    }

    Stats stats(AccelerationTLASManager tlas) {
        var detailed = new LongOpenHashSet();
        int pinned = 0;
        for (var candidate : candidates) {
            if (!candidate.view().pinned() || candidate.covered()) continue;
            pinned++;
            if (tlas.lodBytes(candidate.key()) > candidate.mesh().surface().length) detailed.add(candidate.pos());
        }
        return new Stats(active.size(), surfaceCount, originalQuads, plannedQuads, uploads.size() - cursor,
                pinned, Set.copyOf(detailed));
    }

    public record Stats(int selected, int surfaces, long originalQuads, long plannedQuads, int pending,
                        int pinned, Set<Long> pinnedDetail) {}

    public void clear() {
        if (coverage != null) context.retire(coverage::free);
        if (tiles != null) context.retire(tiles::free);
        coverage = null;
        columns = null;
        reportedPressure = false;
        cursor = surfaceCount = 0;
        originalQuads = plannedQuads = 0;
        uploads = List.of();
        tiles = null;
        lastTile = null;
        capture.clear();
        view.clear();
        previous.clear();
        snapshot.clear();
        requestedReload = false;
        sections.clear();
        candidates.clear();
        active.clear();
    }
}

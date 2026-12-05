package me.cortex.vulkanite.lib.descriptors;

import me.cortex.vulkanite.lib.base.TrackedResourceObject;
import me.cortex.vulkanite.lib.base.VContext;
import org.lwjgl.system.Pointer;
import java.util.Map;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorSetLayout;

public final class VDescriptorSetLayout extends TrackedResourceObject implements Pointer {
    private final VContext ctx;
    public final long layout;
    final Map<Integer, Integer> descriptorCounts;

    VDescriptorSetLayout(VContext ctx, long layout, Map<Integer, Integer> descriptorCounts) {
        this.ctx = ctx;
        this.layout = layout;
        this.descriptorCounts = Map.copyOf(descriptorCounts);
    }

    @Override
    public long address() {
        return layout;
    }

    @Override
    public void free() {
        free0();
        vkDestroyDescriptorSetLayout(ctx.device, layout, null);
    }
}

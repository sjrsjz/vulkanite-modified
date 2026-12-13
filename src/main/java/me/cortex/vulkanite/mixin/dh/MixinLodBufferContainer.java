package me.cortex.vulkanite.mixin.dh;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import me.cortex.vulkanite.compat.dh.DhCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

@Mixin(value = LodBufferContainer.class, remap = false)
public class MixinLodBufferContainer {
    // The pooled source buffers are only valid until the asynchronous upload completes.
    @ModifyExpressionValue(method = "tryMakeAndUploadBuffersAsync", at = @At(value = "NEW",
            target = "com/seibel/distanthorizons/core/dataObjects/render/bufferBuilding/LodBufferContainer"))
    private static LodBufferContainer vulkanite$capture(LodBufferContainer container, long pos,
            IClientLevelWrapper level, ArrayList<ByteBuffer> opaque, ArrayList<ByteBuffer> transparent,
            ArrayList<ByteBuffer> noSsao, EDhApiTerrainVertexFormat format) {
        var capture = DhCompat.capture;
        if (capture != null && format == EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET) {
            capture.capture(container, container.getDetailLevel(), List.of(opaque, transparent, noSsao));
        }
        return container;
    }
}

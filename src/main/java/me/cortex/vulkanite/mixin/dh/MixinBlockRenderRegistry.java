package me.cortex.vulkanite.mixin.dh;

import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import me.cortex.vulkanite.compat.dh.DhCompat;
import me.cortex.vulkanite.compat.dh.DhTileSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(value = BlockRenderRegistry.class, remap = false)
public class MixinBlockRenderRegistry implements DhTileSource {
    @Shadow @Final private ArrayList<byte[]> tilePixelsById;

    @Override public List<byte[]> vulkanite$tiles() { return tilePixelsById; }

    @Inject(method = "clear", at = @At("HEAD"))
    private void vulkanite$invalidate(CallbackInfo ci) {
        var capture = DhCompat.capture;
        if (capture != null) capture.clear();
    }
}

package org.example.islandtime.mixin;

import net.minecraft.client.SectionUpdateTracker;
import org.example.islandtime.EdgeChunkRendering;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionUpdateTracker.class)
public class SectionUpdateTrackerMixin {

    // A section is only extracted for building once this is true, so the sections on the edge of what the server has sent wait for it
    @Inject(method = "hasAllNeighbors", at = @At("HEAD"), cancellable = true)
    private void islandtime$drawEdgeSections(CallbackInfoReturnable<Boolean> cir) {
        if (EdgeChunkRendering.isEnabled()) cir.setReturnValue(true);
    }
}

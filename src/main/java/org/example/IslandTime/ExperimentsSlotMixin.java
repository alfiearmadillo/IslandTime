package org.example.islandtime.mixin;

import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.example.islandtime.ExperimentsSolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * While a Superpairs screen is being drawn, a face-down card that was turned over earlier reports that card
 * as its item, the way SkyHanni swaps it. The item and the tooltip both read the slot, so both show it, with
 * no pane of glass behind. {@link ExperimentsSolver#replacementFor} only answers while the screen is being
 * drawn, so clicks and the cursor never see the swap. {@code require = 0} so that a mismatch only loses this.
 */
@Mixin(Slot.class)
public class ExperimentsSlotMixin {

    @Inject(method = "getItem", at = @At("RETURN"), cancellable = true, require = 0)
    private void islandtime$rememberedCard(CallbackInfoReturnable<ItemStack> cir) {
        ItemStack replacement = ExperimentsSolver.replacementFor((Slot) (Object) this, cir.getReturnValue());
        if (replacement != null) cir.setReturnValue(replacement);
    }
}

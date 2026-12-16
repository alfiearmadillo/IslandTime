package org.example.islandtime.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import org.example.islandtime.ExperimentLog;
import org.example.islandtime.ExperimentsSolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every container click goes through here on its way to the server, whichever way it was made (mouse,
 * hotbar key, another mod), so this is where the Experiments solver counts clicks, drops wrong ones and,
 * if asked to, turns the ordinary ones into middle clicks. {@code require = 0} so that a signature
 * mismatch on some game version only loses the solver's click handling, instead of the game.
 */
@Mixin(MultiPlayerGameMode.class)
public class ExperimentsClickMixin {

    @Inject(method = "handleContainerInput", at = @At("HEAD"), cancellable = true, require = 0)
    private void islandtime$experimentsClick(int containerId, int slotId, int buttonNum, ContainerInput input,
                                             Player player, CallbackInfo ci) {
        if (ExperimentsSolver.isResendingClick()) return;

        if (ExperimentsSolver.onClickSent(containerId, slotId)) {
            ci.cancel();
            return;
        }

        if (input == ContainerInput.PICKUP && ExperimentsSolver.wantsMiddleClick(containerId, slotId)) {
            ExperimentLog.event("click slot=" + slotId + " re-sent as a middle click");
            ci.cancel();
            ExperimentsSolver.setResendingClick(true);
            try {
                ((MultiPlayerGameMode) (Object) this).handleContainerInput(
                        containerId, slotId, 2, ContainerInput.CLONE, player);
            } finally {
                ExperimentsSolver.setResendingClick(false);
            }
        }
    }
}

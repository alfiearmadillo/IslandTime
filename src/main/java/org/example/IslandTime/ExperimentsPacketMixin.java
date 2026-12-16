package org.example.islandtime.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import org.example.islandtime.ExperimentsSolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets the Experiments solver look at the board right after every container packet is applied, so a
 * pad that lights up and goes dark again within one tick is still seen. {@code require = 0} because the
 * solver also polls every tick: a signature mismatch on some game version then only makes it coarser.
 */
@Mixin(ClientPacketListener.class)
public class ExperimentsPacketMixin {

    @Inject(method = "handleContainerSetSlot", at = @At("RETURN"), require = 0)
    private void islandtime$experimentsSlot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        islandtime$observe();
    }

    @Inject(method = "handleContainerContent", at = @At("RETURN"), require = 0)
    private void islandtime$experimentsContent(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        islandtime$observe();
    }

    private static void islandtime$observe() {
        Minecraft client = Minecraft.getInstance();
        if (client.isSameThread()) ExperimentsSolver.observe(client);
    }
}

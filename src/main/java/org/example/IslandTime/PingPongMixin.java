package org.example.islandtime.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket;
import org.example.islandtime.PingTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands pong responses to {@link PingTracker}. The ones that answer its own probes are not passed on, since
 * vanilla would log them in the F3 ping chart as if they were millisecond timings.
 */
@Mixin(ClientPacketListener.class)
public class PingPongMixin {

    @Inject(method = "handlePongResponse", at = @At("HEAD"), cancellable = true, require = 0)
    private void islandtime$onPong(ClientboundPongResponsePacket packet, CallbackInfo ci) {
        if (PingTracker.onPong(packet.time())) ci.cancel();
    }
}

package org.example.islandtime.mixin;

import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Gives {@code WifiPause} and {@code DisconnectDebug} the netty channel the game is connected through. */
@Mixin(Connection.class)
public interface ConnectionAccessor {

    @Accessor("channel")
    Channel islandtime$getChannel();
}

package org.example.islandtime;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/**
 * {@code /it wifi}: freezes or releases the connection like switching wifi off and on, see {@link WifiPause}.
 * "off" is the frozen state and "on" the released one, as with the real switch.
 */
final class WifiPauseCommand {

    private WifiPauseCommand() {}

    static LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return literal("wifi")
                .executes(ctx -> {
                    WifiPause.toggle(ctx.getSource().getClient());
                    return 1;
                })
                .then(literal("toggle")
                        .executes(ctx -> {
                            WifiPause.toggle(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("off")
                        .executes(ctx -> {
                            WifiPause.pause(ctx.getSource().getClient(), "command");
                            return 1;
                        }))
                .then(literal("on")
                        .executes(ctx -> {
                            WifiPause.resume(ctx.getSource().getClient(), "command");
                            return 1;
                        }))
                .then(literal("status")
                        .executes(ctx -> {
                            Minecraft client = ctx.getSource().getClient();
                            if (client.player != null) {
                                client.player.sendSystemMessage(Component.literal("[IslandTime] " + WifiPause.status())
                                        .withStyle(WifiPause.isPaused() ? ChatFormatting.RED : ChatFormatting.GREEN));
                            }
                            return 1;
                        }));
    }
}

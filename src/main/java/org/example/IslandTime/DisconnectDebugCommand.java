package org.example.islandtime;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/**
 * {@code /it disconnectdebug ...}: starts and stops the {@link DisconnectDebug} log, which records what
 * the connection does while the real wifi is dropped and restored.
 */
final class DisconnectDebugCommand {

    private static final String PREFIX = "[IslandTime] ";

    private DisconnectDebugCommand() {}

    static LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return literal("disconnectdebug")
                .executes(ctx -> {
                    status(ctx.getSource().getClient());
                    return 1;
                })
                .then(literal("status")
                        .executes(ctx -> {
                            status(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("start")
                        .executes(ctx -> {
                            start(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("stop")
                        .executes(ctx -> {
                            stop(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("note")
                        .then(argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    note(ctx.getSource().getClient(), StringArgumentType.getString(ctx, "text"));
                                    return 1;
                                })));
    }

    private static void status(Minecraft client) {
        send(client, DisconnectDebug.status(), DisconnectDebug.isActive() ? ChatFormatting.GREEN : ChatFormatting.GRAY);
        if (!DisconnectDebug.isActive()) {
            send(client, "Use /it disconnectdebug start, switch your real wifi off and on, then /it disconnectdebug stop.",
                    ChatFormatting.GRAY);
        }
    }

    private static void start(Minecraft client) {
        if (DisconnectDebug.isActive()) {
            send(client, "Already recording to " + DisconnectDebug.currentFile(), ChatFormatting.YELLOW);
            return;
        }
        try {
            Path file = DisconnectDebug.start(client);
            send(client, "Recording the connection to " + file, ChatFormatting.GREEN);
            send(client, "Mark moments with /it disconnectdebug note <text>. It keeps recording across a disconnect and rejoin; "
                    + "finish with /it disconnectdebug stop. Chat is not recorded.", ChatFormatting.GRAY);
        } catch (IOException | RuntimeException e) {
            send(client, "Could not start the disconnect log: " + e, ChatFormatting.RED);
        }
    }

    private static void stop(Minecraft client) {
        Path file = DisconnectDebug.stop("stopped by command");
        if (file == null) {
            send(client, "The disconnect log was not running.", ChatFormatting.YELLOW);
            return;
        }
        send(client, "Disconnect log saved to " + file, ChatFormatting.GREEN);
    }

    private static void note(Minecraft client, String text) {
        if (!DisconnectDebug.isActive()) {
            send(client, "The disconnect log is not running. Start it with /it disconnectdebug start.", ChatFormatting.YELLOW);
            return;
        }
        DisconnectDebug.note(text);
        send(client, "Noted.", ChatFormatting.GRAY);
    }

    private static void send(Minecraft client, String message, ChatFormatting colour) {
        if (client.player == null) return;
        client.player.sendSystemMessage(Component.literal(PREFIX + message).withStyle(colour));
    }
}

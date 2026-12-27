package org.example.islandtime;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** {@code /it ping} and {@code /it lag}. */
final class NetworkCommands {

    private static final String PREFIX = "[IslandTime] ";
    private static final long PING_TIMEOUT_SECONDS = 3;

    private NetworkCommands() {}

    /** {@code /it ping}: one real round-trip measurement, see {@link PingTracker}. */
    static LiteralArgumentBuilder<FabricClientCommandSource> ping() {
        return literal("ping").executes(ctx -> {
            runPing(ctx.getSource().getClient());
            return 1;
        });
    }

    /** {@code /it lag}: opens the screen for moving the {@link ConnectionWarningHud}. */
    static LiteralArgumentBuilder<FabricClientCommandSource> lag() {
        return literal("lag").executes(ctx -> {
            Minecraft client = ctx.getSource().getClient();
            client.execute(() -> client.gui.setScreen(new ConnectionWarningHudScreen()));
            return 1;
        });
    }

    private static void runPing(Minecraft client) {
        AtomicBoolean answered = new AtomicBoolean();
        boolean sent = PingTracker.probe(rtt -> {
            answered.set(true);
            client.execute(() -> send(client, "Ping: " + rtt + "ms", ChatFormatting.GREEN));
        });
        if (!sent) {
            send(client, "Not connected to a server, or the connection is frozen by /it wifi.", ChatFormatting.YELLOW);
            return;
        }
        CompletableFuture.delayedExecutor(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS).execute(() -> {
            if (!answered.get()) {
                client.execute(() -> send(client, "No answer to the ping request after " + PING_TIMEOUT_SECONDS
                        + " seconds.", ChatFormatting.RED));
            }
        });
    }

    private static void send(Minecraft client, String message, ChatFormatting colour) {
        if (client.player == null) return;
        client.player.sendSystemMessage(Component.literal(PREFIX + message).withStyle(colour));
    }
}

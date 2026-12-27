package org.example.islandtime;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** {@code /it altarlog ...}: see {@link AltarLog}. */
final class AltarLogCommand {

    private AltarLogCommand() {}

    static LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return literal("altarlog")
                .executes(ctx -> {
                    AltarLog.start(ctx.getSource().getClient());
                    return 1;
                })
                .then(literal("start")
                        .executes(ctx -> {
                            AltarLog.start(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("stop")
                        .executes(ctx -> {
                            AltarLog.stop(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("status")
                        .executes(ctx -> {
                            AltarLog.status(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("note")
                        .then(argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    AltarLog.note(ctx.getSource().getClient(), StringArgumentType.getString(ctx, "text"));
                                    return 1;
                                })));
    }
}

package org.example.islandtime;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** {@code /it experimentlog ...}: see {@link ExperimentLog}. */
final class ExperimentLogCommand {

    private ExperimentLogCommand() {}

    static LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return literal("experimentlog")
                .executes(ctx -> {
                    ExperimentLog.arm(ctx.getSource().getClient());
                    return 1;
                })
                .then(literal("start")
                        .executes(ctx -> {
                            ExperimentLog.arm(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("stop")
                        .executes(ctx -> {
                            ExperimentLog.stop(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("status")
                        .executes(ctx -> {
                            ExperimentLog.status(ctx.getSource().getClient());
                            return 1;
                        }))
                .then(literal("note")
                        .then(argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ExperimentLog.note(ctx.getSource().getClient(), StringArgumentType.getString(ctx, "text"));
                                    return 1;
                                })));
    }
}

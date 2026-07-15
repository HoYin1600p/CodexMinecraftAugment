package com.hoyin1600p.cma.client;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.world.WorldActions;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.BlockPos;

import java.util.Locale;
import java.util.UUID;

public final class WorldCommands {
    private static final int DEFAULT_RESULT_LIMIT = 64;

    private WorldCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> command(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> world = Commands.literal("world");
        world.then(checkpointCommand(enqueuer));
        world.then(turnCommand(enqueuer));
        world.then(lookCommand(enqueuer));
        world.then(aimCommand(enqueuer));
        world.then(walkCommand(enqueuer));
        world.then(inspectCommand(enqueuer));
        world.then(useCommand(enqueuer));
        world.then(attackCommand(enqueuer));
        return world;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> checkpointCommand(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> checkpoint = Commands.literal("checkpoint");
        checkpoint.then(Commands.literal("save")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.saveCheckpoint(
                                CodexMinecraftAugment.checkpoints(),
                                StringArgumentType.getString(context, "name")
                        )))));
        checkpoint.then(Commands.literal("list")
                .executes(context -> enqueuer.enqueue(context, WorldActions.listCheckpoints(
                        CodexMinecraftAugment.checkpoints()
                ))));
        checkpoint.then(Commands.literal("delete")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.deleteCheckpoint(
                                CodexMinecraftAugment.checkpoints(),
                                StringArgumentType.getString(context, "name")
                        )))));
        checkpoint.then(Commands.literal("clear")
                .executes(context -> enqueuer.enqueue(context, WorldActions.clearCheckpoints(
                        CodexMinecraftAugment.checkpoints()
                ))));

        var name = Commands.argument("name", StringArgumentType.word())
                .executes(context -> enqueuer.enqueue(context, WorldActions.returnToCheckpoint(
                        CodexMinecraftAugment.checkpoints(),
                        CodexMinecraftAugment.baritone(),
                        StringArgumentType.getString(context, "name"),
                        0
                )))
                .then(Commands.argument("radius", IntegerArgumentType.integer(0, 128))
                        .executes(context -> enqueuer.enqueue(context, WorldActions.returnToCheckpoint(
                                CodexMinecraftAugment.checkpoints(),
                                CodexMinecraftAugment.baritone(),
                                StringArgumentType.getString(context, "name"),
                                IntegerArgumentType.getInteger(context, "radius")
                        ))));
        checkpoint.then(Commands.literal("return").then(name));
        return checkpoint;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> turnCommand(ActionEnqueuer enqueuer) {
        return Commands.literal("turn")
                .then(Commands.argument("yawDelta", FloatArgumentType.floatArg())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.turnRelative(
                                FloatArgumentType.getFloat(context, "yawDelta"),
                                0.0F
                        )))
                        .then(Commands.argument("pitchDelta", FloatArgumentType.floatArg(-180.0F, 180.0F))
                                .executes(context -> enqueuer.enqueue(context, WorldActions.turnRelative(
                                        FloatArgumentType.getFloat(context, "yawDelta"),
                                        FloatArgumentType.getFloat(context, "pitchDelta")
                                )))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> lookCommand(ActionEnqueuer enqueuer) {
        return Commands.literal("look")
                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                        .executes(context -> enqueuer.enqueue(context, WorldActions.lookAt(
                                                DoubleArgumentType.getDouble(context, "x"),
                                                DoubleArgumentType.getDouble(context, "y"),
                                                DoubleArgumentType.getDouble(context, "z")
                                        ))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> aimCommand(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> aim = Commands.literal("aim");
        aim.then(Commands.literal("block")
                .then(blockPosition(enqueuer, context -> WorldActions.aimAtBlock(blockPos(context)))));
        aim.then(Commands.literal("entity")
                .then(Commands.argument("uuid", UuidArgument.uuid())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.aimAtEntity(
                                UuidArgument.getUuid(context, "uuid")
                        )))));
        return aim;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> walkCommand(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> walk = Commands.literal("walk");
        walk.then(distanceCommand("forward", enqueuer, null));
        for (WorldActions.CardinalDirection direction : WorldActions.CardinalDirection.values()) {
            walk.then(distanceCommand(direction.name().toLowerCase(Locale.ROOT), enqueuer, direction));
        }
        return walk;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> distanceCommand(
            String literal,
            ActionEnqueuer enqueuer,
            WorldActions.CardinalDirection direction
    ) {
        return Commands.literal(literal)
                .then(Commands.argument("distance", DoubleArgumentType.doubleArg(0.0D))
                        .executes(context -> {
                            double distance = DoubleArgumentType.getDouble(context, "distance");
                            ControlAction action = direction == null
                                    ? WorldActions.walkForward(distance)
                                    : WorldActions.walkCardinal(distance, direction);
                            return enqueuer.enqueue(context, action);
                        }));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> inspectCommand(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> inspect = Commands.literal("inspect");
        inspect.then(Commands.literal("crosshair")
                .executes(context -> enqueuer.enqueue(context, WorldActions.inspectCrosshair())));
        inspect.then(Commands.literal("blocks")
                .then(Commands.argument("selector", StringArgumentType.word())
                        .then(Commands.argument("radius", IntegerArgumentType.integer(0))
                                .executes(context -> enqueuer.enqueue(context, WorldActions.inspectBlocks(
                                        StringArgumentType.getString(context, "selector"),
                                        IntegerArgumentType.getInteger(context, "radius"),
                                        DEFAULT_RESULT_LIMIT
                                )))
                                .then(Commands.argument("limit", IntegerArgumentType.integer(1))
                                        .executes(context -> enqueuer.enqueue(context, WorldActions.inspectBlocks(
                                                StringArgumentType.getString(context, "selector"),
                                                IntegerArgumentType.getInteger(context, "radius"),
                                                IntegerArgumentType.getInteger(context, "limit")
                                        )))))));
        inspect.then(Commands.literal("entities")
                .then(Commands.argument("selector", StringArgumentType.word())
                        .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.0D))
                                .executes(context -> enqueuer.enqueue(context, WorldActions.inspectEntities(
                                        StringArgumentType.getString(context, "selector"),
                                        DoubleArgumentType.getDouble(context, "radius"),
                                        DEFAULT_RESULT_LIMIT
                                )))
                                .then(Commands.argument("limit", IntegerArgumentType.integer(1))
                                        .executes(context -> enqueuer.enqueue(context, WorldActions.inspectEntities(
                                                StringArgumentType.getString(context, "selector"),
                                                DoubleArgumentType.getDouble(context, "radius"),
                                                IntegerArgumentType.getInteger(context, "limit")
                                        )))))));
        return inspect;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> useCommand(ActionEnqueuer enqueuer) {
        LiteralArgumentBuilder<CommandSourceStack> use = Commands.literal("use");
        var expectedBlock = Commands.argument("expectedId", StringArgumentType.word())
                .executes(context -> enqueuer.enqueue(context, WorldActions.verifiedUseBlock(
                        StringArgumentType.getString(context, "expectedId"),
                        null
                )))
                .then(blockPosition(enqueuer, context -> WorldActions.verifiedUseBlock(
                        StringArgumentType.getString(context, "expectedId"),
                        blockPos(context)
                )));
        use.then(Commands.literal("block").then(expectedBlock));

        var expectedEntity = Commands.argument("expectedId", StringArgumentType.word())
                .executes(context -> enqueuer.enqueue(context, WorldActions.verifiedUseEntity(
                        StringArgumentType.getString(context, "expectedId"),
                        null
                )))
                .then(Commands.argument("uuid", UuidArgument.uuid())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.verifiedUseEntity(
                                StringArgumentType.getString(context, "expectedId"),
                                UuidArgument.getUuid(context, "uuid")
                        ))));
        use.then(Commands.literal("entity").then(expectedEntity));
        return use;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> attackCommand(ActionEnqueuer enqueuer) {
        var expectedEntity = Commands.argument("expectedId", StringArgumentType.word())
                .executes(context -> enqueuer.enqueue(context, WorldActions.verifiedAttackEntity(
                        StringArgumentType.getString(context, "expectedId"),
                        null
                )))
                .then(Commands.argument("uuid", UuidArgument.uuid())
                        .executes(context -> enqueuer.enqueue(context, WorldActions.verifiedAttackEntity(
                                StringArgumentType.getString(context, "expectedId"),
                                UuidArgument.getUuid(context, "uuid")
                        ))));
        return Commands.literal("attack")
                .then(Commands.literal("entity").then(expectedEntity));
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, Integer> blockPosition(
            ActionEnqueuer enqueuer,
            ActionFactory factory
    ) {
        return Commands.argument("x", IntegerArgumentType.integer())
                .then(Commands.argument("y", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(context -> enqueuer.enqueue(context, factory.create(context)))));
    }

    private static BlockPos blockPos(CommandContext<CommandSourceStack> context) {
        return new BlockPos(
                IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"),
                IntegerArgumentType.getInteger(context, "z")
        );
    }

    @FunctionalInterface
    public interface ActionEnqueuer {
        int enqueue(CommandContext<CommandSourceStack> context, ControlAction action);
    }

    @FunctionalInterface
    private interface ActionFactory {
        ControlAction create(CommandContext<CommandSourceStack> context);
    }
}

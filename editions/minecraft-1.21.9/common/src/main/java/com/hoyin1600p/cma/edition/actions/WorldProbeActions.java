package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.mixin.world.MinecraftPickBlockInvoker;
import com.hoyin1600p.cma.edition.observation.SyntheticModifiers;
import com.hoyin1600p.cma.observation.GuiProbe;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.concurrent.CompletableFuture;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Test probes {@code world.pick_block} and {@code world.inspect.ticks}; the Forge 1.18.2 root has the same answers. */
final class WorldProbeActions {
    private WorldProbeActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("world.pick_block", "world", false,
                "Pick the block under the crosshair with the game's own middle-click code (aim first with world.aim.block). "
                        + "Returns data.hitType (block, entity or miss), data.item, data.count, data.nbt (the picked stack's tag as SNBT, "
                        + "empty when none), data.hasNbt and data.selectedSlot. Creative mode puts the stack in the hotbar; survival only "
                        + "selects a matching stack the player already carries.",
                arguments -> pickBlock(arguments.bool("sneak"), arguments.bool("control")),
                optional("sneak", "boolean", false, "Hold the sneak key for the pick (some blocks read it)."),
                optional("control", "boolean", false, "Pick with Control held; in creative mode this copies the block entity's data."));
        builder.add("world.inspect.ticks", "world", true,
                "Read whether the integrated server has a block tick and a fluid tick scheduled at one exact position. "
                        + "Returns data.blockTickScheduled, data.fluidTickScheduled and data.pendingCount (the level's whole queues; "
                        + "data.blockTickCount and data.fluidTickCount split it). Fails with no_integrated_server in a remote world.",
                arguments -> inspectTicks(new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z")),
                        arguments.has("block") ? arguments.string("block") : null,
                        arguments.has("fluid") ? arguments.string("fluid") : null),
                required("x", "integer", "Block X."),
                required("y", "integer", "Block Y."),
                required("z", "integer", "Block Z."),
                optional("block", "string", null, "Block id to look for; default: the block at the position."),
                optional("fluid", "string", null, "Fluid id to look for (for example minecraft:water or minecraft:flowing_water); default: the fluid at the position."));
    }

    private static SimpleAction pickBlock(boolean sneak, boolean control) {
        return new SimpleAction("world.pick_block", "Pick block under the crosshair", context -> {
            Minecraft minecraft = context.minecraft();
            Describe.requirePlayer(minecraft);
            KeyMapping sneakKey = sneak ? minecraft.options.keyShift : null;
            if (sneakKey != null) {
                context.heldKeys().press(sneakKey);
            }
            return new ActionRun() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    Minecraft current = tickContext.minecraft();
                    LocalPlayer player = Describe.requirePlayer(current);
                    if (sneak && (++elapsedTicks < 3 || !player.isShiftKeyDown())) {
                        if (elapsedTicks < 10) {
                            return null;
                        }
                        release(tickContext);
                        return ActionOutcome.failure("The player did not start sneaking");
                    }
                    try {
                        HitResult hit = GameTarget.current(current, player);
                        String hitType = GuiProbe.hitTypeName(hit == null ? null : hit.getType().name());
                        boolean sneaking = player.isShiftKeyDown();
                        if (hit == null || hit.getType() == HitResult.Type.MISS) {
                            return new ActionOutcome(false, "Nothing is under the crosshair to pick",
                                    GuiProbe.pickData(hitType, null, sneaking, control, "minecraft:air", 0, "",
                                            player.getInventory().getSelectedSlot()));
                        }
                        String target = null;
                        if (hit instanceof BlockHitResult blockHit) {
                            target = BuiltInRegistries.BLOCK.getKey(current.level.getBlockState(blockHit.getBlockPos()).getBlock()).toString();
                        } else if (hit instanceof EntityHitResult entityHit) {
                            target = BuiltInRegistries.ENTITY_TYPE.getKey(entityHit.getEntity().getType()).toString();
                        }
                        SyntheticModifiers.withModifiers(control ? 2 : 0, () -> {
                            ((MinecraftPickBlockInvoker) current).cma$pickBlock();
                            return null;
                        });
                        ItemStack stack = player.getInventory().getSelectedItem();
                        return ActionOutcome.success("Picked block", GuiProbe.pickData(hitType, target, sneaking, control,
                                BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(),
                                componentsSnbt(current, stack), player.getInventory().getSelectedSlot()));
                    } finally {
                        release(tickContext);
                    }
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    release(cancelContext);
                }

                private void release(ActionContext releaseContext) {
                    if (sneakKey != null) {
                        releaseContext.heldKeys().release(sneakKey);
                    }
                }
            };
        });
    }

    /** SNBT of the stack's non-default data components, or an empty string when the stack carries none. */
    private static String componentsSnbt(Minecraft minecraft, ItemStack stack) {
        net.minecraft.core.component.DataComponentPatch patch = stack.getComponentsPatch();
        if (stack.isEmpty() || patch.isEmpty() || minecraft.level == null) {
            return "";
        }
        return net.minecraft.core.component.DataComponentPatch.CODEC
                .encodeStart(minecraft.level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), patch)
                .result().map(Object::toString).orElse("");
    }

    private static SimpleAction inspectTicks(BlockPos pos, String blockId, String fluidId) {
        ResourceLocation blockKey = blockId == null ? null : ResourceLocation.tryParse(blockId);
        ResourceLocation fluidKey = fluidId == null ? null : ResourceLocation.tryParse(fluidId);
        if (blockId != null && (blockKey == null || !BuiltInRegistries.BLOCK.containsKey(blockKey))) {
            throw new IllegalArgumentException("Unknown block id: " + blockId);
        }
        if (fluidId != null && (fluidKey == null || !BuiltInRegistries.FLUID.containsKey(fluidKey))) {
            throw new IllegalArgumentException("Unknown fluid id: " + fluidId);
        }
        return new SimpleAction("world.inspect.ticks", "Inspect scheduled ticks at " + pos.toShortString(), context -> {
            Minecraft minecraft = context.minecraft();
            Describe.requirePlayer(minecraft);
            ClientLevel level = minecraft.level;
            net.minecraft.client.server.IntegratedServer server = minecraft.getSingleplayerServer();
            if (server == null) {
                throw new IllegalStateException(GuiProbe.NO_INTEGRATED_SERVER);
            }
            ResourceKey<Level> dimension = level.dimension();
            CompletableFuture<ActionOutcome> future = server.submit(() -> {
                ServerLevel serverLevel = server.getLevel(dimension);
                if (serverLevel == null || !serverLevel.isLoaded(pos)) {
                    return ActionOutcome.failure("The position is not loaded on the integrated server: " + pos.toShortString());
                }
                Block block = blockKey == null ? serverLevel.getBlockState(pos).getBlock() : BuiltInRegistries.BLOCK.getValue(blockKey);
                Fluid fluid = fluidKey == null ? serverLevel.getFluidState(pos).getType() : BuiltInRegistries.FLUID.getValue(fluidKey);
                return ActionOutcome.success("Scheduled ticks read", GuiProbe.tickData(pos.getX(), pos.getY(), pos.getZ(),
                        BuiltInRegistries.BLOCK.getKey(block).toString(), BuiltInRegistries.FLUID.getKey(fluid).toString(),
                        serverLevel.getBlockTicks().hasScheduledTick(pos, block),
                        serverLevel.getFluidTicks().hasScheduledTick(pos, fluid),
                        serverLevel.getBlockTicks().count(), serverLevel.getFluidTicks().count()));
            });
            return tickContext -> {
                if (!future.isDone()) {
                    return null;
                }
                try {
                    return future.join();
                } catch (RuntimeException exception) {
                    return ActionOutcome.failure("Reading the scheduled ticks failed: " + exception.getMessage());
                }
            };
        });
    }
}

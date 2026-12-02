package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.inventory.InventoryActions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * {@code vault.portal.enter}: builds a vault portal frame around the player, uses a vault crystal on the block under
 * their feet (the frame's bottom bar) and waits until they arrive in the vault. Vault Hunters opens the portal in the
 * block next to the clicked face, which is the cell the player stands in, so the portal forms around them and they
 * enter at once. Singleplayer builds on the integrated server; multiplayer builds through operator commands. Only
 * vanilla registry, block and input paths are used: no Vault Hunters internals.
 */
public final class VaultPortalEntry {
    static final ResourceLocation FRAME_BLOCK = ResourceLocation.fromNamespaceAndPath("the_vault", "vault_stone");
    static final ResourceLocation CRYSTAL_ITEM = ResourceLocation.fromNamespaceAndPath("the_vault", "vault_crystal");
    static final ResourceLocation PORTAL_BLOCK = ResourceLocation.fromNamespaceAndPath("the_vault", "vault_portal");
    static final int OPERATOR_LEVEL = 2;
    static final int FRAME_TIMEOUT_TICKS = 100;
    static final int CRYSTAL_TIMEOUT_TICKS = 40;
    static final int PORTAL_TIMEOUT_TICKS = 60;
    static final double CENTRE_TOLERANCE = 0.35D;

    static final int COMMAND_FEEDBACK_TICKS = 20;

    private enum Phase { BUILD, RUN_COMMANDS, WAIT_FRAME, WAIT_CRYSTAL, AIM, USE, WAIT_ENTER }

    private VaultPortalEntry() {
    }

    public static ControlAction enter(boolean build, boolean giveCrystal, int timeoutTicks) {
        if (timeoutTicks < 60 || timeoutTicks > 1200) {
            throw new IllegalArgumentException("timeoutTicks must be between 60 and 1200");
        }
        return new ControlAction() {
            @Override
            public String type() {
                return "vault.portal.enter";
            }

            @Override
            public String describe() {
                return "Open a vault portal around the player with a crystal and enter it";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new Execution(build, giveCrystal, timeoutTicks);
            }
        };
    }

    static boolean inVaultDimension(ResourceLocation dimension) {
        return dimension.getNamespace().equals("the_vault") && dimension.getPath().startsWith("vault");
    }

    /** The commands that build the frame on a server: the whole plane in frame blocks, then the opening cleared. */
    static List<String> buildCommands(VaultMath.PortalFrame frame, boolean giveCrystal) {
        VaultMath.Cell frameMin = min(frame.frame());
        VaultMath.Cell frameMax = max(frame.frame());
        VaultMath.Cell openingMin = min(frame.opening());
        VaultMath.Cell openingMax = max(frame.opening());
        List<String> commands = new ArrayList<>(List.of(
                String.format(Locale.ROOT, "/fill %d %d %d %d %d %d %s", frameMin.x(), frameMin.y(), frameMin.z(),
                        frameMax.x(), frameMax.y(), frameMax.z(), FRAME_BLOCK),
                String.format(Locale.ROOT, "/fill %d %d %d %d %d %d minecraft:air", openingMin.x(), openingMin.y(),
                        openingMin.z(), openingMax.x(), openingMax.y(), openingMax.z()),
                String.format(Locale.ROOT, "/tp @s %.1f %d %.1f", frame.feet().x() + 0.5D, frame.feet().y(),
                        frame.feet().z() + 0.5D)));
        if (giveCrystal) {
            commands.add("/give @s " + CRYSTAL_ITEM);
        }
        return List.copyOf(commands);
    }

    private static VaultMath.Cell min(List<VaultMath.Cell> cells) {
        return new VaultMath.Cell(cells.stream().mapToInt(VaultMath.Cell::x).min().orElseThrow(),
                cells.stream().mapToInt(VaultMath.Cell::y).min().orElseThrow(),
                cells.stream().mapToInt(VaultMath.Cell::z).min().orElseThrow());
    }

    private static VaultMath.Cell max(List<VaultMath.Cell> cells) {
        return new VaultMath.Cell(cells.stream().mapToInt(VaultMath.Cell::x).max().orElseThrow(),
                cells.stream().mapToInt(VaultMath.Cell::y).max().orElseThrow(),
                cells.stream().mapToInt(VaultMath.Cell::z).max().orElseThrow());
    }

    private static BlockPos pos(VaultMath.Cell cell) {
        return new BlockPos(cell.x(), cell.y(), cell.z());
    }

    private static Map<String, Object> cellData(VaultMath.Cell cell) {
        return Map.of("x", cell.x(), "y", cell.y(), "z", cell.z());
    }

    private static final class Execution implements ActionExecution {
        private final boolean build;
        private final boolean giveCrystal;
        private final int timeoutTicks;
        private Phase phase = Phase.BUILD;
        private VaultMath.PortalFrame frame;
        private Block frameBlock;
        private Item crystal;
        private String mode;
        private boolean crystalGiven;
        private CompletableFuture<String> serverBuild;
        private final List<String> pendingCommands = new ArrayList<>();
        private ActionExecution runningCommand;
        private String runningCommandText;
        private int phaseTicks;
        private int totalTicks;

        private Execution(boolean build, boolean giveCrystal, int timeoutTicks) {
            this.build = build;
            this.giveCrystal = giveCrystal;
            this.timeoutTicks = timeoutTicks;
        }

        @Override
        public ActionOutcome tick(ControlContext context) throws Exception {
            totalTicks++;
            phaseTicks++;
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = minecraft.player;
            ClientLevel level = minecraft.level;
            if (player == null || level == null) {
                return phase == Phase.WAIT_ENTER ? null : ActionOutcome.failure("No playable client world is loaded");
            }
            if (totalTicks > timeoutTicks) {
                return new ActionOutcome(false, "vault.portal.enter timed out in phase " + phase.name().toLowerCase(Locale.ROOT)
                        + " after " + timeoutTicks + " ticks", result(player));
            }
            return switch (phase) {
                case BUILD -> start(minecraft, player);
                case RUN_COMMANDS -> runCommands(context, player);
                case WAIT_FRAME -> waitForFrame(level, player);
                case WAIT_CRYSTAL -> waitForCrystal(context, player);
                case AIM -> aim(minecraft, level, player);
                case USE -> use(context);
                case WAIT_ENTER -> waitForEntry(level, player);
            };
        }

        private ActionOutcome start(Minecraft minecraft, LocalPlayer player) {
            if (minecraft.screen != null) {
                return ActionOutcome.failure("Close the current screen before opening a vault portal");
            }
            if (inVaultDimension(player.level.dimension().location())) {
                return ActionOutcome.failure("The player is already in a vault");
            }
            if (!player.isOnGround()) {
                return ActionOutcome.failure("Stand on the ground before opening a vault portal: the frame is built under the player's feet");
            }
            frameBlock = ForgeRegistries.BLOCKS.getValue(FRAME_BLOCK);
            crystal = ForgeRegistries.ITEMS.getValue(CRYSTAL_ITEM);
            if (frameBlock == null || frameBlock == Blocks.AIR || crystal == null) {
                return ActionOutcome.failure("Vault Hunters is not loaded: " + FRAME_BLOCK + " or " + CRYSTAL_ITEM + " is not registered");
            }
            BlockPos feet = player.blockPosition();
            frame = VaultMath.portalFrame(feet.getX(), feet.getY(), feet.getZ(), player.getYRot());
            boolean needsCrystal = giveCrystal && !hasCrystal(player);
            if (!build) {
                mode = "existing_frame";
                crystalGiven = false;
                return advance(Phase.WAIT_CRYSTAL);
            }
            MinecraftServer server = minecraft.getSingleplayerServer();
            if (server != null) {
                mode = "integrated_server";
                serverBuild = buildOnServer(server, player, needsCrystal);
            } else {
                if (!player.hasPermissions(OPERATOR_LEVEL)) {
                    return ActionOutcome.failure("Building a vault frame on a server needs operator permission (level "
                            + OPERATOR_LEVEL + "); stand in an existing frame's opening and pass build=false");
                }
                mode = "operator_commands";
                pendingCommands.addAll(buildCommands(frame, needsCrystal));
                crystalGiven = needsCrystal;
                return advance(Phase.RUN_COMMANDS);
            }
            crystalGiven = needsCrystal;
            return advance(Phase.WAIT_FRAME);
        }

        /**
         * One command at a time, each waiting for the server's reply: a proxy such as Velocity drops commands that
         * arrive within its rate limit of each other without a reply, and a refused one must name itself.
         */
        private ActionOutcome runCommands(ControlContext context, LocalPlayer player) throws Exception {
            if (runningCommand == null) {
                if (pendingCommands.isEmpty()) {
                    return advance(Phase.WAIT_FRAME);
                }
                runningCommandText = pendingCommands.remove(0);
                runningCommand = MinecraftActions.runCommand(runningCommandText, COMMAND_FEEDBACK_TICKS, true).start(context);
            }
            ActionOutcome outcome = runningCommand.tick(context);
            if (outcome == null) {
                return null;
            }
            runningCommand = null;
            if (!outcome.success()) {
                return new ActionOutcome(false, "Building the frame failed at " + runningCommandText + ": " + outcome.message(),
                        result(player));
            }
            return null;
        }

        private CompletableFuture<String> buildOnServer(MinecraftServer server, LocalPlayer player, boolean needsCrystal) {
            CompletableFuture<String> done = new CompletableFuture<>();
            var dimension = player.level.dimension();
            var playerId = player.getUUID();
            float yaw = player.getYRot();
            server.execute(() -> {
                try {
                    ServerLevel serverLevel = server.getLevel(dimension);
                    ServerPlayer serverPlayer = server.getPlayerList().getPlayer(playerId);
                    if (serverLevel == null || serverPlayer == null) {
                        done.complete("the integrated server has no level or player for this client");
                        return;
                    }
                    frame.frame().forEach(cell -> serverLevel.setBlock(pos(cell), frameBlock.defaultBlockState(), 3));
                    frame.opening().forEach(cell -> serverLevel.setBlock(pos(cell), Blocks.AIR.defaultBlockState(), 3));
                    serverPlayer.teleportTo(serverLevel, frame.feet().x() + 0.5D, frame.feet().y(), frame.feet().z() + 0.5D,
                            yaw, serverPlayer.getXRot());
                    if (needsCrystal && !serverPlayer.getInventory().add(new ItemStack(crystal))) {
                        done.complete("the player's inventory has no room for a vault crystal");
                        return;
                    }
                    done.complete(null);
                } catch (RuntimeException exception) {
                    done.complete("building the frame failed: " + VaultActions.message(exception));
                }
            });
            return done;
        }

        private ActionOutcome waitForFrame(ClientLevel level, LocalPlayer player) {
            if (serverBuild != null && serverBuild.isDone() && serverBuild.join() != null) {
                return ActionOutcome.failure(serverBuild.join());
            }
            boolean frameBuilt = frame.frame().stream().allMatch(cell -> level.getBlockState(pos(cell)).is(frameBlock));
            boolean openingClear = frame.opening().stream().allMatch(cell -> level.getBlockState(pos(cell)).isAir());
            boolean frameReady = frameBuilt && openingClear;
            boolean centred = Math.abs(player.getX() - (frame.feet().x() + 0.5D)) < CENTRE_TOLERANCE
                    && Math.abs(player.getZ() - (frame.feet().z() + 0.5D)) < CENTRE_TOLERANCE
                    && player.blockPosition().getY() == frame.feet().y();
            if (frameReady && centred) {
                return advance(Phase.WAIT_CRYSTAL);
            }
            if (phaseTicks > FRAME_TIMEOUT_TICKS) {
                return new ActionOutcome(false, "The frame did not appear around the player within " + FRAME_TIMEOUT_TICKS
                        + " ticks (frame built " + frameBuilt + ", opening clear " + openingClear + ", player centred "
                        + centred + ")", result(player));
            }
            return null;
        }

        private ActionOutcome waitForCrystal(ControlContext context, LocalPlayer player) throws Exception {
            if (!hasCrystal(player)) {
                if (phaseTicks > CRYSTAL_TIMEOUT_TICKS) {
                    return new ActionOutcome(false, "The player has no " + CRYSTAL_ITEM + "; give one or pass giveCrystal=true",
                            result(player));
                }
                return null;
            }
            ActionOutcome selected = InventoryActions.select(CRYSTAL_ITEM.toString(), 0).start(context).tick(context);
            if (selected == null || !selected.success()) {
                return new ActionOutcome(false, "Could not select the vault crystal: "
                        + (selected == null ? "no result" : selected.message()), result(player));
            }
            player.setXRot(90.0F);
            player.xRotO = 90.0F;
            return advance(Phase.AIM);
        }

        /** The crosshair, looking straight down, must rest on the top face of the frame's bottom bar under the feet. */
        private ActionOutcome aim(Minecraft minecraft, ClientLevel level, LocalPlayer player) {
            minecraft.gameRenderer.pick(1.0F);
            HitResult hit = minecraft.hitResult;
            BlockPos below = pos(frame.below());
            if (!(hit instanceof BlockHitResult blockHit) || hit.getType() != HitResult.Type.BLOCK
                    || !blockHit.getBlockPos().equals(below) || blockHit.getDirection() != Direction.UP) {
                return new ActionOutcome(false, "The crosshair is not on the top face of the block under the player's feet",
                        result(player));
            }
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(below).getBlock());
            if (build && !FRAME_BLOCK.equals(id)) {
                return new ActionOutcome(false, "The block under the player's feet is " + id + ", not " + FRAME_BLOCK, result(player));
            }
            return advance(Phase.USE);
        }

        private ActionOutcome use(ControlContext context) {
            context.inputs().click(context.minecraft().options.keyUse);
            return advance(Phase.WAIT_ENTER);
        }

        private ActionOutcome waitForEntry(ClientLevel level, LocalPlayer player) {
            if (inVaultDimension(level.dimension().location())) {
                return ActionOutcome.success("Entered the vault through a new portal", result(player));
            }
            boolean portalFormed = PORTAL_BLOCK.equals(ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos(frame.feet())).getBlock()));
            if (!portalFormed && phaseTicks > PORTAL_TIMEOUT_TICKS) {
                return new ActionOutcome(false, "The crystal did not open a portal: the frame or the crystal was not accepted",
                        result(player));
            }
            return null;
        }

        private ActionOutcome advance(Phase next) {
            phase = next;
            phaseTicks = 0;
            return null;
        }

        private boolean hasCrystal(LocalPlayer player) {
            return player.getInventory().items.stream().anyMatch(stack -> stack.is(crystal));
        }

        private Map<String, Object> result(LocalPlayer player) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("phase", phase.name().toLowerCase(Locale.ROOT));
            data.put("mode", mode);
            data.put("built", build);
            data.put("crystalGiven", crystalGiven);
            data.put("dimension", player.level.dimension().location().toString());
            data.put("elapsedTicks", totalTicks);
            if (frame != null) {
                data.put("axis", frame.axis());
                data.put("feet", cellData(frame.feet()));
                data.put("crystalTarget", cellData(frame.below()));
            }
            return data;
        }
    }
}

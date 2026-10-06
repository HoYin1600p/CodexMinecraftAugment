package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loaded-chunk scan of one vault region (or a square of regions) for the fixed block kinds of
 * {@link VaultBlockKinds}. Sections without a target block are skipped through the palette, and the remaining work is
 * spread over client ticks.
 */
final class VaultRoomScan implements ActionExecution {
    static final int SECTION_BUDGET_PER_TICK = 96;
    static final int MAX_COLLECTED = 20_000;
    static final int MAX_EGG_IDS = 16;

    private final VaultAdapter adapter;
    private final Integer requestedRegionX;
    private final Integer requestedRegionZ;
    private final int radius;
    private final int limit;
    private final Set<VaultBlockKinds.Kind> kinds;

    private boolean initialized;
    private ResourceKey<Level> dimension;
    private int regionX;
    private int regionZ;
    private int minX;
    private int maxX;
    private int minZ;
    private int maxZ;
    private final List<long[]> chunks = new ArrayList<>();
    private int cursor;
    private int unloadedChunks;
    private final Map<Block, VaultBlockKinds.Kind> targets = new IdentityHashMap<>();
    private final List<Match> matches = new ArrayList<>();
    private final Map<VaultBlockKinds.Kind, Integer> counts = new EnumMap<>(VaultBlockKinds.Kind.class);
    private boolean truncated;

    VaultRoomScan(VaultAdapter adapter, Integer regionX, Integer regionZ, int radius, int limit,
                  Set<VaultBlockKinds.Kind> kinds) {
        this.adapter = adapter;
        this.requestedRegionX = regionX;
        this.requestedRegionZ = regionZ;
        this.radius = radius;
        this.limit = limit;
        this.kinds = kinds;
    }

    private record Match(BlockPos pos, Block block, VaultBlockKinds.Kind kind, double distanceSquared) {
    }

    @Override
    public ActionOutcome tick(ControlContext context) {
        Minecraft minecraft = context.minecraft();
        ClientLevel level = minecraft.level;
        LocalPlayer player = minecraft.player;
        if (level == null || player == null) {
            return ActionOutcome.failure("Player or world became unavailable during the vault room scan");
        }
        if (!initialized) {
            initialize(level, player);
        } else if (!level.dimension().equals(dimension)) {
            return ActionOutcome.failure("Dimension changed during the vault room scan");
        }
        int sectionScans = 0;
        while (cursor < chunks.size() && sectionScans < SECTION_BUDGET_PER_TICK) {
            long[] chunk = chunks.get(cursor++);
            sectionScans += scanChunk(level, player, (int) chunk[0], (int) chunk[1]);
        }
        return cursor < chunks.size() ? null : finish(level, player);
    }

    private void initialize(ClientLevel level, LocalPlayer player) {
        Object vault = VaultSnapshots.requireVault(adapter);
        VaultSnapshots.Grid grid = VaultSnapshots.requireGrid(adapter, vault);
        BlockPos origin = player.blockPosition();
        regionX = requestedRegionX == null ? grid.regionX(origin.getX()) : requestedRegionX;
        regionZ = requestedRegionZ == null ? grid.regionZ(origin.getZ()) : requestedRegionZ;
        VaultMath.Bounds low = grid.bounds(regionX - radius, regionZ - radius);
        VaultMath.Bounds high = grid.bounds(regionX + radius, regionZ + radius);
        minX = low.minX();
        minZ = low.minZ();
        maxX = high.maxX();
        maxZ = high.maxZ();
        for (int chunkX = SectionPos.blockToSectionCoord(minX); chunkX <= SectionPos.blockToSectionCoord(maxX); chunkX++) {
            for (int chunkZ = SectionPos.blockToSectionCoord(minZ); chunkZ <= SectionPos.blockToSectionCoord(maxZ); chunkZ++) {
                chunks.add(new long[]{chunkX, chunkZ});
            }
        }
        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
            VaultBlockKinds.Kind kind = id == null ? null : VaultBlockKinds.classify(id.getNamespace(), id.getPath());
            if (kind != null && kinds.contains(kind)) {
                targets.put(block, kind);
            }
        }
        dimension = level.dimension();
        initialized = true;
    }

    /** Returns the number of sections fully read. */
    private int scanChunk(ClientLevel level, LocalPlayer player, int chunkX, int chunkZ) {
        if (!level.getChunkSource().hasChunk(chunkX, chunkZ)) {
            unloadedChunks++;
            return 0;
        }
        if (targets.isEmpty()) {
            return 0;
        }
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        LevelChunkSection[] sections = chunk.getSections();
        int fromX = Math.max(minX, SectionPos.sectionToBlockCoord(chunkX));
        int toX = Math.min(maxX, SectionPos.sectionToBlockCoord(chunkX) + 15);
        int fromZ = Math.max(minZ, SectionPos.sectionToBlockCoord(chunkZ));
        int toZ = Math.min(maxZ, SectionPos.sectionToBlockCoord(chunkZ) + 15);
        int scanned = 0;
        for (int index = 0; index < sections.length; index++) {
            LevelChunkSection section = sections[index];
            if (section == null || section.hasOnlyAir()
                    || !section.getStates().maybeHas(state -> targets.containsKey(state.getBlock()))) {
                continue;
            }
            scanned++;
            int baseY = SectionPos.sectionToBlockCoord(level.getMinSection() + index);
            for (int y = 0; y < 16; y++) {
                for (int z = fromZ; z <= toZ; z++) {
                    for (int x = fromX; x <= toX; x++) {
                        BlockState state = section.getBlockState(x & 15, y, z & 15);
                        VaultBlockKinds.Kind kind = targets.get(state.getBlock());
                        if (kind == null) {
                            continue;
                        }
                        counts.merge(kind, 1, Integer::sum);
                        if (matches.size() >= MAX_COLLECTED) {
                            truncated = true;
                            continue;
                        }
                        BlockPos pos = new BlockPos(x, baseY + y, z);
                        matches.add(new Match(pos, state.getBlock(), kind,
                                player.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)));
                    }
                }
            }
        }
        return scanned;
    }

    private ActionOutcome finish(ClientLevel level, LocalPlayer player) {
        matches.sort(Comparator.comparingDouble(Match::distanceSquared));
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (Match match : matches.subList(0, Math.min(limit, matches.size()))) {
            blocks.add(describe(level, match));
        }
        Map<String, Object> countData = new LinkedHashMap<>();
        int total = 0;
        for (VaultBlockKinds.Kind kind : kinds) {
            int count = counts.getOrDefault(kind, 0);
            countData.put(kind.label(), count);
            total += count;
        }
        Set<String> kindLabels = new LinkedHashSet<>();
        kinds.forEach(kind -> kindLabels.add(kind.label()));
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("minX", minX);
        bounds.put("maxX", maxX);
        bounds.put("minZ", minZ);
        bounds.put("maxZ", maxZ);
        bounds.put("allY", true);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("regionX", regionX);
        data.put("regionZ", regionZ);
        data.put("radiusRegions", radius);
        data.put("bounds", bounds);
        data.put("kinds", List.copyOf(kindLabels));
        data.put("counts", countData);
        data.put("total", total);
        data.put("returned", blocks.size());
        data.put("limit", limit);
        data.put("collectionTruncated", truncated);
        data.put("chunks", chunks.size());
        data.put("unloadedChunks", unloadedChunks);
        data.put("player", VaultSnapshots.playerData(player));
        data.put("blocks", blocks);
        String message = "Scanned vault region " + regionX + "," + regionZ + ": " + total + " block(s)"
                + (unloadedChunks > 0 ? ", " + unloadedChunks + " chunk(s) not loaded" : "");
        return ActionOutcome.success(message, data);
    }

    private Map<String, Object> describe(ClientLevel level, Match match) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", match.kind().label());
        data.put("id", VaultSnapshots.string(ForgeRegistries.BLOCKS.getKey(match.block())));
        data.put("x", match.pos().getX());
        data.put("y", match.pos().getY());
        data.put("z", match.pos().getZ());
        data.put("distance", VaultSnapshots.round(Math.sqrt(match.distanceSquared())));
        BlockState state = level.getBlockState(match.pos());
        BlockEntity blockEntity = level.getBlockEntity(match.pos());
        VaultAdapter.Optionals optionals = adapter.optionals();
        try {
            switch (match.kind()) {
                case CHESTS -> {
                    if (optionals.chest != null && optionals.chest.type.isInstance(blockEntity)) {
                        data.put("generated", VaultAdapter.call(optionals.chest.isGenerated, blockEntity));
                        data.put("rarity", VaultSnapshots.enumName(
                                VaultAdapter.call(optionals.chest.getRarity, blockEntity)));
                        data.put("hidden", VaultAdapter.call(optionals.chest.isHidden, blockEntity));
                    }
                }
                case SPAWNERS -> {
                    if (optionals.ispawner != null && optionals.ispawner.type.isInstance(blockEntity)) {
                        data.putAll(ispawner(optionals.ispawner, blockEntity));
                    }
                }
                case DOORS -> {
                    Map<String, String> properties = VaultSnapshots.stateProperties(state);
                    data.put("properties", properties);
                    if (properties.containsKey("open")) {
                        data.put("open", Boolean.parseBoolean(properties.get("open")));
                    }
                }
                case PYLONS -> {
                    if (optionals.pylon != null && optionals.pylon.type().isInstance(blockEntity)) {
                        data.put("consumed", VaultAdapter.call(optionals.pylon.isConsumed(), blockEntity));
                    }
                }
                case MONOLITHS -> data.put("properties", VaultSnapshots.stateProperties(state));
                default -> {
                }
            }
        } catch (RuntimeException exception) {
            data.put("detailError", exception.getMessage());
        }
        return data;
    }

    private static Map<String, Object> ispawner(VaultAdapter.ISpawner binding, BlockEntity blockEntity) {
        Map<String, Object> data = new LinkedHashMap<>();
        try {
            Set<String> eggs = new LinkedHashSet<>();
            if (binding.inventory.get(blockEntity) instanceof Container inventory) {
                for (int slot = 0; slot < inventory.getContainerSize() && eggs.size() < MAX_EGG_IDS; slot++) {
                    ItemStack stack = inventory.getItem(slot);
                    if (!stack.isEmpty()) {
                        eggs.add(VaultSnapshots.string(ForgeRegistries.ITEMS.getKey(stack.getItem())));
                    }
                }
            }
            data.put("spawnEggs", List.copyOf(eggs));
            Object manager = binding.manager.get(blockEntity);
            Object settings = manager == null ? null : binding.settings.get(manager);
            if (settings != null) {
                data.put("playerRadius", VaultAdapter.call(binding.playerRadius, settings));
                data.put("mode", VaultSnapshots.enumName(VaultAdapter.call(binding.mode, settings)));
            }
        } catch (IllegalAccessException exception) {
            data.put("detailError", "ispawner fields are not readable");
        }
        return data;
    }
}

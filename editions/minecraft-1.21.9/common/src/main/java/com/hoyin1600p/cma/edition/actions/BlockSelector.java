package com.hoyin1600p.cma.edition.actions;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Exact block ID, {@code #namespace:tag}, {@code namespace:*} or {@code *} (any non-air block). */
final class BlockSelector {
    private final String text;
    private final Block exact;
    private final TagKey<Block> tag;
    private final String namespace;

    private BlockSelector(String text, Block exact, TagKey<Block> tag, String namespace) {
        this.text = text;
        this.exact = exact;
        this.tag = tag;
        this.namespace = namespace;
    }

    static BlockSelector parse(String selector) {
        if (selector.equals("*")) {
            return new BlockSelector(selector, null, null, null);
        }
        if (selector.startsWith("#")) {
            ResourceLocation id = requireResourceLocation(selector.substring(1), selector);
            return new BlockSelector(selector, null, TagKey.create(Registries.BLOCK, id), null);
        }
        if (selector.endsWith(":*")) {
            String prefix = selector.substring(0, selector.length() - 2);
            if (!prefix.matches("[a-z0-9_.-]+")) {
                throw new IllegalArgumentException("Invalid namespace selector: " + selector);
            }
            return new BlockSelector(selector, null, null, prefix);
        }
        ResourceLocation id = requireResourceLocation(selector, selector);
        if (!BuiltInRegistries.BLOCK.containsKey(id)) {
            throw new IllegalArgumentException("Unknown block: " + selector);
        }
        return new BlockSelector(selector, BuiltInRegistries.BLOCK.getValue(id), null, null);
    }

    boolean matches(BlockState state) {
        if (exact != null) {
            return state.is(exact);
        }
        if (tag != null) {
            return state.is(tag);
        }
        if (state.isAir()) {
            return false;
        }
        return namespace == null || BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals(namespace);
    }

    @Override
    public String toString() {
        return text;
    }

    private static ResourceLocation requireResourceLocation(String value, String selector) {
        ResourceLocation id = ResourceLocation.tryParse(value);
        if (id == null) {
            throw new IllegalArgumentException("Invalid block selector: " + selector);
        }
        return id;
    }
}

package com.hoyin1600p.cma.world;

import net.minecraft.resources.ResourceLocation;

/** Compile the bounded, read-only block scan grammar once, not per scanned position. */
public record BlockScanSelector(Kind kind, ResourceLocation id, String namespace) {
    public enum Kind { NON_AIR, EXACT, TAG, NAMESPACE }

    public static BlockScanSelector parse(String value) {
        if (value == null || value.isBlank() || value.equals("*")) {
            return new BlockScanSelector(Kind.NON_AIR, null, null);
        }
        if (value.length() > 256) throw invalid();
        if (value.endsWith(":*")) {
            String namespace = value.substring(0, value.length() - 2);
            if (!namespace.matches("[a-z0-9_.-]+")) throw invalid();
            return new BlockScanSelector(Kind.NAMESPACE, null, namespace);
        }
        boolean tag = value.startsWith("#");
        String text = tag ? value.substring(1) : value;
        ResourceLocation id = ResourceLocation.tryParse(text);
        if (id == null || id.getPath().isEmpty()) throw invalid();
        return new BlockScanSelector(tag ? Kind.TAG : Kind.EXACT, id, null);
    }

    public boolean matchesId(ResourceLocation candidate) {
        return candidate != null && switch (kind) {
            case EXACT -> id.equals(candidate);
            case NAMESPACE -> namespace.equals(candidate.getNamespace());
            default -> false; // Air and tag membership require a BlockState.
        };
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Block selector must be *, an exact block ID, #namespace:tag, or namespace:*");
    }
}

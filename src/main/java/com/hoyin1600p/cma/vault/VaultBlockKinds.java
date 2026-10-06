package com.hoyin1600p.cma.vault;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/** Fixed classification of Vault Hunters blocks of interest by registry ID; no Vault or Minecraft types. */
public final class VaultBlockKinds {
    public static final String VAULT = "the_vault";
    public static final String ISPAWNER = "ispawner";

    private static final Set<String> CAKES = Set.of("cake", "chocolate_cake", "strawberry_cake", "golden_cake");
    private static final Set<String> DOORS = Set.of("dungeon_door", "vendor_door", "treasure_door");
    private static final Set<String> VAULT_SPAWNERS = Set.of("custom_entity_spawner", "elite_spawner", "wild_spawner");
    private static final Set<String> ISPAWNER_SPAWNERS = Set.of("spawner", "survival_spawner");
    private static final Set<String> COINS = Set.of("coin_pile", "vault_bronze", "vault_silver", "vault_gold",
            "vault_platinum");

    private VaultBlockKinds() {
    }

    public enum Kind {
        CHESTS, SPAWNERS, DOORS, PYLONS, MONOLITHS, CAKES, CRATES, COINS;

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The kind of a block ID, or {@code null} when it is not a tracked Vault block. */
    public static Kind classify(String namespace, String path) {
        if (namespace == null || path == null) {
            return null;
        }
        if (namespace.equals(ISPAWNER)) {
            return ISPAWNER_SPAWNERS.contains(path) ? Kind.SPAWNERS : null;
        }
        if (!namespace.equals(VAULT)) {
            return null;
        }
        if (path.endsWith("_chest") || path.endsWith("_chest_placeable") || path.endsWith("_strongbox")
                || path.endsWith("_barrel")) {
            return Kind.CHESTS;
        }
        if (VAULT_SPAWNERS.contains(path)) {
            return Kind.SPAWNERS;
        }
        if (DOORS.contains(path)) {
            return Kind.DOORS;
        }
        if (path.equals("pylon")) {
            return Kind.PYLONS;
        }
        if (path.equals("monolith")) {
            return Kind.MONOLITHS;
        }
        if (CAKES.contains(path)) {
            return Kind.CAKES;
        }
        if (path.startsWith("vault_crate")) {
            return Kind.CRATES;
        }
        return COINS.contains(path) ? Kind.COINS : null;
    }

    public static boolean isCake(String namespace, String path) {
        return VAULT.equals(namespace) && CAKES.contains(path);
    }

    /** Parses a comma-separated kind list; blank means every kind. Unknown names are argument errors. */
    public static Set<Kind> parse(String kinds) {
        if (kinds == null || kinds.isBlank()) {
            return EnumSet.allOf(Kind.class);
        }
        EnumSet<Kind> result = EnumSet.noneOf(Kind.class);
        for (String part : kinds.split(",")) {
            String name = part.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            Kind kind = null;
            for (Kind candidate : Kind.values()) {
                if (candidate.label().equals(name)) {
                    kind = candidate;
                }
            }
            if (kind == null) {
                throw new IllegalArgumentException("Unknown vault block kind '" + part.trim()
                        + "'; use chests, spawners, doors, pylons, monoliths, cakes, crates or coins");
            }
            result.add(kind);
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("kinds lists no vault block kind");
        }
        return result;
    }
}

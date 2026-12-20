package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.edition.control.EditionAction;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The strict allowlist of bridge actions: names, typed argument schemas and factories. */
public final class ActionCatalog {
    private final Map<String, Definition> definitions;

    private ActionCatalog(Map<String, Definition> definitions) {
        this.definitions = Collections.unmodifiableMap(new LinkedHashMap<>(definitions));
    }

    public static ActionCatalog standard() {
        Builder builder = new Builder();
        StateActions.register(builder);
        CommunicationActions.register(builder);
        ViewActions.register(builder);
        WaitActions.register(builder);
        CaptureActions.register(builder);
        ClientActions.register(builder);
        KeyActions.register(builder);
        InventoryActions.register(builder);
        WorldActions.register(builder);
        WorldProbeActions.register(builder);
        ScreenActions.register(builder);
        AssertActions.register(builder);
        // Tier-1 parity with the Forge line; each area owns its own class.
        WorldScreenActions.register(builder);
        ObservationActions.register(builder);
        InputActions.register(builder);
        EntityActions.register(builder);
        NavigationActions.register(builder);
        SafeTeleportActions.register(builder);
        CheckpointActions.register(builder);
        TaskActions.register(builder);
        RecipeActions.register(builder);
        DiagnosticActions.register(builder);
        ClientSettingsActions.register(builder);
        BaritoneActions.register(builder);
        BaritoneWorldActions.registerTreeHarvest(builder);
        BenchmarkActions.register(builder);
        return builder.build();
    }

    public EditionAction create(String name, JsonObject arguments) {
        Definition definition = definitions.get(name);
        if (definition == null) {
            throw new IllegalArgumentException("Unknown action: " + name);
        }
        return definition.factory().apply(Arguments.validate(definition.schema(), arguments));
    }

    public ActionSchema schema(String name) {
        Definition definition = definitions.get(name);
        return definition == null ? null : definition.schema();
    }

    public List<ActionSchema> schemas() {
        return definitions.values().stream()
                .map(Definition::schema)
                .sorted(Comparator.comparing(ActionSchema::name))
                .toList();
    }

    public Set<String> actionNames() {
        return definitions.keySet();
    }

    public Set<String> readOnlyActions() {
        return definitions.values().stream()
                .map(Definition::schema)
                .filter(ActionSchema::readOnly)
                .map(ActionSchema::name)
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean isReadOnly(String name) {
        Definition definition = definitions.get(name);
        return definition != null && definition.schema().readOnly();
    }

    record Definition(ActionSchema schema, Function<Arguments, EditionAction> factory) {
    }

    public static final class Builder {
        private final Map<String, Definition> definitions = new LinkedHashMap<>();

        public Builder add(
                String name,
                String category,
                boolean readOnly,
                String summary,
                Function<Arguments, EditionAction> factory,
                ArgumentSchema... arguments
        ) {
            ActionSchema schema = new ActionSchema(name, category, readOnly, summary, List.of(arguments), false, "none");
            if (definitions.putIfAbsent(name, new Definition(schema, factory)) != null) {
                throw new IllegalStateException("Duplicate action " + name);
            }
            return this;
        }

        public Function<JsonObject, EditionAction> delegate(String name) {
            Definition definition = definitions.get(name);
            if (definition == null) {
                throw new IllegalStateException("Cannot delegate to unregistered action " + name);
            }
            return arguments -> definition.factory().apply(
                    Arguments.validate(definition.schema(), arguments == null ? new JsonObject() : arguments));
        }

        public ActionCatalog build() {
            return new ActionCatalog(definitions);
        }
    }
}

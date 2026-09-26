package com.hoyin1600p.cma.screen;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.network.chat.TranslatableComponent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ScreenActions {
    private static final int MAX_PARENT_SCREENS_CLOSED = 4;

    private ScreenActions() {
    }

    public static ControlAction worlds() {
        return immediate("screen_worlds", "Inspect singleplayer world entries", context -> {
            SelectWorldScreen screen = requireScreen(context, SelectWorldScreen.class);
            WorldSelectionList list = findChild(screen, WorldSelectionList.class);
            List<Map<String, Object>> entries = new ArrayList<>();
            for (int index = 0; index < list.children().size(); index++) {
                WorldSelectionList.WorldListEntry entry = list.children().get(index);
                entries.add(Map.of(
                        "index", index,
                        "name", entry.getLevelName(),
                        "folderId", folderId(entry),
                        "selected", list.getSelected() == entry
                ));
            }
            return ActionOutcome.success("Inspected singleplayer worlds", Map.of(
                    "count", entries.size(),
                    "worlds", entries
            ));
        });
    }

    public static ControlAction openWorld(String name, Integer requestedIndex) {
        return openWorld(name,requestedIndex,null);
    }
    public static ControlAction openWorld(String name, Integer requestedIndex, String folderId) {
        return immediate("screen_open_world", "Open an exact singleplayer world", context -> {
            SelectWorldScreen screen = requireScreen(context, SelectWorldScreen.class);
            WorldSelectionList list = findChild(screen, WorldSelectionList.class);
            WorldSelectionList.WorldListEntry selected = folderId==null ? selectWorld(list,name,requestedIndex) : selectFolder(list,name,requestedIndex,folderId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("index", list.children().indexOf(selected));
            data.put("name", selected.getLevelName());
            data.put("folderId",folderId(selected));
            selected.joinWorld();
            return ActionOutcome.success("Requested exact singleplayer world", data);
        });
    }

    public static ControlAction enterWorld(String name, Integer requestedIndex) {
        return enterWorld(name,requestedIndex,null);
    }
    public static ControlAction enterWorld(String name, Integer requestedIndex, String folderId) {
        return new ControlAction() {
            @Override
            public String type() {
                return "screen_enter_world";
            }

            @Override
            public String describe() {
                return "Open Singleplayer semantically and enter one exact or sole world";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsedTicks;
                    private boolean requestedWorldList;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsedTicks++;
                        if (tickContext.minecraft().player != null && tickContext.minecraft().level != null) {
                            return ActionOutcome.success("A client world is already loaded", Map.of(
                                    "alreadyLoaded", true,
                                    "elapsedTicks", elapsedTicks
                            ));
                        }

                        Screen current = tickContext.minecraft().screen;
                        if (current instanceof SelectWorldScreen worldScreen) {
                            WorldSelectionList list = findChild(worldScreen, WorldSelectionList.class);
                            if (list.children().isEmpty() && elapsedTicks < 200) {
                                return null;
                            }
                            WorldSelectionList.WorldListEntry selected = folderId==null ? selectWorldOrOnly(list,name,requestedIndex) : selectFolder(list,name,requestedIndex,folderId);
                            Map<String, Object> data = new LinkedHashMap<>();
                            data.put("index", list.children().indexOf(selected));
                            data.put("name", selected.getLevelName());
                            data.put("folderId",folderId(selected));
                            data.put("openedWorldList", requestedWorldList);
                            data.put("elapsedTicks", elapsedTicks);
                            selected.joinWorld();
                            return ActionOutcome.success("Requested singleplayer world entry", data);
                        }

                        if (!requestedWorldList) {
                            Button singleplayer = findActiveButton(current, "menu.singleplayer");
                            if (singleplayer == null) {
                                return ActionOutcome.failure("Singleplayer is not available on the current screen: "
                                        + (current == null ? "none" : current.getClass().getName()));
                            }
                            singleplayer.onPress();
                            requestedWorldList = true;
                            return null;
                        }

                        if (elapsedTicks >= 200) {
                            return ActionOutcome.failure("Timed out waiting for the singleplayer world list");
                        }
                        return null;
                    }
                };
            }
        };
    }

    public static ControlAction servers() {
        return immediate("screen_servers", "Inspect multiplayer server entries", context -> {
            JoinMultiplayerScreen screen = requireScreen(context, JoinMultiplayerScreen.class);
            ServerSelectionList list = findChild(screen, ServerSelectionList.class);
            List<Map<String, Object>> entries = new ArrayList<>();
            for (int index = 0; index < list.children().size(); index++) {
                ServerSelectionList.Entry entry = list.children().get(index);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("index", index);
                data.put("selected", list.getSelected() == entry);
                if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
                    data.put("type", "saved");
                    data.put("name", online.getServerData().name);
                    data.put("address", online.getServerData().ip);
                } else if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
                    data.put("type", "lan");
                    data.put("name", network.getServerData().getMotd());
                    data.put("address", network.getServerData().getAddress());
                } else {
                    data.put("type", "header");
                    data.put("name", entry.getNarration().getString());
                    data.put("address", "");
                }
                entries.add(data);
            }
            return ActionOutcome.success("Inspected multiplayer servers", Map.of(
                    "count", entries.size(),
                    "servers", entries
            ));
        });
    }

    public static ControlAction joinServer(String name, String address, Integer requestedIndex) {
        return immediate("screen_join_server", "Join an exact multiplayer server", context -> {
            JoinMultiplayerScreen screen = requireScreen(context, JoinMultiplayerScreen.class);
            ServerSelectionList list = findChild(screen, ServerSelectionList.class);
            ServerSelectionList.Entry selected = selectServer(list, name, address, requestedIndex);
            screen.setSelected(selected);
            screen.joinSelectedServer();
            return ActionOutcome.success("Requested exact multiplayer server", describeServer(
                    selected,
                    list.children().indexOf(selected)
            ));
        });
    }

    public static ControlAction close() {
        return new ControlAction() {
            @Override
            public String type() {
                return "screen_close";
            }

            @Override
            public String describe() {
                return "Close the current Minecraft screen and verify world control";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                Screen before = context.minecraft().screen;
                if (before == null) {
                    return tickContext -> ActionOutcome.success("No screen was open", Map.of("closed", false));
                }
                before.onClose();
                if (context.minecraft().screen == before) {
                    context.minecraft().setScreen(null);
                }
                return new ActionExecution() {
                    private int elapsedTicks;
                    private int parentsClosed;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsedTicks++;
                        Screen current = tickContext.minecraft().screen;
                        if (current == null) {
                            return ActionOutcome.success("Closed current screen", Map.of(
                                    "closed", true,
                                    "previousScreen", before.getClass().getName(),
                                    "elapsedTicks", elapsedTicks
                            ));
                        }
                        // Screens such as JEI's recipe view or nested config screens return to their parent on
                        // close. Close that chain like repeated Escape presses, within a small bound. Never answer
                        // a confirmation dialog (for example unsaved changes) on the caller's behalf.
                        if (current != before && parentsClosed < MAX_PARENT_SCREENS_CLOSED
                                && !(current instanceof net.minecraft.client.gui.screens.ConfirmScreen)) {
                            parentsClosed++;
                            current.onClose();
                            if (tickContext.minecraft().screen == current) {
                                tickContext.minecraft().setScreen(null);
                            }
                            return null;
                        }
                        if (elapsedTicks >= 10) {
                            return ActionOutcome.failure("Current screen did not close; still open: "
                                    + current.getClass().getName());
                        }
                        return null;
                    }
                };
            }
        };
    }

    private static String folderId(WorldSelectionList.WorldListEntry entry) {
        return ((com.hoyin1600p.cma.mixin.WorldListEntryAccessor)(Object)entry).cma$summary().getLevelId();
    }
    private static WorldSelectionList.WorldListEntry selectFolder(WorldSelectionList list,String name,Integer index,String folder) {
        if (folder.isBlank() || name!=null && !name.isBlank() || index!=null) throw new IllegalArgumentException("Specify folderId alone, not a display name or index");
        var matches=list.children().stream().filter(entry -> folderId(entry).equals(folder)).toList();
        if(matches.size()!=1) throw new IllegalArgumentException("Expected one exact world folderId, found "+matches.size());
        return matches.get(0);
    }

    private static WorldSelectionList.WorldListEntry selectWorld(
            WorldSelectionList list,
            String name,
            Integer requestedIndex
    ) {
        if (requestedIndex != null) {
            if (requestedIndex < 0 || requestedIndex >= list.children().size()) {
                throw new IllegalArgumentException("World index is outside the current list: " + requestedIndex);
            }
            return list.children().get(requestedIndex);
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("World name or index is required");
        }
        List<WorldSelectionList.WorldListEntry> matches = list.children().stream()
                .filter(entry -> entry.getLevelName().equalsIgnoreCase(name))
                .toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("Expected one exact world named '" + name + "', found " + matches.size());
        }
        return matches.get(0);
    }

    private static WorldSelectionList.WorldListEntry selectWorldOrOnly(
            WorldSelectionList list,
            String name,
            Integer requestedIndex
    ) {
        if ((name == null || name.isBlank()) && requestedIndex == null) {
            if (list.children().size() != 1) {
                throw new IllegalArgumentException("World name or index is required when the list contains "
                        + list.children().size() + " entries");
            }
            return list.children().get(0);
        }
        return selectWorld(list, name, requestedIndex);
    }

    private static Button findActiveButton(Screen screen, String translationKey) {
        if (screen == null) {
            return null;
        }
        String expected = new TranslatableComponent(translationKey).getString();
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.visible && button.active && button.getMessage().getString().equals(expected))
                .findFirst()
                .orElse(null);
    }

    private static ServerSelectionList.Entry selectServer(
            ServerSelectionList list,
            String name,
            String address,
            Integer requestedIndex
    ) {
        if (requestedIndex != null) {
            if (requestedIndex < 0 || requestedIndex >= list.children().size()) {
                throw new IllegalArgumentException("Server index is outside the current list: " + requestedIndex);
            }
            ServerSelectionList.Entry entry = list.children().get(requestedIndex);
            if (entry instanceof ServerSelectionList.LANHeader) {
                throw new IllegalArgumentException("The selected index is a LAN header, not a server");
            }
            return entry;
        }
        List<ServerSelectionList.Entry> matches = list.children().stream().filter(entry -> {
            if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
                boolean nameMatches = name != null && !name.isBlank() && online.getServerData().name.equalsIgnoreCase(name);
                boolean addressMatches = address != null && !address.isBlank() && online.getServerData().ip.equalsIgnoreCase(address);
                return nameMatches || addressMatches;
            }
            if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
                boolean nameMatches = name != null && !name.isBlank() && network.getServerData().getMotd().equalsIgnoreCase(name);
                boolean addressMatches = address != null && !address.isBlank() && network.getServerData().getAddress().equalsIgnoreCase(address);
                return nameMatches || addressMatches;
            }
            return false;
        }).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("Expected one exact matching server, found " + matches.size());
        }
        return matches.get(0);
    }

    private static Map<String, Object> describeServer(ServerSelectionList.Entry entry, int index) {
        if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
            return Map.of("index", index, "type", "saved", "name", online.getServerData().name,
                    "address", online.getServerData().ip);
        }
        if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
            return Map.of("index", index, "type", "lan", "name", network.getServerData().getMotd(),
                    "address", network.getServerData().getAddress());
        }
        return Map.of("index", index, "type", "unknown", "name", "", "address", "");
    }

    private static <T extends Screen> T requireScreen(ControlContext context, Class<T> type) {
        Screen current = context.minecraft().screen;
        if (!type.isInstance(current)) {
            throw new IllegalStateException("Expected " + type.getSimpleName() + ", found "
                    + (current == null ? "none" : current.getClass().getName()));
        }
        return type.cast(current);
    }

    private static <T extends GuiEventListener> T findChild(Screen screen, Class<T> type) {
        return screen.children().stream()
                .filter(type::isInstance)
                .map(type::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unable to find " + type.getSimpleName()));
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context);
    }
}

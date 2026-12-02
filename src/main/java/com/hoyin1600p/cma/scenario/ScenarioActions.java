package com.hoyin1600p.cma.scenario;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.observation.WidgetLabels;
import com.hoyin1600p.cma.state.IncidentSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;

import java.util.Locale;
import java.util.Map;

public final class ScenarioActions {
    private ScenarioActions() {
    }

    public static ControlAction waitForWorld(int timeoutTicks) {
        int timeout = boundedTimeout(timeoutTicks);
        return ticking("wait_world", "Wait for a client world and player", new TickOperation() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ControlContext context) {
                if (context.minecraft().level != null && context.minecraft().player != null) {
                    return ActionOutcome.success("Client world is ready", Map.of("elapsedTicks", elapsed));
                }
                // a refused or lost connection does not turn into a world; say so instead of waiting out the timeout
                String disconnect = IncidentSampler.disconnectText(context.minecraft().screen);
                if (!disconnect.isEmpty()) {
                    return new ActionOutcome(false, "Disconnected instead of reaching a world: " + disconnect,
                            Map.of("elapsedTicks", elapsed, "disconnect", disconnect));
                }
                if (elapsed++ >= timeout) {
                    return ActionOutcome.failure("Timed out waiting for a client world");
                }
                return null;
            }
        });
    }

    public static ControlAction waitForScreen(String contains, int timeoutTicks) {
        int timeout = boundedTimeout(timeoutTicks);
        String expected = contains == null ? "" : contains.toLowerCase(Locale.ROOT);
        return ticking("wait_screen", "Wait for screen containing " + contains, new TickOperation() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ControlContext context) {
                String screen = screenDescription(context.minecraft()).toLowerCase(Locale.ROOT);
                if (screen.contains(expected)) {
                    return ActionOutcome.success("Expected screen is open", Map.of("screen", screen, "elapsedTicks", elapsed));
                }
                if (elapsed++ >= timeout) {
                    return ActionOutcome.failure("Timed out waiting for screen containing " + contains);
                }
                return null;
            }
        });
    }

    public static ControlAction waitForStableFrames(double maximumMilliseconds, int consecutiveFrames, int timeoutTicks) {
        double maximum = Math.max(1.0D, Math.min(maximumMilliseconds, 1000.0D));
        int required = Math.max(1, Math.min(consecutiveFrames, 1200));
        int timeout = boundedTimeout(timeoutTicks);
        return ticking("wait_stable_frames", "Wait for " + required + " stable frames", new TickOperation() {
            private int elapsed;
            private int stable;

            @Override
            public ActionOutcome tick(ControlContext context) {
                double frame = CodexMinecraftAugment.frameMonitor().lastFrameMilliseconds();
                stable = frame > 0.0D && frame <= maximum ? stable + 1 : 0;
                if (stable >= required) {
                    return ActionOutcome.success("Frame time stabilized", Map.of(
                            "maximumMilliseconds", maximum,
                            "consecutiveFrames", stable,
                            "elapsedTicks", elapsed
                    ));
                }
                if (elapsed++ >= timeout) {
                    return ActionOutcome.failure("Timed out waiting for stable frame times");
                }
                return null;
            }
        });
    }

    public static ControlAction assertModLoaded(String modId, boolean expected) {
        return immediate("assert_mod", "Assert mod " + modId + " loaded=" + expected, context -> {
            boolean actual = ModList.get().isLoaded(modId);
            return actual == expected
                    ? ActionOutcome.success("Mod assertion passed", Map.of("modId", modId, "loaded", actual))
                    : ActionOutcome.failure("Expected mod " + modId + " loaded=" + expected + " but was " + actual);
        });
    }

    public static ControlAction assertShaderEnabled(boolean expected) {
        return immediate("assert_shader", "Assert shaders enabled=" + expected, context -> {
            Map<String, Object> status = CodexMinecraftAugment.diagnostics().renderStack().shaderStatus();
            boolean actual = Boolean.TRUE.equals(status.get("enabled"));
            return actual == expected
                    ? ActionOutcome.success("Shader assertion passed", status)
                    : ActionOutcome.failure("Expected shaders enabled=" + expected + " but status was " + status);
        });
    }

    public static ControlAction assertDistantHorizonsEnabled(boolean expected) {
        return immediate("assert_dh", "Assert Distant Horizons enabled=" + expected, context -> {
            Map<String, Object> status = CodexMinecraftAugment.diagnostics().renderStack().distantHorizonsStatus();
            boolean actual = Boolean.TRUE.equals(status.get("renderingEnabled"));
            return actual == expected
                    ? ActionOutcome.success("Distant Horizons assertion passed", status)
                    : ActionOutcome.failure("Expected Distant Horizons enabled=" + expected + " but status was " + status);
        });
    }

    public static ControlAction assertDimension(String expected) {
        return immediate("assert_dimension", "Assert dimension " + expected, context -> {
            String actual = context.minecraft().level == null
                    ? "none"
                    : context.minecraft().level.dimension().location().toString();
            return actual.equals(expected)
                    ? ActionOutcome.success("Dimension assertion passed", Map.of("dimension", actual))
                    : ActionOutcome.failure("Expected dimension " + expected + " but was " + actual);
        });
    }

    public static ControlAction assertScreen(String contains) {
        return immediate("assert_screen", "Assert screen contains " + contains, context -> {
            String actual = screenDescription(context.minecraft());
            return actual.toLowerCase(Locale.ROOT).contains(contains.toLowerCase(Locale.ROOT))
                    ? ActionOutcome.success("Screen assertion passed", Map.of("screen", actual))
                    : ActionOutcome.failure("Expected screen containing " + contains + " but was " + actual);
        });
    }

    public static ControlAction assertNoFrozenFrame() {
        return immediate("assert_not_frozen", "Assert no frozen-frame evidence", context -> {
            Object count = CodexMinecraftAugment.diagnostics().snapshot(context.minecraft())
                    .get("possibleFrozenObservations");
            boolean clear = count instanceof Number number && number.intValue() < 2;
            return clear
                    ? ActionOutcome.success("No frozen-frame evidence was detected")
                    : ActionOutcome.failure("Frozen-frame detector count is " + count);
        });
    }

    private static int boundedTimeout(int ticks) {
        return Math.max(1, Math.min(ticks, 144000));
    }

    private static String screenDescription(Minecraft minecraft) {
        if (minecraft.screen == null) {
            return "none";
        }
        return formatScreenDescription(minecraft.screen.getClass().getName(), minecraft.screen.getTitle());
    }

    static String formatScreenDescription(String className, Component title) {
        return className + ":" + WidgetLabels.text(title);
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new BasicAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    private static ControlAction ticking(String type, String description, TickOperation operation) {
        return new BasicAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return operation::tick;
            }
        };
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context) throws Exception;
    }

    private interface TickOperation {
        ActionOutcome tick(ControlContext context) throws Exception;
    }

    private abstract static class BasicAction implements ControlAction {
        private final String type;
        private final String description;

        private BasicAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public String describe() {
            return description;
        }
    }
}

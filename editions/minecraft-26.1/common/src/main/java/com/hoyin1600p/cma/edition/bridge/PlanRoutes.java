package com.hoyin1600p.cma.edition.bridge;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.edition.plan.PlanDefinition;
import com.hoyin1600p.cma.edition.plan.PlanEventLog;
import com.hoyin1600p.cma.edition.plan.PlanService;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.hoyin1600p.cma.edition.bridge.LoopbackBridge.*;

/** Native plan execution endpoints (/v1/plans...). Called from {@link LoopbackBridge} routing. */
final class PlanRoutes {
    private PlanRoutes() {
    }

    static HttpResponse handle(LoopbackBridge bridge, HttpRequest request, String edition) throws HttpFailure {
        PlanService plans = bridge.requirePlans();
        if (request.path().equals("/v1/plans")) {
            if (request.method().equals("POST")) {
                return submit(bridge, plans, request.body(), edition);
            }
            if (request.method().equals("GET")) {
                Map<String, String> parameters = queryParameters(request.query(), Set.of("limit"));
                int limit = integerParameter(parameters, "limit", 32, 1, 256);
                return json(200, Map.of("protocolVersion", PROTOCOL_VERSION,
                        "plans", plans.recent(limit), "capabilities", plans.capabilities()));
            }
            throw new HttpFailure(405, "Plan collection requires GET or POST");
        }

        String relative = request.path().substring("/v1/plans/".length());
        boolean eventsRoute = relative.endsWith("/events");
        boolean cancelRoute = relative.endsWith("/cancel");
        String idText = eventsRoute ? relative.substring(0, relative.length() - "/events".length())
                : cancelRoute ? relative.substring(0, relative.length() - "/cancel".length()) : relative;
        UUID planId;
        try {
            planId = UUID.fromString(idText);
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Invalid plan UUID");
        }
        if (eventsRoute) {
            if (!request.method().equals("GET")) throw new HttpFailure(405, "Plan events require GET");
            Map<String, String> parameters = queryParameters(request.query(),
                    Set.of("after", "afterSequence", "limit", "waitMillis"));
            if (parameters.containsKey("after") && parameters.containsKey("afterSequence")) {
                throw new HttpFailure(400, "Specify only one of after and afterSequence");
            }
            String cursor = parameters.containsKey("afterSequence") ? "afterSequence" : "after";
            long after = longParameter(parameters, cursor, 0L, 0L, Long.MAX_VALUE);
            int limit = integerParameter(parameters, "limit", 64, 1, 512);
            int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, bridge.settings().maxEventWaitMillis());
            PlanEventLog.EventBatch batch = plans.events(planId, after, limit, waitMillis)
                    .orElseThrow(() -> new HttpFailure(404, "Unknown planId"));
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "planId", planId.toString(),
                    "oldestSequence", batch.oldestSequence(), "latestSequence", batch.latestSequence(),
                    "truncated", batch.truncated(), "events", batch.events()));
        }
        if (cancelRoute) {
            if (!request.method().equals("POST")) throw new HttpFailure(405, "Plan cancellation requires POST");
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "planId", planId.toString(),
                    "cancellationAccepted", plans.cancel(planId)));
        }
        if (!request.method().equals("GET")) throw new HttpFailure(405, "Plan lookup requires GET");
        Map<String, String> parameters = queryParameters(request.query(), Set.of("waitMillis"));
        int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, bridge.settings().maxEventWaitMillis());
        PlanService.Snapshot snapshot = plans.awaitSnapshot(planId, waitMillis)
                .orElseThrow(() -> new HttpFailure(404, "Unknown planId"));
        return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "plan", snapshot));
    }

    private static HttpResponse submit(LoopbackBridge bridge, PlanService plans, String body, String edition)
            throws HttpFailure {
        if (body.getBytes(StandardCharsets.UTF_8).length > Math.min(65536, bridge.settings().maxRequestBytes())) {
            throw new HttpFailure(413, "Native plan request exceeds the 64 KiB request limit");
        }
        JsonObject request = parseObject(body);
        if (request.has("leaseToken")) {
            throw new HttpFailure(400, "leaseToken is not supported by the " + edition + " edition");
        }
        rejectUnknownFields(request, Set.of("protocolVersion", "planId", "plan"));
        int version = requiredInt(request, "protocolVersion");
        if (version != PROTOCOL_VERSION) throw new HttpFailure(400, "Unsupported protocolVersion: " + version);
        UUID planId = requiredUuid(request, "planId");
        JsonObject planObject = request.has("plan") ? requireObject(request.get("plan"), "plan") : new JsonObject();
        synchronized (bridge) {
            long epoch = bridge.authorizationEpoch();
            bridge.checkPlanAdmission();
            try {
                PlanDefinition definition = PlanDefinition.parse(planObject);
                PlanService.Submission submission = plans.submit(planId, definition, planObject.toString(),
                        () -> bridge.mutationAuthorized(epoch));
                return json(202, Map.of("protocolVersion", PROTOCOL_VERSION, "accepted", true,
                        "idempotentReplay", submission.idempotentReplay(), "plan", submission.snapshot()));
            } catch (PlanService.PlanConflictException | PlanService.PlanBusyException exception) {
                throw new HttpFailure(409, exception.getMessage());
            } catch (RuntimeException exception) {
                throw new HttpFailure(400, invalidArgumentsMessage("plan", exception));
            }
        }
    }
}

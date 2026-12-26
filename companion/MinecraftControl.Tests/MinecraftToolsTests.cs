using System.Text.Json;
using System.Text.Json.Nodes;

namespace MinecraftControl.Tests;

internal static class MinecraftToolsTests {
    private static readonly IReadOnlyDictionary<string, (bool ReadOnly, bool Destructive, bool Idempotent, bool OpenWorld)> ExpectedHints =
        new Dictionary<string, (bool, bool, bool, bool)> {
            ["minecraft_instances"] = (true, false, true, false),
            ["minecraft_attach"] = (false, false, false, false),
            ["minecraft_observe"] = (false, false, false, false),
            ["minecraft_schema"] = (false, false, false, false),
            ["minecraft_act"] = (false, true, false, true),
            ["minecraft_run"] = (false, true, false, true),
            ["minecraft_wait"] = (false, false, false, false),
            ["minecraft_stop"] = (false, true, false, false),
            ["minecraft_report_gap"] = (false, false, false, false),
            ["minecraft_desktop_handoff"] = (false, true, false, false),
            ["minecraft_detach"] = (false, true, false, false),
        };

    public static async Task VerifyAllToolsAndRemainingContracts(
        JsonArray tools,
        Func<string, JsonObject, Task<JsonObject>> callTool,
        Func<JsonObject, JsonObject> reply,
        Func<JsonObject, bool> isError,
        string instanceKey,
        Func<bool> isOwned,
        Action<bool, string> check) {
        check(tools.Count == ExpectedHints.Count, $"MCP tools/list exposes all {ExpectedHints.Count} companion tools");
        foreach(var (name, expected) in ExpectedHints) {
            var tool = tools.SingleOrDefault(t => t?["name"]?.ToString() == name)?.AsObject();
            check(tool != null, $"MCP tool {name} is registered");
            string? description = tool!["description"]?.ToString();
            check(!string.IsNullOrWhiteSpace(description), $"MCP tool {name} has a non-empty description");
            var annotations = tool["annotations"] as JsonObject;
            check(annotations != null, $"MCP tool {name} exposes annotations object");
            check(HasExactBool(annotations!, "readOnlyHint", expected.ReadOnly)
                && HasExactBool(annotations!, "destructiveHint", expected.Destructive)
                && HasExactBool(annotations!, "idempotentHint", expected.Idempotent)
                && HasExactBool(annotations!, "openWorldHint", expected.OpenWorld),
                $"MCP tool {name} declares explicit boolean readOnly/destructive/idempotent/openWorld hints");
        }

        // Exercise remaining companion tools: minecraft_schema, minecraft_report_gap, minecraft_stop, minecraft_desktop_handoff.
        var attachOne = reply(await callTool("minecraft_attach", new JsonObject {
            ["instanceKey"] = instanceKey,
            ["purpose"] = "companion tool contract tests",
            ["mode"] = "background-functional",
        }));
        string sessionOne = attachOne["result"]?["sessionId"]?.ToString() ?? throw new Exception(attachOne.ToJsonString());

        var schemaFound = await callTool("minecraft_schema", new JsonObject { ["sessionId"] = sessionOne, ["action"] = "look" });
        var schemaFoundReply = reply(schemaFound)["result"];
        check(!isError(schemaFound) && schemaFoundReply?["schema"]?["name"]?.ToString() == "look",
            "MCP minecraft_schema returns cached schema for known action");

        var schemaMissing = await callTool("minecraft_schema", new JsonObject { ["sessionId"] = sessionOne, ["action"] = "no.such.action" });
        check(isError(schemaMissing) && reply(schemaMissing)["result"]?["status"]?.ToString() == "NEEDS_ATTENTION",
            "MCP minecraft_schema records gap for missing action");

        var gapCall = await callTool("minecraft_report_gap", new JsonObject {
            ["sessionId"] = sessionOne,
            ["expected"] = "supported test capability",
            ["actual"] = "missing in isolated test",
            ["attemptedRoute"] = "minecraft_schema",
        });
        check(!isError(gapCall) && reply(gapCall)["result"]?["filed"]?.GetValue<bool>() == true,
            "MCP minecraft_report_gap files private gap report");

        var stopCall = await callTool("minecraft_stop", new JsonObject { ["sessionId"] = sessionOne });
        var stopReply = reply(stopCall)["result"];
        check(!isError(stopCall) && stopReply?["cleanupComplete"]?.GetValue<bool>() == true
            && stopReply["status"]?.ToString() == "RELEASED" && !isOwned(),
            "MCP minecraft_stop releases ownership and verifies cleanup");

        var detachOne = reply(await callTool("minecraft_detach", new JsonObject { ["sessionId"] = sessionOne, ["gapReview"] = "reported" }));
        check(detachOne["result"]?["status"]?.ToString() == "RELEASED" && !isOwned(),
            "MCP detach closes stopped session after reported gaps");

        var attachTwo = reply(await callTool("minecraft_attach", new JsonObject {
            ["instanceKey"] = instanceKey,
            ["purpose"] = "desktop handoff contract test",
            ["mode"] = "background-functional",
        }));
        string sessionTwo = attachTwo["result"]?["sessionId"]?.ToString() ?? throw new Exception(attachTwo.ToJsonString());

        var handoffCall = await callTool("minecraft_desktop_handoff", new JsonObject {
            ["sessionId"] = sessionTwo,
            ["expected"] = "background action completion",
            ["reason"] = "isolated handoff contract verification",
            ["operation"] = "verify proposal only",
        });
        var handoffReply = reply(handoffCall)["result"];
        check(!isError(handoffCall) && handoffReply?["status"]?.ToString() == "awaiting_scoped_user_authority"
            && handoffReply["pcControlPerformed"]?.GetValue<bool>() == false && !isOwned(),
            "MCP minecraft_desktop_handoff releases ownership and returns non-executing proposal");

        var detachTwo = reply(await callTool("minecraft_detach", new JsonObject { ["sessionId"] = sessionTwo, ["gapReview"] = "reported" }));
        check(detachTwo["result"]?["status"]?.ToString() == "RELEASED" && !isOwned(),
            "MCP detach closes handoff session cleanly");
    }

    private static bool HasExactBool(JsonObject annotations, string key, bool expected) {
        if(!annotations.TryGetPropertyValue(key, out var node) || node is not JsonValue value) return false;
        var kind = value.GetValueKind();
        if(kind is not (JsonValueKind.True or JsonValueKind.False)) return false;
        return value.GetValue<bool>() == expected;
    }
}

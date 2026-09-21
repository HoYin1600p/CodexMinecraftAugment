using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MinecraftControl;

public sealed class PrivateStore {
    public string Root { get; }
    public string PipeName { get; }
    public PrivateStore(string root) {
        Root=Path.GetFullPath(root);
        CheckPath(Root);
        var marker=ReadJson(Path.Combine(Root,"workspace-identity.json"));
        if(marker["repositoryName"]?.ToString()!="CodexMinecraftAugment" ||
           marker["remoteIdentity"]?.ToString()!="https://github.com/HoYin1600p/CodexMinecraftAugment" ||
           !Regex.IsMatch(marker["normalizedGitRootSha256"]?.ToString()??"", "^[a-fA-F0-9]{64}$"))
            throw new InvalidOperationException("CMA shadow workspace identity mismatch");
        string user=System.Security.Principal.WindowsIdentity.GetCurrent().User?.Value??throw new InvalidOperationException("Windows user identity unavailable");
        PipeName="cma-minecraft-control-v1-"+Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(user+"\n"+Root.ToLowerInvariant())))[..24];
    }
    public static void CheckPath(string path) {
        for(var current=Path.GetFullPath(path);!string.IsNullOrEmpty(current);current=Path.GetDirectoryName(current)) {
            if((File.Exists(current)||Directory.Exists(current)) && (File.GetAttributes(current)&FileAttributes.ReparsePoint)!=0)
                throw new InvalidOperationException("Private paths cannot traverse junctions or symlinks");
            if(Directory.Exists(Path.Combine(current,".git")) || File.Exists(Path.Combine(current,".git")))
                throw new InvalidOperationException("Private evidence cannot be stored in a source repository");
        }
    }
    public string PathInside(params string[] pieces) {
        var path=Path.GetFullPath(Path.Combine([Root,..pieces]));
        if(!path.StartsWith(Root+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase)) throw new InvalidOperationException("Private path escaped workspace");
        CheckPath(path); return path;
    }
    public static JsonObject ReadJson(string path) {
        if(new FileInfo(path).Length>1_048_576) throw new InvalidOperationException("Oversized registry file");
        return JsonNode.Parse(File.ReadAllText(path))?.AsObject() ?? throw new InvalidOperationException("Invalid registry file");
    }
    public void Event(string session,string kind,object data) {
        if(!Guid.TryParse(session,out _)) throw new ArgumentException("Invalid evidence session");
        var path=PathInside("logs","minecraft-control",session,"events.jsonl");
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var json=JsonSerializer.Serialize(new { schemaVersion=1, timestampUtc=DateTimeOffset.UtcNow, sessionId=session, type=kind, data });
        lock(this) File.AppendAllText(path,json+"\n",new UTF8Encoding(false));
    }
    public JsonObject Gap(string session,string purpose,string expected,string actual,string route,string category="failure") {
        var id=Guid.NewGuid().ToString();
        var record=new JsonObject {
            ["schemaVersion"]=1,["id"]=id,["type"]="workflow_gap",["timestamp"]=DateTimeOffset.UtcNow.ToString("O"),
            ["status"]="unreviewed",["private"]=true,["evidenceSession"]=session,["agent"]="minecraft-control-companion",
            ["task"]=purpose,["phase"]="in-client",["category"]=category,["expected"]=expected,["actual"]=actual,
            ["attemptedRoutes"]=new JsonArray(route),["cmaVersion"]="live-capability-negotiated",
            ["repositorySkillVersion"]="runtime",["updateStatus"]="agent-startup-check-required",
            ["windowsControl"]="not-used",["workaround"]="",["suggestedCapability"]="",["relatedReportId"]="",
            ["evidenceReferences"]=new JsonArray("minecraft-control/"+session),["upstreamClassification"]="not-established"
        };
        string json=record.ToJsonString();
        if(json.Length>60000 || Regex.IsMatch(json,@"(?i)(bearer\s+\S+|(?:password|bridge-token|credential)\s*[=:]\s*\S+)"))
            throw new InvalidOperationException("Report is oversized or contains credential-like content");
        var path=PathInside("logs","workflow-gaps",session,id+".json");
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        using(var stream=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.None)) {
            stream.Write(Encoding.UTF8.GetBytes(json)); stream.Flush(true);
        }
        if(ReadJson(path).ToJsonString()!=json) throw new IOException("Gap report read-back failed");
        Event(session,"gap_report",new {id,category});
        return new JsonObject {["filed"]=true,["id"]=id,["private"]=true,["evidenceSession"]=session};
    }
}

using System.Diagnostics;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MinecraftControl;

public sealed record Instance(string Key,string Name,string GameRoot,string Runtime,int Pid,DateTimeOffset Started,JsonObject Registry);
public sealed class BridgeFailure(int status):Exception("CMA bridge rejected the request (HTTP "+status+")") { public int Status {get;}=status; }
public sealed class BridgeClient:IDisposable {
    private readonly HttpClient http;
    public Instance Instance {get;}
    public string Boot {get;private set;}="";
    public string? LastImageFrameId {get;private set;}
    public BridgeClient(Instance instance) {
        Instance=instance;
        var address=instance.Registry["bridge"]?["address"]?.ToString()??"";
        if(!Regex.IsMatch(address,@"^127\.0\.0\.1:[0-9]{1,5}$") || !Uri.TryCreate("http://"+address,UriKind.Absolute,out var uri) || uri.Port<1)
            throw new InvalidOperationException("Registry does not contain a loopback bridge endpoint");
        string expected=Path.GetFullPath(Path.Combine(instance.GameRoot,"config","cma","bridge-token.txt"));
        string tokenPath=Path.GetFullPath(instance.Registry["bridge"]?["tokenPath"]?.ToString()??"");
        if(!string.Equals(expected,tokenPath,StringComparison.OrdinalIgnoreCase)) throw new InvalidOperationException("Unexpected bridge token location");
        // Game directories may be user-managed, but a credential itself must not be redirected.
        if((File.GetAttributes(tokenPath)&FileAttributes.ReparsePoint)!=0 || new FileInfo(tokenPath).Length>4096) throw new InvalidOperationException("Unsafe bridge credential file");
        var token=File.ReadAllText(tokenPath).Trim();
        http=new HttpClient(new SocketsHttpHandler {UseProxy=false,AllowAutoRedirect=false,MaxConnectionsPerServer=4}) {BaseAddress=uri,Timeout=TimeSpan.FromSeconds(35)};
        http.DefaultRequestHeaders.Authorization=new AuthenticationHeaderValue("Bearer",token);
    }
    public static List<Instance> Discover(PrivateStore store) {
        string root=store.PathInside("logs","client-runtime","instances");
        if(!Directory.Exists(root)) return [];
        List<Instance> result=[];
        foreach(var dir in Directory.EnumerateDirectories(root).Take(256)) {
            string key=Path.GetFileName(dir);
            if(!Regex.IsMatch(key,"^[a-f0-9]{64}$")) continue;
            try {
                string path=store.PathInside("logs","client-runtime","instances",key,"runtime","bridge-instance.json");
                if(!File.Exists(path)) continue;
                var registry=PrivateStore.ReadJson(path);
                string runtime=registry["runtimeDirectory"]?.ToString()??"";
                if(!string.Equals(Path.GetFullPath(runtime),dir,StringComparison.OrdinalIgnoreCase)) continue;
                DateTimeOffset.TryParse(registry["processStartedAt"]?.ToString(),out var started);
                result.Add(new Instance(key,registry["instanceId"]?.ToString()??key,registry["gameRoot"]!.ToString(),runtime,
                    registry["processId"]!.GetValue<int>(),started,registry));
            } catch(Exception ex) when(ex is IOException or ArgumentException or InvalidOperationException or System.Text.Json.JsonException) { /* corrupt entries are not attachment candidates */ }
        }
        return result;
    }
    public bool ProcessMatches() {
        try {
            using var process=Process.GetProcessById(Instance.Pid);
            return !process.HasExited && Instance.Started!=default && Math.Abs((process.StartTime.ToUniversalTime()-Instance.Started.UtcDateTime).TotalMilliseconds)<100;
        } catch {return false;}
    }
    public async Task<JsonObject> Json(string path,JsonObject? body=null,CancellationToken ct=default) {
        if(!path.StartsWith("/v1/",StringComparison.Ordinal) || path.Contains("..")) throw new InvalidOperationException("Invalid bridge path");
        using var request=new HttpRequestMessage(body==null?HttpMethod.Get:HttpMethod.Post,path);
        if(body!=null) request.Content=new StringContent(body.ToJsonString(),Encoding.UTF8,"application/json");
        using var response=await http.SendAsync(request,HttpCompletionOption.ResponseHeadersRead,ct);
        if(!response.IsSuccessStatusCode) throw new BridgeFailure((int)response.StatusCode);
        return JsonNode.Parse(await ReadBounded(response,2_097_152,ct))?.AsObject()??throw new IOException("Invalid bridge response");
    }
    public async Task<byte[]> Image(string category,string filename,CancellationToken ct=default) {
        if(category is not ("screenshots" or "observations") || !Regex.IsMatch(filename,@"^[A-Za-z0-9._-]+\.(png|jpg|jpeg)$") || filename.Contains("..")) throw new ArgumentException("Invalid image artifact");
        string route;
        if(category=="observations" && filename=="latest.jpg") route="/v1/observations/latest/image";
        else {
            var listing=await Json("/v1/artifacts?category="+category+"&limit=512",ct:ct);
            var matches=listing["artifacts"]!.AsArray().Where(a=>a?["relativePath"]?.ToString()==filename).ToArray();
            if(matches.Length!=1) throw new InvalidOperationException("Exact image is not in the approved artifact index");
            string id=matches[0]!["id"]!.ToString();
            if(!Regex.IsMatch(id,"^[A-F0-9]{64}$")) throw new IOException("Invalid indexed artifact identity");
            route="/v1/artifacts/"+id;
        }
        using var response=await http.GetAsync(route,HttpCompletionOption.ResponseHeadersRead,ct);
        if(!response.IsSuccessStatusCode) throw new BridgeFailure((int)response.StatusCode);
        LastImageFrameId=null;
        var bytes=await ReadBounded(response,16_777_216,ct);
        if(response.Headers.TryGetValues("X-CMA-Image-SHA256",out var hashes) && !Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(bytes)).Equals(hashes.Single(),StringComparison.OrdinalIgnoreCase)) throw new IOException("Image integrity verification failed");
        _=ImageMime(bytes);
        // Only a verified image may publish its frame ID for correlation.
        LastImageFrameId=response.Headers.TryGetValues("X-CMA-Frame-ID",out var frames)?frames.Single():null;
        return bytes;
    }
    public static string ImageMime(byte[] bytes) {
        if(bytes.Length>=8 && bytes.AsSpan(0,8).SequenceEqual(new byte[]{137,80,78,71,13,10,26,10})) return "image/png";
        if(bytes.Length>=3 && bytes[0]==255 && bytes[1]==216 && bytes[2]==255) return "image/jpeg";
        throw new IOException("Artifact is not a supported PNG/JPEG image");
    }
    private static async Task<byte[]> ReadBounded(HttpResponseMessage response,int limit,CancellationToken ct) {
        if(response.Content.Headers.ContentLength>limit) throw new IOException("Bridge response exceeds limit");
        using var source=await response.Content.ReadAsStreamAsync(ct); using var output=new MemoryStream();
        byte[] buffer=new byte[16384]; int count;
        while((count=await source.ReadAsync(buffer,ct))!=0) {if(output.Length+count>limit) throw new IOException("Bridge response exceeds limit"); await output.WriteAsync(buffer.AsMemory(0,count),ct);}
        return output.ToArray();
    }
    public async Task<JsonObject> Verify(CancellationToken ct=default) {
        if(!ProcessMatches()) throw new InvalidOperationException("Client process identity changed; attach again");
        var state=await Json("/v1/control",ct:ct);
        if(state["supported"]?.GetValue<bool>()!=true || state["processId"]?.GetValue<int>()!=Instance.Pid ||
           !DateTimeOffset.TryParse(state["processStartedAt"]?.ToString(),out var start) || start!=Instance.Started)
            throw new InvalidOperationException("Client ownership protocol or process identity is unavailable");
        var boot=state["bootId"]?.ToString()??"";
        if(!Guid.TryParse(boot,out _) || Boot.Length>0 && Boot!=boot) throw new InvalidOperationException("Client boot identity changed");
        Boot=boot; return state;
    }
    public void Dispose()=>http.Dispose();
}

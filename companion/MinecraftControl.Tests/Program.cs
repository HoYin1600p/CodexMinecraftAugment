using MinecraftControl;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;

// Isolated contract tests: no game, OS input, network outside loopback, or active evidence singleton.
if(args.Length!=1) throw new ArgumentException("Supply an external test-output directory");
string fixture=Path.Combine(Path.GetFullPath(args[0]),"companion-tests-"+Guid.NewGuid());
PrivateStore.CheckPath(fixture);Directory.CreateDirectory(fixture);
File.WriteAllText(Path.Combine(fixture,"workspace-identity.json"),new JsonObject {
    ["repositoryName"]="CodexMinecraftAugment",["remoteIdentity"]="https://github.com/HoYin1600p/CodexMinecraftAugment",["normalizedGitRootSha256"]=new string('0',64)
}.ToJsonString());
var store=new PrivateStore(fixture);
int passed=0;
void Check(bool condition,string name) {if(!condition)throw new Exception("FAIL "+name);Console.WriteLine("PASS "+name);passed++;}
try {store.PathInside("..","escape");throw new Exception("Traversal accepted");}catch(InvalidOperationException) {Check(true,"shadow traversal rejected");}
var report=store.Gap(Guid.NewGuid().ToString(),"isolated test","expected result","unavailable","mock");Check(report["filed"]!.GetValue<bool>(),"private report read-back");
using(var message=new MemoryStream()) {
    using var gate=new SemaphoreSlim(1);await PipeFraming.Write(message,new JsonObject {["value"]="hello"},gate,default);message.Position=0;
    Check((await PipeFraming.Read(message,default))["value"]!.ToString()=="hello","framed IPC roundtrip");
}
try {await PipeFraming.Read(new MemoryStream(new byte[]{255,255,255,127}),default);throw new Exception("Oversize accepted");}catch(IOException) {Check(true,"oversized IPC rejected before allocation");}
await using var fake=new FakeBridge();
string key=new string('a',64),runtime=store.PathInside("logs","client-runtime","instances",key),game=store.PathInside("temp","game");
Directory.CreateDirectory(Path.Combine(runtime,"runtime"));Directory.CreateDirectory(Path.Combine(game,"config","cma"));
File.WriteAllText(Path.Combine(game,"config","cma","bridge-token.txt"),"test-only-authentication");
File.WriteAllText(Path.Combine(runtime,"runtime","bridge-instance.json"),new JsonObject {
    ["instanceId"]="mock-client",["runtimeDirectory"]=runtime,["gameRoot"]=game,["processActive"]=true,["processId"]=Environment.ProcessId,
    ["processStartedAt"]=fake.Start.ToString("O"),["bridge"]=new JsonObject {["address"]="127.0.0.1:"+fake.Port,["tokenPath"]=Path.Combine(game,"config","cma","bridge-token.txt")}
}.ToJsonString());
var broker=new Broker(store);
var instances=await broker.Call("chat-a","instances",new(),default);Check(instances["instances"]!.AsArray().Count==1,"registered exact discovery");
var attached=await broker.Call("chat-a","attach",new JsonObject {["instanceKey"]=key,["purpose"]="isolated background test",["mode"]="background-functional"},default);
string session=attached["sessionId"]?.ToString()??throw new Exception(attached.ToJsonString());
Check(!attached.ToJsonString().Contains(fake.Lease),"lease token absent from tool result");
try {await broker.Call("chat-b","observe",new JsonObject {["sessionId"]=session},default);throw new Exception("Cross-chat allowed");}catch(ArgumentException) {Check(true,"cross-chat session use rejected");}
var competing=await broker.Call("chat-b","attach",new JsonObject {["instanceKey"]=key,["purpose"]="competing test",["mode"]="background-functional"},default);
Check(competing["status"]?.ToString()=="NEEDS_ATTENTION" && fake.Claims==1,"server ownership rejects competing attach");
string request=Guid.NewGuid().ToString();var action=new JsonObject {["sessionId"]=session,["action"]="look",["arguments"]=new JsonObject {["yaw"]=20,["pitch"]=0},["requestId"]=request};
var accepted=await broker.Call("chat-a","act",action,default);
var finished=await broker.Call("chat-a","wait",new JsonObject {["sessionId"]=session,["jobId"]=request,["timeoutSeconds"]=2},default);
Check(finished["status"]?.ToString()=="SUCCEEDED","accepted action completes with wait");
await broker.Call("chat-a","act",action,default);Check(fake.Mutations==1,"idempotent retry is not replayed");
var conflict=action.DeepClone().AsObject();conflict["arguments"]!["yaw"]=40;
try {await broker.Call("chat-a","act",conflict,default);throw new Exception("Conflict accepted");}catch(ArgumentException) {Check(true,"conflicting idempotency payload rejected");}
await broker.Disconnected("chat-a");Check(!fake.Owned,"adapter disconnect releases mod ownership");
Check(!Directory.EnumerateFiles(fixture,"*.jsonl",SearchOption.AllDirectories).Any(p=>File.ReadAllText(p).Contains(fake.Lease)),"private events do not retain lease credentials");
Console.WriteLine($"{passed} contract checks passed. Fixture: {fixture}");

sealed class FakeBridge:IAsyncDisposable {
    readonly TcpListener listener=new(IPAddress.Loopback,0);readonly CancellationTokenSource stop=new();readonly Task serving;
    public DateTimeOffset Start=new(Process.GetCurrentProcess().StartTime.ToUniversalTime());public string Boot=Guid.NewGuid().ToString(),Lease=Guid.NewGuid().ToString();
    public int Port,Claims,Mutations;public volatile bool Owned;
    public FakeBridge() {listener.Start();Port=((IPEndPoint)listener.LocalEndpoint).Port;serving=Serve();}
    async Task Serve() {try {while(!stop.IsCancellationRequested) {var client=await listener.AcceptTcpClientAsync(stop.Token);_=Handle(client);}}catch(OperationCanceledException) {}}
    async Task Handle(TcpClient client) {
        using(client) {
            var stream=client.GetStream();using var reader=new StreamReader(stream,Encoding.UTF8,false,1024,true);
            var line=await reader.ReadLineAsync();if(line==null)return;var pieces=line.Split(' ');int length=0;string? header;
            while(!string.IsNullOrEmpty(header=await reader.ReadLineAsync()))if(header.StartsWith("Content-Length:",StringComparison.OrdinalIgnoreCase))length=int.Parse(header.Split(':')[1]);
            char[] data=new char[length];int read=0;while(read<length){int n=await reader.ReadAsync(data.AsMemory(read));if(n==0)break;read+=n;}
            var body=length==0?new JsonObject():JsonNode.Parse(new string(data))!.AsObject();int code=200;JsonObject response;
            if(pieces[1]=="/v1/control") response=new JsonObject {["supported"]=true,["enabled"]=true,["processId"]=Environment.ProcessId,["processStartedAt"]=Start.ToString("O"),["bootId"]=Boot,["state"]=Owned?"ACTIVE":"IDLE",["cleanupComplete"]=!Owned};
            else if(pieces[1]=="/v1/control/claim") {if(Owned){code=409;response=new();}else{Owned=true;Claims++;response=new JsonObject {["leaseToken"]=Lease,["bootId"]=Boot};}}
            else if(pieces[1]=="/v1/control/release") {Owned=false;response=new JsonObject {["cleanupComplete"]=true};}
            else if(pieces[1]=="/v1/control/renew") response=new JsonObject {["bootId"]=Boot};
            else if(pieces[1]=="/v1/actions" && pieces[0]=="GET") response=new JsonObject {["schemas"]=new JsonArray(new JsonObject {["name"]="look"},new JsonObject {["name"]="state.full"}),["readOnlyActions"]=new JsonArray("state.full")};
            else if(pieces[1]=="/v1/actions") {Mutations++;response=new JsonObject {["accepted"]=true,["requestId"]=body["requestId"]?.DeepClone()};}
            else response=new JsonObject {["result"]=new JsonObject {["status"]="SUCCEEDED",["data"]=new JsonObject {["verified"]=true}}};
            byte[] bytes=Encoding.UTF8.GetBytes(response.ToJsonString());byte[] headers=Encoding.ASCII.GetBytes($"HTTP/1.1 {code} OK\r\nContent-Type: application/json\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(headers);await stream.WriteAsync(bytes);
        }
    }
    public async ValueTask DisposeAsync() {stop.Cancel();listener.Stop();try {await serving;}catch {}stop.Dispose();}
}

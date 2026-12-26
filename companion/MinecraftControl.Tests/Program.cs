using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using MinecraftControl;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO.Pipes;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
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
var hello=await broker.Call("chat-a","hello",new(),default);
Check(hello["version"]!.ToString()==Broker.ProductVersion && Broker.ProductVersion!="0.1.0" && !Broker.ProductVersion.Contains('+'),"hello reports the built product version");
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
int Intents()=>Directory.EnumerateFiles(fixture,"events.jsonl",SearchOption.AllDirectories).Sum(p=>{
    using var reader=new StreamReader(new FileStream(p,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete));
    int count=0;while(reader.ReadLine() is {} line) if(line.Contains("\"job_intent\"")) count++;return count;
});
int Gaps()=>Directory.Exists(store.PathInside("logs","workflow-gaps"))?Directory.EnumerateFiles(store.PathInside("logs","workflow-gaps"),"*.json",SearchOption.AllDirectories).Count():0;
foreach(var (operation,argumentKey,bad) in new (string,string,JsonNode?)[] {("act","arguments",JsonValue.Create("{\"yaw\":20}")),("act","arguments",new JsonArray(1,2)),("act","arguments",null),("run","plan",JsonValue.Create("{\"steps\":[]}")),("run","plan",new JsonArray()),("run","plan",null)}) {
    int mutations=fake.Mutations,plans=fake.Plans,intents=Intents(),gaps=Gaps();
    var call=new JsonObject {["sessionId"]=session,["action"]="look",[argumentKey]=bad,["requestId"]=Guid.NewGuid().ToString()};
    try {await broker.Call("chat-a",operation,call,default);throw new Exception("Malformed "+argumentKey+" accepted");}
    catch(ArgumentException ex) {
        Check(ex.Message.StartsWith(argumentKey+" must be a JSON object") && !ex.Message.Contains("JsonObject") && fake.Mutations==mutations && fake.Plans==plans && Intents()==intents && Gaps()==gaps,
            $"broker rejects {operation} {argumentKey} shape {(bad==null?"null":bad.GetValueKind().ToString())} before intent, gap or mutation");
    }
}
await broker.Disconnected("chat-a");Check(!fake.Owned,"adapter disconnect releases mod ownership");

// MCP-facing contract: real tool binding and schemas over a stream transport, a real broker pipe on this unique private store.
using var brokerStop=new CancellationTokenSource();
var brokerHost=BrokerHost.Run(store,brokerStop.Token); // pipe instance exists synchronously, so Connect never spawns a broker
await using var pipe=await PipeClient.Connect(store);
var toServer=new AnonymousPipeServerStream(PipeDirection.Out);var serverInput=new AnonymousPipeClientStream(PipeDirection.In,toServer.ClientSafePipeHandle);
var fromServer=new AnonymousPipeServerStream(PipeDirection.In);var serverOutput=new AnonymousPipeClientStream(PipeDirection.Out,fromServer.ClientSafePipeHandle);
var mcpBuilder=Host.CreateApplicationBuilder();mcpBuilder.Logging.ClearProviders();
mcpBuilder.Services.AddSingleton(pipe);
MinecraftControl.Program.AddMcp(mcpBuilder.Services).WithStreamServerTransport(serverInput,serverOutput);
using var mcpHost=mcpBuilder.Build();await mcpHost.StartAsync();
var mcpWriter=new StreamWriter(toServer,new UTF8Encoding(false)) {AutoFlush=true};var mcpReader=new StreamReader(fromServer,Encoding.UTF8);
int mcpId=0;
async Task<JsonObject> Mcp(string method,JsonObject parameters) {
    string id=(++mcpId).ToString();
    await mcpWriter.WriteLineAsync(new JsonObject {["jsonrpc"]="2.0",["id"]=mcpId,["method"]=method,["params"]=parameters}.ToJsonString());
    while(true) {
        var read=mcpReader.ReadLineAsync();
        if(await Task.WhenAny(read,Task.Delay(30000))!=read) throw new Exception("MCP response timed out");
        var message=JsonNode.Parse(await read??throw new Exception("MCP server closed"))!.AsObject();
        if(message["id"]?.ToString()==id) return message["result"] as JsonObject??throw new Exception("MCP error "+message.ToJsonString());
    }
}
Task<JsonObject> Tool(string name,JsonObject arguments)=>Mcp("tools/call",new JsonObject {["name"]=name,["arguments"]=arguments});
string Text(JsonObject result)=>result["content"]![0]!["text"]!.ToString();
JsonObject Reply(JsonObject result)=>JsonNode.Parse(Text(result))!.AsObject();
bool IsError(JsonObject result)=>result["isError"]?.GetValue<bool>()==true;
var initialized=await Mcp("initialize",new JsonObject {["protocolVersion"]="2025-11-25",["capabilities"]=new JsonObject(),["clientInfo"]=new JsonObject {["name"]="cma-isolated-test",["version"]="1.0"}});
Check(initialized["instructions"]?.ToString().Contains("Fallback only after normal CMA")==true,"MCP initialize carries normal-CMA-first routing");
await mcpWriter.WriteLineAsync(new JsonObject {["jsonrpc"]="2.0",["method"]="notifications/initialized"}.ToJsonString());
var tools=(await Mcp("tools/list",new JsonObject()))["tools"]!.AsArray();
foreach(var (name,parameter) in MinecraftTools.ObjectParameters) {
    var schema=tools.Single(t=>t!["name"]!.ToString()==name)!["inputSchema"]!;
    var property=schema["properties"]![parameter]!;
    Check(property["type"]?.GetValueKind()==System.Text.Json.JsonValueKind.String && property["type"]!.ToString()=="object" && schema["required"]!.AsArray().Any(r=>r!.ToString()==parameter),
        $"MCP schema requires {name}.{parameter} to be a JSON object");
}
Check(!IsError(await Tool("minecraft_instances",new JsonObject())),"MCP discovery call succeeds");
var mcpAttach=Reply(await Tool("minecraft_attach",new JsonObject {["instanceKey"]=key,["purpose"]="isolated MCP contract test",["mode"]="background-functional"}));
string mcpSession=mcpAttach["result"]?["sessionId"]?.ToString()??throw new Exception(mcpAttach.ToJsonString());
var nested=new JsonObject {["yaw"]=20,["pitch"]=0,["path"]=new JsonArray(1,new JsonObject {["k"]="v"}),["options"]=new JsonObject {["deep"]=new JsonObject {["flag"]=true}}};
string nestedRequest=Guid.NewGuid().ToString();
var nestedAct=await Tool("minecraft_act",new JsonObject {["sessionId"]=mcpSession,["action"]="look",["arguments"]=nested.DeepClone(),["requestId"]=nestedRequest});
Check(!IsError(nestedAct) && JsonNode.DeepEquals(fake.LastArguments,nested),"MCP act forwards a nested object unchanged");
var nestedWait=Reply(await Tool("minecraft_wait",new JsonObject {["sessionId"]=mcpSession,["jobId"]=nestedRequest,["timeoutSeconds"]=5}));
Check(nestedWait["result"]?["status"]?.ToString()=="SUCCEEDED","MCP nested act completes through wait");
foreach(var (name,parameter,bad) in new (string,string,JsonNode?)[] {("minecraft_act","arguments",JsonValue.Create("{\"yaw\":20}")),("minecraft_act","arguments",new JsonArray(1,2)),("minecraft_act","arguments",null),
        ("minecraft_run","plan",JsonValue.Create("{\"steps\":[]}")),("minecraft_run","plan",new JsonArray()),("minecraft_run","plan",null)}) {
    int mutations=fake.Mutations,plans=fake.Plans,intents=Intents();
    var call=new JsonObject {["sessionId"]=mcpSession,[parameter]=bad,["requestId"]=Guid.NewGuid().ToString()};
    if(name=="minecraft_act") call["action"]="look";
    var result=await Tool(name,call);
    string text=Text(result);
    // A JSON null may be rejected by the SDK's required-parameter binding; it must still fail without a JsonObject type error or mutation.
    Check(IsError(result) && (bad==null || text.Contains("invalid_arguments")) && !text.Contains("JsonObject") && fake.Mutations==mutations && fake.Plans==plans && Intents()==intents,
        $"MCP {name} rejects {parameter} shape {(bad==null?"null":bad.GetValueKind().ToString())} before mutation");
}
var pipeReply=await pipe.Call("act",new JsonObject {["sessionId"]=mcpSession,["action"]="look",["arguments"]="{}",["requestId"]=Guid.NewGuid().ToString()});
Check(pipeReply["code"]?.ToString()=="invalid_arguments" && pipeReply["error"]?.ToString().StartsWith("arguments must be a JSON object")==true,"broker pipe returns invalid_arguments for encoded-string arguments");
var nestedPlan=new JsonObject {["steps"]=new JsonArray(new JsonObject {["action"]="look",["arguments"]=new JsonObject {["yaw"]=5}}),["cleanup"]=new JsonArray()};
string planRequest=Guid.NewGuid().ToString();
var runResult=await Tool("minecraft_run",new JsonObject {["sessionId"]=mcpSession,["plan"]=nestedPlan.DeepClone(),["requestId"]=planRequest});
Check(!IsError(runResult) && fake.Plans==1 && JsonNode.DeepEquals(fake.LastPlan,nestedPlan),"MCP run forwards a nested plan object unchanged");
Check(Reply(await Tool("minecraft_wait",new JsonObject {["sessionId"]=mcpSession,["jobId"]=planRequest,["timeoutSeconds"]=5}))["result"]?["status"]?.ToString()=="SUCCEEDED","MCP nested plan completes through wait");

// Images: accepted capture job, then the native latest-image endpoint and the approved artifact index/id routes.
string captureRequest=Guid.NewGuid().ToString();
Check(!IsError(await Tool("minecraft_act",new JsonObject {["sessionId"]=mcpSession,["action"]="observe.capture",["arguments"]=new JsonObject(),["requestId"]=captureRequest})),"capture job accepted");
var capture=Reply(await Tool("minecraft_wait",new JsonObject {["sessionId"]=mcpSession,["jobId"]=captureRequest,["timeoutSeconds"]=5}));
string? capturedFrame=capture["result"]?["result"]?["result"]?["data"]?["frameId"]?.ToString();
Check(capture["result"]?["status"]?.ToString()=="SUCCEEDED" && capturedFrame==fake.FrameId.ToString(),"capture job reports its frame ID");
var jpeg=await Tool("minecraft_observe",new JsonObject {["sessionId"]=mcpSession,["imageCategory"]="observations",["imageFilename"]="latest.jpg"});
var jpegReply=Reply(jpeg)["result"]!;var jpegBlock=jpeg["content"]![1]!;
Check(!IsError(jpeg) && jpegReply["imageMimeType"]?.ToString()=="image/jpeg" && jpegBlock["type"]?.ToString()=="image" && jpegBlock["mimeType"]?.ToString()=="image/jpeg"
    && jpegBlock["data"]?.ToString()==Convert.ToBase64String(fake.Jpeg) && jpegReply["imageBase64"]==null,"latest observation JPEG has correct MIME and exact base64 wire data");
Check(jpegReply["frameId"]?.ToString()==capturedFrame && jpegReply["captureSource"]?.ToString()=="cma-framebuffer" && fake.Paths.Contains("/v1/observations/latest/image"),
    "latest JPEG frame ID correlates with the accepted capture job via the native endpoint");
var png=await Tool("minecraft_observe",new JsonObject {["sessionId"]=mcpSession,["imageCategory"]="screenshots",["imageFilename"]="hover.png"});
var pngReply=Reply(png)["result"]!;var pngBlock=png["content"]![1]!;
Check(!IsError(png) && pngReply["imageMimeType"]?.ToString()=="image/png" && pngBlock["mimeType"]?.ToString()=="image/png" && pngBlock["data"]?.ToString()==Convert.ToBase64String(fake.Png),
    "indexed PNG artifact has correct MIME and exact base64 wire data");
Check(pngReply["captureSource"]?.ToString()=="cma-artifact" && pngReply["frameId"]==null && fake.Paths.Contains("/v1/artifacts?category=screenshots&limit=512") && fake.Paths.Contains("/v1/artifacts/"+fake.PngId),
    "PNG artifact uses the index then the indexed ID route, without a stale frame ID");
int routes=fake.Paths.Count;
var missing=await Tool("minecraft_observe",new JsonObject {["sessionId"]=mcpSession,["imageCategory"]="screenshots",["imageFilename"]="missing.png"});
Check(IsError(missing) && missing["content"]!.AsArray().Count==1 && !fake.Paths.Skip(routes).Any(p=>p.StartsWith("/v1/artifacts/")),"unindexed image is refused without guessing an artifact route");
fake.CorruptHash=true;
var corrupt=await Tool("minecraft_observe",new JsonObject {["sessionId"]=mcpSession,["imageCategory"]="observations",["imageFilename"]="latest.jpg"});
fake.CorruptHash=false;
Check(IsError(corrupt) && corrupt["content"]!.AsArray().Count==1,"image SHA-256 mismatch is rejected without returning pixels");
var detached=Reply(await Tool("minecraft_detach",new JsonObject {["sessionId"]=mcpSession,["gapReview"]="reported"}));
Check(detached["result"]?["status"]?.ToString()=="RELEASED" && !fake.Owned,"MCP detach releases ownership after reported gaps");
await MinecraftControl.Tests.MinecraftToolsTests.VerifyAllToolsAndRemainingContracts(tools,Tool,Reply,IsError,key,()=>fake.Owned,Check);
toServer.Dispose();
try {await mcpHost.StopAsync(new CancellationTokenSource(5000).Token);}catch(OperationCanceledException) {}

// RPC adapter: malformed lines are rejected locally and the loop continues.
var savedIn=Console.In;var savedOut=Console.Out;var rpcOut=new StringWriter();
Console.SetIn(new StringReader("not json\n{\"operation\":\"act\",\"arguments\":\"{}\"}\n[1]\n{\"operation\":\"instances\"}\n"));Console.SetOut(rpcOut);
int rpcCode;try {rpcCode=await MinecraftControl.Program.Main(["rpc","--shadow",fixture]);} finally {Console.SetIn(savedIn);Console.SetOut(savedOut);}
var rpcLines=rpcOut.ToString().Split('\n',StringSplitOptions.RemoveEmptyEntries).Select(l=>JsonNode.Parse(l)!.AsObject()).ToArray();
Check(rpcCode==0 && rpcLines.Length==4 && rpcLines.Take(3).All(l=>l["code"]?.ToString()=="invalid_arguments") && rpcLines[3]["result"]?["instances"]!=null,"RPC rejects malformed lines with invalid_arguments and continues");

// Stale broker from another build: typed allowlisted diagnostic, reject, never stop the other broker.
string staleRoot=Path.Combine(Path.GetFullPath(args[0]),"companion-tests-stale-"+Guid.NewGuid());Directory.CreateDirectory(staleRoot);
File.Copy(Path.Combine(fixture,"workspace-identity.json"),Path.Combine(staleRoot,"workspace-identity.json"));
var staleStore=new PrivateStore(staleRoot);
var stale=new StaleBroker(staleStore);
try {await PipeClient.Connect(staleStore);throw new Exception("Mismatched broker accepted");}
catch(CompanionSetupException ex) {Check(ex.Code=="broker_build_mismatch" && ex.Message.Contains("nothing was stopped") && !ex.Message.Contains(staleRoot),"build mismatch is rejected with recovery instructions");}
var savedError=Console.Error;var errors=new StringWriter();Console.SetError(errors);
int staleCode;try {staleCode=await MinecraftControl.Program.Main(["rpc","--shadow",staleRoot]);} finally {Console.SetError(savedError);}
string diagnostic=errors.ToString();
Check(staleCode==1 && diagnostic.Contains("(broker_build_mismatch)") && diagnostic.Contains("exits on its own") && !diagnostic.Contains(staleRoot) && !diagnostic.Contains(fixture)
    && !diagnostic.Contains("InvalidOperationException") && !diagnostic.Contains("test-only-authentication"),"stale broker startup surfaces only the allowlisted setup diagnostic");
Check(stale.Connections==2 && !stale.Stopped,"mismatched broker stays running and untouched");
stale.Stop();
brokerStop.Cancel();try {await brokerHost;}catch(OperationCanceledException) {}
Check(!Directory.EnumerateFiles(fixture,"*.jsonl",SearchOption.AllDirectories).Any(p=>File.ReadAllText(p).Contains(fake.Lease)),"private events do not retain lease credentials");
Console.WriteLine($"{passed} contract checks passed. Fixture: {fixture}");

sealed class StaleBroker {
    readonly PrivateStore store;readonly CancellationTokenSource stop=new();
    public int Connections;public bool Stopped;
    NamedPipeServerStream next;
    // Each pipe instance is created before the adapter connects, so no broker process is ever spawned.
    public StaleBroker(PrivateStore store) {this.store=store;next=Create();_=Serve();}
    NamedPipeServerStream Create()=>new(store.PipeName,PipeDirection.InOut,4,PipeTransmissionMode.Byte,PipeOptions.Asynchronous|PipeOptions.CurrentUserOnly);
    async Task Serve() {
        while(!stop.IsCancellationRequested) {
            var server=next;
            try {await server.WaitForConnectionAsync(stop.Token);} catch {server.Dispose();return;}
            Interlocked.Increment(ref Connections);next=Create();_=Answer(server);
        }
    }
    async Task Answer(NamedPipeServerStream server) {
        using(server) using(var gate=new SemaphoreSlim(1)) {
            try {
                while(true) {
                    var message=await PipeFraming.Read(server,stop.Token);if(message["operation"]?.ToString()=="ping") continue;
                    await PipeFraming.Write(server,new JsonObject {["id"]=message["id"]?.DeepClone(),["result"]=new JsonObject {["protocol"]=1,["buildId"]=Guid.Empty.ToString(),["version"]="0.0.0"}},gate,stop.Token);
                }
            } catch {}
        }
    }
    public void Stop() {Stopped=true;stop.Cancel();next.Dispose();}
}

sealed class FakeBridge:IAsyncDisposable {
    readonly TcpListener listener=new(IPAddress.Loopback,0);readonly CancellationTokenSource stop=new();readonly Task serving;
    public DateTimeOffset Start=new(Process.GetCurrentProcess().StartTime.ToUniversalTime());public string Boot=Guid.NewGuid().ToString(),Lease=Guid.NewGuid().ToString();
    public int Port,Claims,Mutations,Plans;public volatile bool Owned,CorruptHash;
    public JsonNode? LastArguments,LastPlan;public readonly ConcurrentQueue<string> Paths=new();
    public readonly long FrameId=42;public readonly string PngId=new('A',64);
    public readonly byte[] Png=[137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82],Jpeg=[255,216,255,224,0,16,74,70,73,70,0,1];
    public FakeBridge() {listener.Start();Port=((IPEndPoint)listener.LocalEndpoint).Port;serving=Serve();}
    async Task Serve() {try {while(!stop.IsCancellationRequested) {var client=await listener.AcceptTcpClientAsync(stop.Token);_=Handle(client);}}catch(OperationCanceledException) {}}
    async Task Handle(TcpClient client) {
        using(client) {
            var stream=client.GetStream();using var reader=new StreamReader(stream,Encoding.UTF8,false,1024,true);
            var line=await reader.ReadLineAsync();if(line==null)return;var pieces=line.Split(' ');int length=0;string? header;
            while(!string.IsNullOrEmpty(header=await reader.ReadLineAsync()))if(header.StartsWith("Content-Length:",StringComparison.OrdinalIgnoreCase))length=int.Parse(header.Split(':')[1]);
            char[] data=new char[length];int read=0;while(read<length){int n=await reader.ReadAsync(data.AsMemory(read));if(n==0)break;read+=n;}
            var body=length==0?new JsonObject():JsonNode.Parse(new string(data))!.AsObject();int code=200;JsonObject response;
            Paths.Enqueue(pieces[1]);
            // Binary routes mirror LoopbackHttpTransport: latest image is JPEG with frame/SHA headers; artifacts carry their stored type only.
            if(pieces[0]=="GET" && pieces[1]=="/v1/observations/latest/image") {
                string hash=CorruptHash?new string('0',64):Convert.ToHexString(SHA256.HashData(Jpeg)).ToLowerInvariant();
                await Binary(stream,"image/jpeg",Jpeg,$"X-CMA-Frame-ID: {FrameId}\r\nX-CMA-Image-SHA256: {hash}\r\n");return;
            }
            if(pieces[0]=="GET" && pieces[1]=="/v1/artifacts/"+PngId) {await Binary(stream,"image/png",Png,$"X-CMA-Artifact-ID: {PngId}\r\nX-CMA-Artifact-Category: screenshots\r\n");return;}
            if(pieces[0]=="GET" && pieces[1].StartsWith("/v1/artifacts?category=screenshots",StringComparison.Ordinal))
                response=new JsonObject {["category"]="screenshots",["artifacts"]=new JsonArray(new JsonObject {["id"]=PngId,["relativePath"]="hover.png",["contentType"]="image/png"})};
            else if(pieces[0]=="POST" && pieces[1]=="/v1/plans") {Plans++;LastPlan=body["plan"]?.DeepClone();response=new JsonObject {["accepted"]=true,["planId"]=body["planId"]?.DeepClone()};}
            else if(pieces[1].StartsWith("/v1/plans/",StringComparison.Ordinal)) response=new JsonObject {["plan"]=new JsonObject {["status"]="SUCCEEDED"}};
            else if(pieces[1]=="/v1/control") response=new JsonObject {["supported"]=true,["enabled"]=true,["processId"]=Environment.ProcessId,["processStartedAt"]=Start.ToString("O"),["bootId"]=Boot,["state"]=Owned?"ACTIVE":"IDLE",["cleanupComplete"]=!Owned};
            else if(pieces[1]=="/v1/control/claim") {if(Owned){code=409;response=new();}else{Owned=true;Claims++;response=new JsonObject {["leaseToken"]=Lease,["bootId"]=Boot};}}
            else if(pieces[1]=="/v1/control/release") {Owned=false;response=new JsonObject {["cleanupComplete"]=true};}
            else if(pieces[1]=="/v1/control/renew") response=new JsonObject {["bootId"]=Boot};
            else if(pieces[1]=="/v1/actions" && pieces[0]=="GET") response=new JsonObject {["schemas"]=new JsonArray(new JsonObject {["name"]="look"},new JsonObject {["name"]="state.full"},new JsonObject {["name"]="observe.capture"}),["readOnlyActions"]=new JsonArray("state.full","observe.capture")};
            else if(pieces[1]=="/v1/actions") {Mutations++;LastArguments=body["arguments"]?.DeepClone();response=new JsonObject {["accepted"]=true,["requestId"]=body["requestId"]?.DeepClone()};}
            else response=new JsonObject {["result"]=new JsonObject {["status"]="SUCCEEDED",["data"]=new JsonObject {["verified"]=true,["frameId"]=FrameId}}};
            byte[] bytes=Encoding.UTF8.GetBytes(response.ToJsonString());byte[] headers=Encoding.ASCII.GetBytes($"HTTP/1.1 {code} OK\r\nContent-Type: application/json\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(headers);await stream.WriteAsync(bytes);
        }
    }
    static async Task Binary(NetworkStream stream,string type,byte[] bytes,string extra) {
        byte[] headers=Encoding.ASCII.GetBytes($"HTTP/1.1 200 OK\r\nContent-Type: {type}\r\nContent-Length: {bytes.Length}\r\n{extra}Connection: close\r\n\r\n");
        await stream.WriteAsync(headers);await stream.WriteAsync(bytes);
    }
    public async ValueTask DisposeAsync() {stop.Cancel();listener.Stop();try {await serving;}catch {}stop.Dispose();}
}

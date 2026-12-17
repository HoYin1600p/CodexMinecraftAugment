using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.Json.Nodes;

namespace MinecraftControl;

public sealed class Broker(PrivateStore store) {
    // Agent turns routinely take longer than 30 s; the authority limit still bounds the whole session.
    private const int IdleReleaseSeconds=120;
    private readonly ConcurrentDictionary<string,Session> sessions=new();
    // The csproj <Version> (informational version without the SDK's "+commit" suffix), so hello matches the build.
    public static readonly string ProductVersion=(System.Reflection.CustomAttributeExtensions
        .GetCustomAttribute<System.Reflection.AssemblyInformationalVersionAttribute>(typeof(Broker).Assembly)?.InformationalVersion
        ?? typeof(Broker).Assembly.GetName().Version?.ToString(3) ?? "0.0.0").Split('+')[0];
    public async Task<JsonObject> Call(string connection,string operation,JsonObject args,CancellationToken ct) {
        Session? session=null;
        try {
            if(operation=="hello") return new JsonObject {["protocol"]=1,["buildId"]=typeof(Broker).Assembly.ManifestModule.ModuleVersionId.ToString(),["version"]=ProductVersion};
            if(operation=="takeover") {
                string key=Required(args,"instanceKey");
                var owner=sessions.Values.SingleOrDefault(s=>s.Bridge.Instance.Key==key && s.Token!=null);
                if(owner==null) return new JsonObject {["status"]="NO_BROKER_OWNER",["cleanupComplete"]=false};
                store.Event(owner.Id,"human_takeover_requested",new {instanceKey=key});
                return await Stop(owner,ct);
            }
            if(operation=="instances") {
                var items=BridgeClient.Discover(store).Select(i => new JsonObject {
                    ["instanceKey"]=i.Key,["name"]=i.Name,["registeredRunning"]=i.Registry["processActive"]?.DeepClone(),
                    ["processId"]=i.Pid,["ownershipProtocolAvailable"]=i.Started!=default
                }).ToArray();
                return new JsonObject {["instances"]=new JsonArray(items)};
            }
            if(operation=="attach") return await Attach(connection,args,ct);
            string id=Required(args,"sessionId");
            if(!sessions.TryGetValue(id,out session) || session.Connection!=connection) throw new ArgumentException("Unknown session for this connection");
            session.LastUse=Stopwatch.GetTimestamp();
            // Shape is validated before the gate, bridge reads, intent persistence or gap filing; nothing is coerced.
            JsonObject? payload=operation switch {"act"=>OptionalObject(args,"arguments")??new JsonObject(),"run"=>RequiredObject(args,"plan"),_=>null};
            if(operation=="wait") return await Wait(session,args,ct);
            if(operation=="report_gap") {
                var report=store.Gap(id,session.Purpose,Required(args,"expected"),Required(args,"actual"),Required(args,"attemptedRoute"));
                session.Gaps.Add(report["id"]!.ToString()); return report;
            }
            if(operation is "stop" or "detach") {
                var stopped=await Stop(session,ct);
                if(operation=="detach") {
                    string review=Required(args,"gapReview");
                    if(review!=(session.Gaps.Count==0?"no_gaps":"reported")) throw new ArgumentException("Gap review does not match this session's private reports");
                    if(stopped["cleanupComplete"]?.GetValue<bool>()!=true || session.ReportingFailed) return stopped;
                    sessions.TryRemove(id,out _); session.Detached=true; store.Event(id,"detach",new {review,reports=session.Gaps.ToArray()}); _=DisposeAfterJob(session);
                }
                return stopped;
            }
            if(operation=="desktop_handoff") {
                var stopped=await Stop(session,ct);
                if(stopped["cleanupComplete"]?.GetValue<bool>()!=true) return stopped;
                var report=store.Gap(id,session.Purpose,Required(args,"expected"),Required(args,"reason"),"background-control","fallback");
                session.Gaps.Add(report["id"]!.ToString());
                // This is a proposal, never an OS-input API or an assertion of user consent.
                store.Event(id,"desktop_handoff_proposed",args);
                return new JsonObject {["status"]="awaiting_scoped_user_authority",["pcControlPerformed"]=false,["report"]=report,
                    ["next"]="Agent must obtain authority for the exact operation and target; use the existing desktop tool, then verify and attach afresh."};
            }
            if(operation=="schema") {
                var name=Required(args,"action");
                if(!session.Schemas.TryGetValue(name,out var schema)) return Gap(session,"A supported live action", "Requested action is not installed",name,"capability");
                return new JsonObject {["schema"]=schema.DeepClone()};
            }
            await session.Gate.WaitAsync(ct);
            try {
                var state=await session.Bridge.Verify(ct);
                if(operation=="observe") {
                    if(Flag(args,"screenSnapshot")) {
                        var snapshot=await session.Bridge.Json("/v1/observations/latest",ct:ct);
                        snapshot["control"]=state;
                        snapshot["freshness"]="latest recorded semantic screen; correlate frameId/capturedAt with your capture job";
                        store.Event(id,"screen_snapshot_read",new {boot=session.Bridge.Boot});
                        return snapshot;
                    }
                    if(Flag(args,"windowCapture")) {
                        // Background benchmark capture is deliberately not qualified.
                        if(state["state"]?.ToString()!="ACTIVE") throw new InvalidOperationException("Window capture requires an active background-functional lease; benchmark preview is disabled");
                        if(!long.TryParse(state["observation"]?["hwnd"]?.ToString(),out long hwnd)) throw new InvalidOperationException("Selected client did not publish a verified HWND");
                        var frame=await WindowCapture.Capture((nint)hwnd,session.Bridge.Instance.Pid,ct);
                        var after=await session.Bridge.Verify(ct);
                        if(after["observation"]?["screenEpoch"]?.ToString()!=state["observation"]?["screenEpoch"]?.ToString()) throw new InvalidOperationException("Screen changed during capture; do not act on stale pixels");
                        string filename="window-"+Guid.NewGuid()+".png";
                        bool preview=Flag(args,"preview");
                        if(!preview) {
                            string path=store.PathInside("logs","minecraft-control",id,"captures",filename);Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                            await File.WriteAllBytesAsync(path,frame.Png,ct);
                            store.Event(id,"window_capture",new {filename,frame.Width,frame.Height,frame.FrameTicks});
                        }
                        return new JsonObject {["captureSource"]="selected-hwnd-wgc",["capturedAt"]=DateTimeOffset.UtcNow.ToString("O"),
                            ["frameTicks"]=frame.FrameTicks,["width"]=frame.Width,["height"]=frame.Height,["control"]=after,
                            ["coordinateSpace"]="window pixels including non-client border; use CMA framebuffer/GUI dimensions for clicks, not these pixels",
                            ["imageBase64"]=Convert.ToBase64String(frame.Png),["evidenceId"]=preview?null:filename};
                    }
                    if(args["imageCategory"]!=null) {
                        var bytes=await session.Bridge.Image(Required(args,"imageCategory"),Required(args,"imageFilename"),ct);
                        // Existing artifact retrieval is explicitly not a fresh capture.
                        store.Event(id,"image_read",new {category=args["imageCategory"]!.ToString(),filename=args["imageFilename"]!.ToString()});
                        return new JsonObject {["captureSource"]=session.Bridge.LastImageFrameId==null?"cma-artifact":"cma-framebuffer",["frameId"]=session.Bridge.LastImageFrameId,["freshness"]="recorded frame; correlate frameId with capture job/screen snapshot",["imageBase64"]=Convert.ToBase64String(bytes),["imageMimeType"]=BridgeClient.ImageMime(bytes),["control"]=state};
                    }
                    return await StartAction(session,"state.full",new JsonObject(),Guid.NewGuid().ToString(),15,null,ct);
                }
                if(operation=="act") return await StartAction(session,Required(args,"action"),payload!,Required(args,"requestId"),Integer(args,"deadlineSeconds",30,1,120),OptionalLong(args,"screenEpoch"),ct);
                if(operation=="run") {
                    EnsureMutation(session); EnsureIdle(session);
                    var plan=payload!;
                    string request=RequiredUuid(args,"requestId");
                    int deadline=Integer(args,"deadlineSeconds",120,1,600);
                    var body=new JsonObject {["protocolVersion"]=1,["planId"]=request,["plan"]=plan.DeepClone(),["leaseToken"]=session.Token};
                    return await Submit(session,request,"plan",body,deadline,ct);
                }
                throw new ArgumentException("Unknown operation");
            } finally {session.Gate.Release();}
        } catch(ArgumentException) {throw;}
        catch(Exception ex) when(ex is not OperationCanceledException) {
            if(session==null) throw;
            return Gap(session,"Complete the requested CMA operation with verifiable cleanup",SafeError(ex),operation,"failure");
        }
    }
    private async Task<JsonObject> Attach(string connection,JsonObject args,CancellationToken ct) {
        string key=Required(args,"instanceKey"),purpose=Required(args,"purpose"),mode=Required(args,"mode");
        if(mode is not ("observe" or "background-functional")) throw new ArgumentException("Mode must be observe or background-functional; strict benchmarks use the existing foreground workflow");
        if(sessions.Values.Count(s=>s.Connection==connection)>=8 || sessions.Count>=64) throw new InvalidOperationException("Attachment limit reached");
        var matches=BridgeClient.Discover(store).Where(i=>i.Key==key).ToArray();
        if(matches.Length!=1) throw new ArgumentException("Select one exact registered instance key");
        var id=Guid.NewGuid().ToString(); var bridge=new BridgeClient(matches[0]);
        var session=new Session(id,connection,purpose,mode,bridge,Integer(args,"authoritySeconds",600,10,1800));
        // Evidence session exists before a capability failure, independent of active-session.json.
        store.Event(id,"attach_requested",new {instanceKey=key,purpose,mode});
        try {
            var state=await bridge.Verify(ct);
            var actions=await bridge.Json("/v1/actions",ct:ct);
            foreach(var schema in actions["schemas"]!.AsArray()) session.Schemas[schema!["name"]!.ToString()]=schema.DeepClone();
            foreach(var action in actions["readOnlyActions"]!.AsArray()) session.ReadOnly.Add(action!.ToString());
            if(mode=="background-functional") {
                if(state["enabled"]?.GetValue<bool>()!=true) throw new InvalidOperationException("Background control is not enabled locally");
                var receipt=await bridge.Json("/v1/control/claim",new JsonObject {["protocolVersion"]=1,["ownerId"]=id,["requestId"]=Guid.NewGuid().ToString()},ct);
                session.Token=receipt["leaseToken"]?.ToString()??throw new IOException("Claim did not return a lease");
            }
            sessions[id]=session;
            _=Maintain(session);
            return new JsonObject {["sessionId"]=id,["mode"]=mode,["instanceKey"]=key,["bootId"]=bridge.Boot,
                ["control"]=state,["authoritySeconds"]=session.AuthoritySeconds,["evidenceSession"]=id,["idleReleaseSeconds"]=IdleReleaseSeconds};
        } catch(Exception ex) {
            if(session.Token!=null) {try {await Stop(session,CancellationToken.None);}catch { /* best-effort teardown on attach failure */ }}
            var report=store.Gap(id,purpose,"Attach to the exact client using negotiated ownership",SafeError(ex),"attach");
            bridge.Dispose(); return new JsonObject {["status"]="NEEDS_ATTENTION",["report"]=report,["error"]=SafeError(ex)};
        }
    }
    private async Task<JsonObject> StartAction(Session s,string action,JsonObject arguments,string request,int deadline,long? epoch,CancellationToken ct) {
        if(!Guid.TryParse(request,out _)) throw new ArgumentException("requestId must be a UUID");
        if(!s.Schemas.ContainsKey(action)) return Gap(s,"Installed action support","Requested action is not installed",action,"capability");
        bool readOnly=s.ReadOnly.Contains(action);
        if(!readOnly) EnsureMutation(s);
        if(!readOnly && action.StartsWith("ui.",StringComparison.Ordinal) && epoch==null) throw new ArgumentException("GUI mutations require the observed screenEpoch");
        var body=new JsonObject {["protocolVersion"]=1,["requestId"]=request,["action"]=action,["arguments"]=arguments.DeepClone(),["timeoutTicks"]=Math.Min(2400,deadline*20)};
        if(!readOnly) body["leaseToken"]=s.Token;
        if(epoch!=null) body["expectedScreenEpoch"]=epoch.Value;
        return await Submit(s,request,"action",body,deadline,ct);
    }
    private async Task<JsonObject> Submit(Session s,string id,string kind,JsonObject body,int deadline,CancellationToken ct) {
        var signature=body.DeepClone().AsObject(); signature.Remove("leaseToken");
        if(s.Jobs.TryGetValue(id,out var existing)) {
            if(existing.Signature!=signature.ToJsonString()) throw new ArgumentException("requestId was already used for a different payload");
            return existing.Snapshot();
        }
        EnsureIdle(s);
        if(s.Jobs.Count>=256) throw new ArgumentException("Session job limit reached; finish and attach a new session");
        var job=new Job(id,kind,signature.ToJsonString(),deadline); s.Jobs[id]=job; s.ActiveJob=job;
        // Persist intent BEFORE network dispatch. Never retry uncertain mutations automatically.
        store.Event(s.Id,"job_intent",signature);
        try {
            job.Result=await s.Bridge.Json(kind=="plan"?"/v1/plans":"/v1/actions",body,ct);
            job.Status="RUNNING";
            _=Monitor(s,job);
            return job.Snapshot();
        } catch(Exception ex) {
            job.Status="UNKNOWN"; job.Result=new JsonObject {["error"]=SafeError(ex),["retryPolicy"]="Query this request ID; never replay an uncertain mutation"};
            // Keep a bounded monitor to recover a lost acknowledgement, not to replay the request.
            _=Monitor(s,job); throw;
        }
    }
    private async Task Monitor(Session s,Job job) {
        try {
            while(!job.Terminal) {
                if(Stopwatch.GetElapsedTime(job.Started).TotalSeconds>job.Deadline) {
                    try {await s.Bridge.Json(job.Kind=="plan"?$"/v1/plans/{job.Id}/cancel":$"/v1/requests/{job.Id}/cancel",new());} catch { /* best-effort cancel before Stop() */ }
                    job.Status="NEEDS_ATTENTION";
                    job.Result=Gap(s,"Bounded job completion","Job deadline expired; cancellation requested, cleanup requires verification",job.Kind,"verification");
                    await Stop(s,CancellationToken.None); break;
                }
                var result=await s.Bridge.Json(job.Kind=="plan"?$"/v1/plans/{job.Id}?waitMillis=2000":$"/v1/requests/{job.Id}?waitMillis=2000");
                var record=result[job.Kind=="plan"?"plan":"result"];
                string status=record?["status"]?.ToString()??"RUNNING";
                job.Result=result; job.Status=status;
                if(job.Terminal) {
                    result["control"]=await s.Bridge.Verify();
                    store.Event(s.Id,"job_finished",new {jobId=job.Id,status,result});
                    if(status is not ("SUCCEEDED" or "CANCELLED")) job.Result["gap"]=Gap(s,"Successful action with verified postcondition","CMA job ended as "+status,job.Kind,"failure");
                    break;
                }
            }
        } catch(Exception ex) {
            if(s.Detached) {job.Status="CANCELLED";return;}
            job.Status="NEEDS_ATTENTION"; job.Result=Gap(s,"Observable bounded job completion",SafeError(ex),job.Kind,"verification");
            try {await Stop(s,CancellationToken.None);}catch { /* best-effort teardown after monitor error */ }
        } finally {if(s.ActiveJob==job) s.ActiveJob=null; job.Changed.TrySetResult();}
    }
    private async Task<JsonObject> Wait(Session s,JsonObject args,CancellationToken ct) {
        string id=RequiredUuid(args,"jobId");
        if(!s.Jobs.TryGetValue(id,out var job)) throw new ArgumentException("Unknown session job");
        int seconds=Integer(args,"timeoutSeconds",30,0,30);
        if(!job.Terminal && seconds>0) await Task.WhenAny(job.Changed.Task,Task.Delay(TimeSpan.FromSeconds(seconds),ct));
        return job.Snapshot();
    }
    private async Task Maintain(Session s) {
        try {
            while(sessions.ContainsKey(s.Id)) {
                await Task.Delay(2000);
                if(s.Token==null) return;
                if(Stopwatch.GetElapsedTime(s.Started).TotalSeconds>s.AuthoritySeconds || s.ActiveJob==null && Stopwatch.GetElapsedTime(s.LastUse).TotalSeconds>IdleReleaseSeconds) {
                    await Stop(s,CancellationToken.None); return;
                }
                if(!s.Bridge.ProcessMatches()) throw new InvalidOperationException("Attached client process changed");
                var result=await s.Bridge.Json("/v1/control/renew",new JsonObject {["protocolVersion"]=1,["leaseToken"]=s.Token});
                if(result["bootId"]?.ToString()!=s.Bridge.Boot) throw new InvalidOperationException("Client boot changed");
            }
        } catch(Exception ex) {
            if(s.Token==null || s.Detached) return;
            try {Gap(s,"Valid bounded ownership",SafeError(ex),"lease renewal","failure");await Stop(s,CancellationToken.None);}catch {s.ReportingFailed=true;}
        }
    }
    private async Task<JsonObject> Stop(Session s,CancellationToken ct) {
        string? token=s.Token; s.Token=null;
        if(s.ActiveJob is {} job) {
            try {await s.Bridge.Json(job.Kind=="plan"?$"/v1/plans/{job.Id}/cancel":$"/v1/requests/{job.Id}/cancel",new(),ct);} catch { /* best-effort cancel during Stop() */ }
        }
        if(token!=null) {
            try {await s.Bridge.Json("/v1/control/release",new JsonObject {["protocolVersion"]=1,["leaseToken"]=token},ct);} catch(BridgeFailure) { /* takeover may have already revoked it */ }
        }
        bool complete=s.Mode=="observe" && (s.ActiveJob==null || s.ActiveJob.Terminal);
        JsonObject state=new();
        for(int i=0;!complete && i<15;i++) {
            state=await s.Bridge.Verify(ct);
            complete=s.Mode=="observe" ? s.ActiveJob==null || s.ActiveJob.Terminal : state["cleanupComplete"]?.GetValue<bool>()==true;
            if(!complete) await Task.Delay(200,ct);
        }
        store.Event(s.Id,"stop",new {cleanupComplete=complete});
        if(!complete) Gap(s,"Verified input cleanup before releasing the session","Cleanup remains pending or failed; do not assume completion","stop","verification");
        return new JsonObject {["sessionId"]=s.Id,["cleanupComplete"]=complete,["status"]=complete && !s.ReportingFailed?"RELEASED":"NEEDS_ATTENTION",
            ["reportingFailed"]=s.ReportingFailed,["reports"]=new JsonArray(s.Gaps.Select(x=>(JsonNode?)JsonValue.Create(x)).ToArray()),["control"]=state};
    }
    public async Task Disconnected(string connection) {
        foreach(var session in sessions.Values.Where(s=>s.Connection==connection)) {
            try {await Stop(session,CancellationToken.None);store.Event(session.Id,"adapter_disconnected",new {reportingFailed=session.ReportingFailed});}
            catch(Exception ex) {try {Gap(session,"Input neutralized after adapter disconnect",SafeError(ex),"disconnect","verification");} catch { /* best-effort gap recording during disconnect */ }}
            sessions.TryRemove(session.Id,out _); // Mod lease also expires independently if cleanup could not be reached.
            session.Detached=true;_=DisposeAfterJob(session);
        }
    }
    private static async Task DisposeAfterJob(Session session) {
        if(session.ActiveJob is {} job) await Task.WhenAny(job.Changed.Task,Task.Delay(5000));
        session.Bridge.Dispose();
    }
    private JsonObject Gap(Session s,string expected,string actual,string route,string category) {
        try {
            var report=store.Gap(s.Id,s.Purpose,expected,actual,route,category); s.Gaps.Add(report["id"]!.ToString());
            return new JsonObject {["status"]="NEEDS_ATTENTION",["error"]=actual,["report"]=report};
        } catch {s.ReportingFailed=true;throw new IOException("Private reporting failed; task cannot be marked complete");}
    }
    private static string SafeError(Exception ex)=>ex switch {
        BridgeFailure b => "CMA bridge returned HTTP "+b.Status,
        InvalidOperationException => ex.Message,
        _ => "Operation could not be verified ("+ex.GetType().Name+")"
    };
    private static void EnsureMutation(Session s) {if(s.Mode!="background-functional" || s.Token==null) throw new InvalidOperationException("No active background lease; attach afresh. Desktop control is not an automatic fallback.");}
    private static void EnsureIdle(Session s) {if(s.ActiveJob is {Terminal:false}) throw new ArgumentException("Wait for or stop the active job first");}
    public static string Required(JsonObject args,string key) {string value=args[key]?.ToString()??""; if(string.IsNullOrWhiteSpace(value)||value.Length>4096) throw new ArgumentException("Missing or oversized "+key);return value;}
    public static string RequiredUuid(JsonObject args,string key) {string value=Required(args,key);if(!Guid.TryParse(value,out var id))throw new ArgumentException(key+" must be UUID");return id.ToString();}
    private static int Integer(JsonObject args,string key,int fallback,int min,int max) {
        int value=args[key] switch {null=>fallback,JsonValue v when v.TryGetValue<int>(out int n)=>n,_=>throw new ArgumentException(key+" must be an integer")};
        if(value<min||value>max)throw new ArgumentException(key+" outside allowed range");return value;
    }
    private static long? OptionalLong(JsonObject args,string key)=>args[key] switch {null=>null,JsonValue v when v.TryGetValue<long>(out long n)=>n,_=>throw new ArgumentException(key+" must be an integer")};
    private static bool Flag(JsonObject args,string key)=>args[key] switch {null=>false,JsonValue v when v.TryGetValue<bool>(out bool b)=>b,_=>throw new ArgumentException(key+" must be true or false")};
    // Absent means no payload; explicit null, strings (including encoded JSON) and arrays are rejected, never parsed or coerced.
    public static JsonObject? OptionalObject(JsonObject args,string key) {
        if(!args.TryGetPropertyValue(key,out var node)) return null;
        return node as JsonObject??throw new ArgumentException(ObjectShapeError(key,node));
    }
    public static JsonObject RequiredObject(JsonObject args,string key)=>OptionalObject(args,key)??throw new ArgumentException(ObjectShapeError(key,null));
    public static string ObjectShapeError(string key,JsonNode? node)=>
        key+" must be a JSON object; received "+ShapeName(node)+". Pass nested values directly as an object, not as an encoded JSON string or array. Nothing was dispatched to Minecraft.";
    private static string ShapeName(JsonNode? node)=>node switch {null=>"null or nothing",JsonArray=>"an array",JsonObject=>"an object",
        JsonValue v=>v.GetValueKind() switch {System.Text.Json.JsonValueKind.String=>"a string",System.Text.Json.JsonValueKind.Number=>"a number",System.Text.Json.JsonValueKind.True or System.Text.Json.JsonValueKind.False=>"a boolean",_=>"a non-object value"},
        _=>"a non-object value"};
    private sealed class Session(string id,string connection,string purpose,string mode,BridgeClient bridge,int authoritySeconds) {
        public string Id=id,Connection=connection,Purpose=purpose,Mode=mode;
        public BridgeClient Bridge=bridge;
        public string? Token;
        public readonly long Started=Stopwatch.GetTimestamp(); public long LastUse=Stopwatch.GetTimestamp(); public int AuthoritySeconds=authoritySeconds;
        public SemaphoreSlim Gate=new(1); public ConcurrentDictionary<string,Job> Jobs=new(); public volatile Job? ActiveJob;
        public Dictionary<string,JsonNode> Schemas=new(); public HashSet<string> ReadOnly=[];
        public ConcurrentBag<string> Gaps=[]; public bool ReportingFailed; public volatile bool Detached;
    }
    private sealed class Job(string id,string kind,string signature,int deadline) {
        public string Id=id,Kind=kind,Signature=signature;public int Deadline=deadline;public long Started=Stopwatch.GetTimestamp();
        public volatile string Status="SUBMITTING";public JsonObject Result=new();
        public TaskCompletionSource Changed=new(TaskCreationOptions.RunContinuationsAsynchronously);
        public bool Terminal=>Status is "SUCCEEDED" or "FAILED" or "CANCELLED" or "NEEDS_ATTENTION" or "TIMED_OUT";
        public JsonObject Snapshot()=>new() {["jobId"]=Id,["kind"]=Kind,["status"]=Status,["terminal"]=Terminal,["result"]=Result.DeepClone(),["verification"]="inspect returned action/plan postconditions; dispatch is not task success"};
    }
}

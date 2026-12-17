using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO.Pipes;
using System.Reflection;
using System.Text;
using System.Text.Json.Nodes;

namespace MinecraftControl;

public static class PipeFraming {
    public const int MaximumBytes=24*1024*1024;
    public static async Task<JsonObject> Read(Stream stream,CancellationToken ct) {
        byte[] header=new byte[4]; await stream.ReadExactlyAsync(header,ct);
        int size=System.Buffers.Binary.BinaryPrimitives.ReadInt32LittleEndian(header);
        if(size<2 || size>MaximumBytes) throw new IOException("Invalid IPC message length");
        byte[] data=new byte[size]; await stream.ReadExactlyAsync(data,ct);
        return JsonNode.Parse(data)?.AsObject()??throw new IOException("Invalid IPC object");
    }
    public static async Task Write(Stream stream,JsonObject value,SemaphoreSlim gate,CancellationToken ct) {
        byte[] data=Encoding.UTF8.GetBytes(value.ToJsonString());
        if(data.Length>MaximumBytes) throw new IOException("IPC message limit exceeded");
        byte[] header=new byte[4];System.Buffers.Binary.BinaryPrimitives.WriteInt32LittleEndian(header,data.Length);
        await gate.WaitAsync(ct);
        try {await stream.WriteAsync(header,ct);await stream.WriteAsync(data,ct);await stream.FlushAsync(ct);}
        finally {gate.Release();}
    }
}
public static class BrokerHost {
    private static int connections;
    public static async Task Run(PrivateStore store,CancellationToken ct) {
        using var singleton=new Mutex(true,"Local\\"+store.PipeName,out bool created);
        if(!created) return;
        var broker=new Broker(store);
        while(!ct.IsCancellationRequested) {
            var pipe=new NamedPipeServerStream(store.PipeName,PipeDirection.InOut,16,PipeTransmissionMode.Byte,
                PipeOptions.Asynchronous|PipeOptions.CurrentUserOnly);
            try {
                using var idle=CancellationTokenSource.CreateLinkedTokenSource(ct);idle.CancelAfter(TimeSpan.FromSeconds(30));
                try {await pipe.WaitForConnectionAsync(idle.Token);}
                catch(OperationCanceledException) when(!ct.IsCancellationRequested) {pipe.Dispose();if(Volatile.Read(ref connections)==0)return;continue;}
                Interlocked.Increment(ref connections);_ = Connection(pipe,broker,ct);
            }
            catch {pipe.Dispose();throw;}
        }
    }
    private static async Task Connection(NamedPipeServerStream pipe,Broker broker,CancellationToken stopping) {
        string connection=Guid.NewGuid().ToString();
        using var lifetime=CancellationTokenSource.CreateLinkedTokenSource(stopping);
        using var writer=new SemaphoreSlim(1); using var pending=new SemaphoreSlim(8);
        var calls=new ConcurrentBag<Task>();
        try {
            while(pipe.IsConnected) {
                // A dead/stuck adapter is not allowed to keep renewing a game lease.
                using var timeout=CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token); timeout.CancelAfter(10000);
                var message=await PipeFraming.Read(pipe,timeout.Token);
                if(message["operation"]?.ToString()=="ping") continue;
                await pending.WaitAsync(lifetime.Token);
                var task=Handle(message);calls.Add(task);
            }
        } catch(Exception ex) when(ex is IOException or OperationCanceledException or System.Text.Json.JsonException) { }
        finally {
            lifetime.Cancel();
            try {await Task.WhenAll(calls);}catch { /* best-effort drain of in-flight calls on pipe close */ }
            try {await broker.Disconnected(connection);}finally {pipe.Dispose();Interlocked.Decrement(ref connections);}
        }
        async Task Handle(JsonObject message) {
            var reply=new JsonObject {["id"]=message["id"]?.DeepClone()};
            try {reply["result"]=await broker.Call(connection,Broker.Required(message,"operation"),Broker.OptionalObject(message,"arguments")??new(),lifetime.Token);}
            catch(ArgumentException ex) {reply["error"]=ex.Message;reply["code"]="invalid_arguments";}
            catch(Exception ex) {reply["error"]="Companion could not complete the operation ("+ex.GetType().Name+")";reply["code"]="needs_attention";}
            try {await PipeFraming.Write(pipe,reply,writer,lifetime.Token);}catch {lifetime.Cancel();}
            finally {pending.Release();}
        }
    }
}
// Setup diagnostics are allowlisted: only these fixed codes and texts may reach stderr, never raw exception text.
public sealed class CompanionSetupException:Exception {
    public string Code {get;}
    private CompanionSetupException(string code,string recovery):base(recovery) {Code=code;}
    public static CompanionSetupException BrokerBuildMismatch()=>new("broker_build_mismatch",
        "A different Minecraft Control build already owns this user's broker for this shadow workspace, so this adapter was rejected and nothing was stopped. "+
        "Detach or stop existing Minecraft Control sessions, then close the MCP clients or adapters still using the other build. "+
        "The idle broker exits on its own about 30 seconds after its last adapter disconnects; then retry. Do not kill the broker while a session may hold a game lease.");
    public static CompanionSetupException BrokerUnavailable()=>new("broker_unavailable",
        "The per-user Minecraft Control broker could not be started or reached. Verify the companion build and shadow workspace, then retry. Nothing was stopped.");
}
public sealed class PipeClient: IAsyncDisposable {
    private readonly NamedPipeClientStream pipe;
    private readonly SemaphoreSlim writer=new(1);
    private readonly ConcurrentDictionary<string,TaskCompletionSource<JsonObject>> replies=new();
    private readonly CancellationTokenSource lifetime=new();
    private readonly Task reader,heartbeat;
    private PipeClient(NamedPipeClientStream pipe) {this.pipe=pipe;reader=Read();heartbeat=Heartbeat();}
    public static async Task<PipeClient> Connect(PrivateStore store) {
        for(int attempt=0;attempt<30;attempt++) {
            var pipe=new NamedPipeClientStream(".",store.PipeName,PipeDirection.InOut,PipeOptions.Asynchronous|PipeOptions.CurrentUserOnly);
            try {
                await pipe.ConnectAsync(250);var client=new PipeClient(pipe);
                var hello=await client.Call("hello",new());
                if(hello["result"]?["buildId"]?.ToString()!=typeof(Broker).Assembly.ManifestModule.ModuleVersionId.ToString()) {
                    // Reject rather than share a broker across builds; never stop the other broker.
                    await client.DisposeAsync();throw CompanionSetupException.BrokerBuildMismatch();
                }
                return client;
            }
            catch(TimeoutException) {pipe.Dispose();}
            if(attempt==0) {
                var start=new ProcessStartInfo(Environment.ProcessPath!) {UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden};
                if(Path.GetFileNameWithoutExtension(Environment.ProcessPath!).Equals("dotnet",StringComparison.OrdinalIgnoreCase)) start.ArgumentList.Add(Assembly.GetExecutingAssembly().Location);
                start.ArgumentList.Add("broker");start.ArgumentList.Add("--shadow");start.ArgumentList.Add(store.Root);
                using var child=Process.Start(start)??throw CompanionSetupException.BrokerUnavailable();
            }
        }
        throw CompanionSetupException.BrokerUnavailable();
    }
    public async Task<JsonObject> Call(string operation,JsonObject args,CancellationToken ct=default) {
        lifetime.Token.ThrowIfCancellationRequested();
        string id=Guid.NewGuid().ToString();var completion=new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        replies[id]=completion;
        try {
            await PipeFraming.Write(pipe,new JsonObject {["id"]=id,["operation"]=operation,["arguments"]=args.DeepClone()},writer,ct);
            return await completion.Task.WaitAsync(TimeSpan.FromSeconds(45),ct);
        } finally {replies.TryRemove(id,out _);}
    }
    private async Task Read() {
        try {while(!lifetime.IsCancellationRequested) {var result=await PipeFraming.Read(pipe,lifetime.Token);if(replies.TryRemove(result["id"]!.ToString(),out var target)) target.TrySetResult(result);}}
        catch(Exception ex) {lifetime.Cancel();foreach(var reply in replies.Values) reply.TrySetException(new IOException("Broker connection ended; existing mutations must not be replayed",ex));}
    }
    private async Task Heartbeat() {
        try {while(!lifetime.IsCancellationRequested) {await Task.Delay(2000,lifetime.Token);await PipeFraming.Write(pipe,new JsonObject {["operation"]="ping"},writer,lifetime.Token);}}
        catch {lifetime.Cancel();pipe.Dispose();}
    }
    public async ValueTask DisposeAsync() {lifetime.Cancel();pipe.Dispose();try {await Task.WhenAll(reader,heartbeat);}catch { /* best-effort drain during pipe client disposal */ }writer.Dispose();lifetime.Dispose();}
}

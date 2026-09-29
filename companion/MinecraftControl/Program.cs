using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using System.Text.Json.Nodes;

namespace MinecraftControl;
public static class Program {
    public static async Task<int> Main(string[] args) {
        try {
            if(args.Length<3 || args[1]!="--shadow") {Console.Error.WriteLine("Usage: MinecraftControl <mcp|broker|rpc> --shadow <verified-shadow-workspace>");return 2;}
            var store=new PrivateStore(args[2]);
            if(args[0]=="ui") {await PreviewWindow.Run(store);return 0;}
            if(args[0]=="broker") {await BrokerHost.Run(store,CancellationToken.None);return 0;}
            await using var pipe=await PipeClient.Connect(store);
            if(args[0]=="rpc") {
                while(await Console.In.ReadLineAsync() is {} line) {
                    JsonObject result;
                    try {
                        var call=JsonNode.Parse(line) as JsonObject??throw new ArgumentException("Each RPC line must be a JSON object");
                        result=await pipe.Call(Broker.Required(call,"operation"),Broker.OptionalObject(call,"arguments")??new());
                    }
                    // A malformed line is rejected locally and never reaches the broker; the session continues.
                    catch(ArgumentException ex) {result=new JsonObject {["error"]=ex.Message,["code"]="invalid_arguments"};}
                    catch(System.Text.Json.JsonException) {result=new JsonObject {["error"]="RPC line is not valid JSON",["code"]="invalid_arguments"};}
                    Console.WriteLine(result.ToJsonString());
                }
                return 0;
            }
            if(args[0]!="mcp") return 2;
            var builder=Host.CreateApplicationBuilder();
            builder.Logging.ClearProviders();builder.Logging.AddConsole(options=>options.LogToStandardErrorThreshold=LogLevel.Trace);
            builder.Services.AddSingleton(pipe);
            AddMcp(builder.Services).WithStdioServerTransport();
            await builder.Build().RunAsync();return 0;
        }
        catch(CompanionSetupException ex) {Console.Error.WriteLine("Minecraft Control setup blocked ("+ex.Code+"): "+ex.Message);return 1;}
        catch(Exception ex) {Console.Error.WriteLine("Minecraft Control failed: "+ex.GetType().Name+". Verify shadow identity and local setup.");return 1;}
    }
    // Shared by the stdio entry point and the isolated MCP contract tests so both bind identical tools and schemas.
    public static IMcpServerBuilder AddMcp(IServiceCollection services)=>
        MinecraftTools.RequireObjectParameters(services.AddMcpServer(options=>options.ServerInstructions=MinecraftTools.RoutingInstructions)
            .WithToolsFromAssembly(typeof(MinecraftTools).Assembly));
}

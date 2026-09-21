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
                    var call=JsonNode.Parse(line)!.AsObject();
                    var result=await pipe.Call(Broker.Required(call,"operation"),call["arguments"]?.AsObject()??new());
                    Console.WriteLine(result.ToJsonString());
                }
                return 0;
            }
            if(args[0]!="mcp") return 2;
            var builder=Host.CreateApplicationBuilder();
            builder.Logging.ClearProviders();builder.Logging.AddConsole(options=>options.LogToStandardErrorThreshold=LogLevel.Trace);
            builder.Services.AddSingleton(pipe);
            builder.Services.AddMcpServer(options=>options.ServerInstructions=MinecraftTools.RoutingInstructions)
                .WithStdioServerTransport().WithToolsFromAssembly();
            await builder.Build().RunAsync();return 0;
        } catch(Exception ex) {Console.Error.WriteLine("Minecraft Control failed: "+ex.GetType().Name+". Verify shadow identity and local setup.");return 1;}
    }
}

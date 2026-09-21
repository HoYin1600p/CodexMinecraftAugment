using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace MinecraftControl;

/// <summary>Optional local viewer and independent Take Over button. It never sends game input.</summary>
public static class PreviewWindow {
    public static Task Run(PrivateStore store) {
        var completion=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var thread=new Thread(() => {
            try {var app=new Application();app.Run(Create(store));completion.TrySetResult();}
            catch(Exception ex) {completion.TrySetException(ex);}
        });thread.SetApartmentState(ApartmentState.STA);thread.Start();return completion.Task;
    }
    private static Window Create(PrivateStore store) {
        var window=new Window {Title="CMA Minecraft Control",Width=850,Height=620,ShowActivated=false};
        var root=new DockPanel {Margin=new Thickness(12)};window.Content=root;
        var controls=new StackPanel {Orientation=Orientation.Horizontal};DockPanel.SetDock(controls,Dock.Top);root.Children.Add(controls);
        var instances=new ComboBox {Width=300,DisplayMemberPath="Name",Margin=new Thickness(4)};controls.Children.Add(instances);
        var refresh=new Button {Content="Refresh",Margin=new Thickness(4),Padding=new Thickness(8)};controls.Children.Add(refresh);
        var capture=new Button {Content="Snapshot",Margin=new Thickness(4),Padding=new Thickness(8)};controls.Children.Add(capture);
        var takeover=new Button {Content="Take Over / Stop",Margin=new Thickness(4),Padding=new Thickness(8)};controls.Children.Add(takeover);
        var preview=new CheckBox {Content="1 FPS preview",Margin=new Thickness(8)};controls.Children.Add(preview);
        var status=new TextBlock {Text="Preview is off. Capture requires active background mode; never used during strict benchmarks.",TextWrapping=TextWrapping.Wrap,Margin=new Thickness(4)};
        DockPanel.SetDock(status,Dock.Bottom);root.Children.Add(status);
        var picture=new Image {Stretch=System.Windows.Media.Stretch.Uniform};root.Children.Add(picture);
        PipeClient? client=null;string? session=null,key=null;bool busy=false;bool closing=false;
        var timer=new DispatcherTimer {Interval=TimeSpan.FromSeconds(1)};
        async Task Refresh() {
            client??=await PipeClient.Connect(store);
            var data=await client.Call("instances",new());
            instances.ItemsSource=data["result"]?["instances"]?.AsArray().Select(i=>new Item(i!["instanceKey"]!.ToString(),i["name"]!.ToString())).ToArray();
            status.Text="Select one exact instance. Snapshot observes only that Minecraft window.";
        }
        async Task Snapshot(bool ephemeral=false) {
            if(busy || closing || instances.SelectedItem is not Item selected)return;busy=true;
            try {
                client??=await PipeClient.Connect(store);
                if(session==null || key!=selected.Key) {
                    if(session!=null) await client.Call("detach",new JsonObject {["sessionId"]=session,["gapReview"]="no_gaps"});
                    var attached=await client.Call("attach",new JsonObject {["instanceKey"]=selected.Key,["purpose"]="User-requested local preview",["mode"]="observe"});
                    session=attached["result"]?["sessionId"]?.ToString();key=selected.Key;
                    if(session==null) {status.Text=attached.ToJsonString();preview.IsChecked=false;return;}
                }
                var result=await client.Call("observe",new JsonObject {["sessionId"]=session,["windowCapture"]=true,["preview"]=ephemeral});
                if(result["result"]?["imageBase64"] is {} encoded) {
                    using var stream=new MemoryStream(Convert.FromBase64String(encoded.ToString()));
                    var bitmap=new BitmapImage();bitmap.BeginInit();bitmap.CacheOption=BitmapCacheOption.OnLoad;bitmap.StreamSource=stream;bitmap.EndInit();bitmap.Freeze();picture.Source=bitmap;
                    status.Text="Selected-window frame at "+result["result"]?["capturedAt"]+". Pixel content is not a verified task postcondition.";
                } else {status.Text=result.ToJsonString();preview.IsChecked=false;}
            } catch(Exception ex) {status.Text="Preview unavailable: "+ex.GetType().Name;preview.IsChecked=false;}
            finally {busy=false;}
        }
        refresh.Click+=async (_,_)=>{try {await Refresh();}catch(Exception ex) {status.Text=ex.GetType().Name;}};
        capture.Click+=async (_,_)=>await Snapshot();
        takeover.Click+=async (_,_)=>{
            preview.IsChecked=false;
            if(instances.SelectedItem is not Item selected)return;
            try {client??=await PipeClient.Connect(store);status.Text=(await client.Call("takeover",new JsonObject {["instanceKey"]=selected.Key})).ToJsonString();}
            catch(Exception ex) {status.Text="Takeover needs attention: "+ex.GetType().Name;}
        };
        timer.Tick+=async (_,_)=>{if(preview.IsChecked==true)await Snapshot(true);};timer.Start();
        window.Loaded+=async (_,_)=>{try {await Refresh();}catch(Exception ex){status.Text=ex.GetType().Name;}};
        window.Closed+=async (_,_)=>{closing=true;timer.Stop();if(client!=null)await client.DisposeAsync();};
        return window;
    }
    private sealed record Item(string Key,string Name);
}

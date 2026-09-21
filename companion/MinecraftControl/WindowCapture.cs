using System.Runtime.InteropServices;
using Windows.Graphics.Capture;
using Windows.Graphics.DirectX;
using Windows.Graphics.DirectX.Direct3D11;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace MinecraftControl;

/// <summary>Selected-HWND WGC only. No desktop capture, focus changes, input injection or cursor capture.</summary>
public static class WindowCapture {
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(nint hwnd,out uint pid);
    [DllImport("user32.dll")] private static extern bool IsWindow(nint hwnd);
    [DllImport("user32.dll")] private static extern bool IsIconic(nint hwnd);
    [DllImport("combase.dll",CharSet=CharSet.Unicode)] private static extern int WindowsCreateString(string value,int length,out nint result);
    [DllImport("combase.dll")] private static extern int WindowsDeleteString(nint value);
    [DllImport("combase.dll")] private static extern int RoGetActivationFactory(nint name,in Guid iid,out nint result);
    [DllImport("d3d11.dll")] private static extern int D3D11CreateDevice(nint adapter,int driverType,nint software,uint flags,nint levels,uint levelCount,uint sdkVersion,out nint device,out int featureLevel,out nint context);
    [DllImport("d3d11.dll")] private static extern int CreateDirect3D11DeviceFromDXGIDevice(nint device,out nint result);
    [ComImport,Guid("3628E81B-3CAC-4C60-B7F4-23CE0E0C3356"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ICaptureInterop {
        [PreserveSig] int CreateForWindow(nint hwnd,in Guid iid,out nint result);
        [PreserveSig] int CreateForMonitor(nint monitor,in Guid iid,out nint result);
    }
    public static void Validate(nint hwnd,int expectedPid) {
        if(hwnd==0 || !IsWindow(hwnd) || GetWindowThreadProcessId(hwnd,out uint pid)==0 || pid!=(uint)expectedPid)
            throw new InvalidOperationException("Selected HWND no longer belongs to the attached Minecraft process");
        if(IsIconic(hwnd)) throw new InvalidOperationException("render_unavailable: minimized window capture is not supported; do not reuse a stale image");
    }
    private static GraphicsCaptureItem Item(nint hwnd) {
        string name="Windows.Graphics.Capture.GraphicsCaptureItem";
        Marshal.ThrowExceptionForHR(WindowsCreateString(name,name.Length,out var hstring));
        nint factory=0,item=0;
        try {
            Marshal.ThrowExceptionForHR(RoGetActivationFactory(hstring,typeof(ICaptureInterop).GUID,out factory));
            var interop=(ICaptureInterop)Marshal.GetObjectForIUnknown(factory);
            try {Marshal.ThrowExceptionForHR(interop.CreateForWindow(hwnd,new Guid("79C3F95B-31F7-4EC2-A464-632EF5D30760"),out item));}
            finally {Marshal.ReleaseComObject(interop);}
            return WinRT.MarshalInspectable<GraphicsCaptureItem>.FromAbi(item);
        } finally {if(item!=0)Marshal.Release(item);if(factory!=0)Marshal.Release(factory);WindowsDeleteString(hstring);}
    }
    private static IDirect3DDevice Device() {
        nint device=0,context=0,dxgi=0,projected=0;
        try {
            Marshal.ThrowExceptionForHR(D3D11CreateDevice(0,1,0,0x20,0,0,7,out device,out _,out context));
            var iid=new Guid("54EC77FA-1377-44E6-8C32-88FD5F44C84C");Marshal.ThrowExceptionForHR(Marshal.QueryInterface(device,in iid,out dxgi));
            Marshal.ThrowExceptionForHR(CreateDirect3D11DeviceFromDXGIDevice(dxgi,out projected));
            return WinRT.MarshalInterface<IDirect3DDevice>.FromAbi(projected);
        } finally {if(projected!=0)Marshal.Release(projected);if(dxgi!=0)Marshal.Release(dxgi);if(context!=0)Marshal.Release(context);if(device!=0)Marshal.Release(device);}
    }
    public static async Task<(byte[] Png,int Width,int Height,long FrameTicks)> Capture(nint hwnd,int pid,CancellationToken ct) {
        Validate(hwnd,pid);
        if(!GraphicsCaptureSession.IsSupported()) throw new InvalidOperationException("Selected-window WGC is not supported on this machine");
        var item=Item(hwnd);
        if(item.Size.Width<=0 || item.Size.Height<=0 || (long)item.Size.Width*item.Size.Height>33_554_432) throw new InvalidOperationException("Unsupported window capture dimensions");
        using var device=Device();
        using var pool=Direct3D11CaptureFramePool.CreateFreeThreaded(device,DirectXPixelFormat.B8G8R8A8UIntNormalized,2,item.Size);
        using var session=pool.CreateCaptureSession(item);session.IsCursorCaptureEnabled=false;
        var completion=new TaskCompletionSource<Direct3D11CaptureFrame>(TaskCreationOptions.RunContinuationsAsynchronously);
        object gate=new();bool finished=false;
        Direct3D11CaptureFrame? acquired=null;
        void Arrived(Direct3D11CaptureFramePool sender,object _) {
            lock(gate) {
                if(finished)return;
                try {
                    var frame=sender.TryGetNextFrame();if(frame==null)return;
                    finished=true;completion.TrySetResult(frame);
                } catch(Exception exception) {finished=true;completion.TrySetException(exception);}
            }
        }
        pool.FrameArrived+=Arrived;
        try {
            session.StartCapture();
            using var frame=await completion.Task.WaitAsync(TimeSpan.FromSeconds(5),ct);
            acquired=frame;
            Validate(hwnd,pid);
            if(frame.ContentSize.Width!=item.Size.Width || frame.ContentSize.Height!=item.Size.Height) throw new InvalidOperationException("Window resized during capture; observe again");
            using var bitmap=await SoftwareBitmap.CreateCopyFromSurfaceAsync(frame.Surface,BitmapAlphaMode.Premultiplied).AsTask(ct);
            using var stream=new InMemoryRandomAccessStream();
            var encoder=await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId,stream).AsTask(ct);
            encoder.SetSoftwareBitmap(bitmap);await encoder.FlushAsync().AsTask(ct);
            if(stream.Size>16_777_216) throw new InvalidOperationException("Captured image exceeds artifact limit");
            using var input=stream.GetInputStreamAt(0);using var reader=new DataReader(input);
            await reader.LoadAsync((uint)stream.Size).AsTask(ct);var bytes=new byte[(int)stream.Size];reader.ReadBytes(bytes);
            Validate(hwnd,pid);
            return (bytes,frame.ContentSize.Width,frame.ContentSize.Height,frame.SystemRelativeTime.Ticks);
        } finally {
            lock(gate) {finished=true;pool.FrameArrived-=Arrived;}
            // If timeout raced a frame, its owner must still be disposed.
            if(completion.Task.IsCompletedSuccessfully && !ReferenceEquals(acquired,completion.Task.Result)) completion.Task.Result.Dispose();
        }
    }
}

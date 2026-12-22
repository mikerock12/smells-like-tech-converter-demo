using System.Numerics;
using System.Runtime.InteropServices;
using SmellsLikeTech.Converter.Desktop.Services;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Vortice.DXGI;
using Windows.Media.Playback;
using WinRT;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>Aplica filtros no Direct2D sobre o quadro do decodificador, com as superfícies na GPU.</summary>
internal sealed class PlayerVideoFilters : IDisposable
{
    private readonly MediaPlayer player;
    private readonly Image image;
    private readonly PlayerVideoGpu frames;
    private readonly Action reportFailure;
    private SurfaceImageSource? source;
    private SurfaceDrawing? surface;
    private PlayerVideoLook look = new();
    private bool disposed;
    private int framePending;
    private uint width;
    private uint height;

    public PlayerVideoFilters(MediaPlayer player, Image image, Action reportFailure)
    {
        this.player = player;
        this.image = image;
        this.reportFailure = reportFailure;
        frames = new PlayerVideoGpu();
        player.VideoFrameAvailable += OnFrame;
        try { player.IsVideoFrameServerEnabled = true; }
        catch
        {
            player.VideoFrameAvailable -= OnFrame;
            frames.Dispose();
            throw;
        }
    }

    public void Update(PlayerVideoLook value)
    {
        if (value == look) return;
        look = value;
        if (source is not null) Draw();
    }

    private void OnFrame(MediaPlayer sender, object args)
    {
        if (Interlocked.Exchange(ref framePending, 1) == 1) return;
        if (!image.DispatcherQueue.TryEnqueue(() =>
        {
            Interlocked.Exchange(ref framePending, 0);
            if (!disposed) Draw();
        })) Interlocked.Exchange(ref framePending, 0);
    }

    private void Draw()
    {
        try
        {
            var playback = player.PlaybackSession;
            var w = playback.NaturalVideoWidth;
            var h = playback.NaturalVideoHeight;
            if (w == 0 || h == 0) return;
            if (playback.IsProtected) { reportFailure(); return; }
            if (surface is null || w != width || h != height)
            {
                surface?.Dispose();
                source = new SurfaceImageSource(checked((int)w), checked((int)h), true);
                surface = new SurfaceDrawing(source, frames.DxgiDevice, (int)w, (int)h);
                frames.Resize(w, h);
                width = w;
                height = h;
            }
            player.CopyFrameToVideoSurface(frames.Frame);
            using var target = surface.BeginDraw(out var offset);
            try { frames.Draw(target, offset, look); }
            finally { surface.EndDraw(); }
            image.Source = source;
            image.Visibility = Visibility.Visible;
        }
        catch (Exception error) when (error is not OutOfMemoryException) { reportFailure(); }
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        player.VideoFrameAvailable -= OnFrame;
        try { player.IsVideoFrameServerEnabled = false; }
        finally
        {
            image.Visibility = Visibility.Collapsed;
            image.Source = null;
            surface?.Dispose();
            frames.Dispose();
        }
    }

    private sealed class SurfaceDrawing : IDisposable
    {
        private static readonly Guid InterfaceId = new("e4cecd6c-f14b-4f46-83c3-8bbda27c6504");
        private readonly nint native;
        private readonly NativeRect bounds;
        private readonly End finish;

        [StructLayout(LayoutKind.Sequential)]
        private readonly record struct NativeRect(int Left, int Top, int Right, int Bottom);

        [StructLayout(LayoutKind.Sequential)]
        private readonly record struct NativePoint(int X, int Y);

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate int Device(nint self, nint device);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate int Begin(nint self, NativeRect bounds, out nint surface, out NativePoint offset);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        private delegate int End(nint self);

        private T Method<T>(int slot) where T : Delegate =>
            Marshal.GetDelegateForFunctionPointer<T>(Marshal.ReadIntPtr(Marshal.ReadIntPtr(native), slot * IntPtr.Size));

        public SurfaceDrawing(SurfaceImageSource surface, IDXGIDevice device, int width, int height)
        {
            var id = InterfaceId;
            Marshal.ThrowExceptionForHR(Marshal.QueryInterface(((IWinRTObject)surface).NativeObject.ThisPtr, in id, out native));
            try
            {
                Marshal.ThrowExceptionForHR(Method<Device>(3)(native, device.NativePointer));
                finish = Method<End>(5);
                bounds = new NativeRect(0, 0, width, height);
            }
            catch { Marshal.Release(native); throw; }
        }

        public IDXGISurface BeginDraw(out Vector2 offset)
        {
            Marshal.ThrowExceptionForHR(Method<Begin>(4)(native, bounds, out var result, out var origin));
            offset = new Vector2(origin.X, origin.Y);
            return new IDXGISurface(result);
        }

        public void EndDraw() => Marshal.ThrowExceptionForHR(finish(native));
        public void Dispose() => Marshal.Release(native);
    }
}

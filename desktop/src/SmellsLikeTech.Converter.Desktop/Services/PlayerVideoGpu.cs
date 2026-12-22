using System.Numerics;
using System.Runtime.InteropServices;
using Vortice.Direct2D1;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DCommon;
using Vortice.DXGI;
using Windows.Graphics.DirectX.Direct3D11;
using WinRT;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal sealed record PlayerVideoLook(float Brightness = 0, float Contrast = 0, float Saturation = 1,
    float Hue = 0, float Gamma = 1, float Temperature = 0, float Sharpness = 0, float Noise = 0,
    bool Deinterlace = false);

internal sealed class PlayerVideoGpu : IDisposable
{
    private readonly ID3D11Device device;
    private readonly ID2D1Device direct2d;
    private readonly ID2D1DeviceContext context;
    private ID2D1Bitmap1? video;
    private IDirect3DSurface? frame;
    private readonly List<IDisposable> resources = [];
    private ID2D1Image? graph;
    private PlayerVideoLook? configured;

    [DllImport("d3d11.dll", ExactSpelling = true)]
    private static extern int CreateDirect3D11SurfaceFromDXGISurface(nint surface, out nint result);

    public PlayerVideoGpu(DriverType driver = DriverType.Hardware)
    {
        device = D3D11.D3D11CreateDevice(driver, DeviceCreationFlags.BgraSupport);
        DxgiDevice = device.QueryInterface<IDXGIDevice>();
        direct2d = D2D1.D2D1CreateDevice(DxgiDevice);
        context = direct2d.CreateDeviceContext(DeviceContextOptions.None);
    }

    public IDXGIDevice DxgiDevice { get; }
    public IDirect3DSurface Frame => frame ?? throw new InvalidOperationException("Quadro indisponível");

    public void Resize(uint width, uint height)
    {
        ClearGraph();
        video?.Dispose();
        frame?.Dispose();
        video = null;
        frame = null;

        using var texture = device.CreateTexture2D(new Texture2DDescription(Format.B8G8R8A8_UNorm,
            width, height, 1, 1, BindFlags.RenderTarget | BindFlags.ShaderResource));
        using var surface = texture.QueryInterface<IDXGISurface>();
        Marshal.ThrowExceptionForHR(CreateDirect3D11SurfaceFromDXGISurface(surface.NativePointer, out var result));
        try { frame = MarshalInterface<IDirect3DSurface>.FromAbi(result); }
        finally { Marshal.Release(result); }
        video = context.CreateBitmapFromDxgiSurface(surface, new BitmapProperties1(new PixelFormat(Format.B8G8R8A8_UNorm, Vortice.DCommon.AlphaMode.Ignore)));
    }

    public void Draw(IDXGISurface target, Vector2 offset, PlayerVideoLook look)
    {
        using var output = context.CreateBitmapFromDxgiSurface(target, new BitmapProperties1(
            new PixelFormat(Format.B8G8R8A8_UNorm, Vortice.DCommon.AlphaMode.Premultiplied), 96, 96, BitmapOptions.Target | BitmapOptions.CannotDraw));
        if (graph is null || configured != look)
        {
            ClearGraph();
            graph = Graph(video ?? throw new InvalidOperationException("Quadro indisponível"), look);
            configured = look;
        }
        context.Target = output;
        context.BeginDraw();
        try { context.DrawImage(graph, offset, null, Vortice.Direct2D1.InterpolationMode.Linear, CompositeMode.SourceCopy); }
        finally
        {
            try { context.EndDraw().CheckError(); }
            finally { context.Target = null; }
        }
    }

    private ID2D1Image Graph(ID2D1Image current, PlayerVideoLook look)
    {
        void Link(ID2D1Effect effect)
        {
            resources.Add(effect);
            effect.SetInput(0, current, true);
            current = effect.Output;
            resources.Add(current);
        }

        void Add(Guid kind, Action<ID2D1Effect> configure)
        {
            var effect = new ID2D1Effect(context.CreateEffect(kind));
            Link(effect);
            configure(effect);
        }

        if (look.Deinterlace) Link(new Vortice.Direct2D1.Effects.ConvolveMatrix(context)
        {
            KernelSizeX = 1, KernelSizeY = 3, KernelMatrix = [.5f, 0f, .5f], BorderMode = BorderMode.Hard,
        });
        if (look.Noise > 0) Add(EffectGuids.GaussianBlur, e => e.SetValue((int)GaussianBlurProperties.StandardDeviation, look.Noise));
        if (look.Sharpness > 0) Add(EffectGuids.Sharpen, e => e.SetValue((int)SharpenProperties.Sharpness, look.Sharpness));
        if (look.Contrast != 0) Add(EffectGuids.Contrast, e => e.SetValue((int)ContrastProperties.Contrast, look.Contrast));
        if (look.Saturation != 1) Add(EffectGuids.Saturation, e => e.SetValue((int)SaturationProperties.Saturation, look.Saturation));
        if (look.Hue != 0) Add(EffectGuids.HueRotation, e => e.SetValue((int)HueRotationProperties.Angle, look.Hue * 180 / MathF.PI));
        if (look.Gamma != 1 || look.Brightness != 0 || look.Temperature != 0) Add(EffectGuids.GammaTransfer, e =>
        {
            e.SetValue((int)GammaTransferProperties.RedExponent, 1 / look.Gamma);
            e.SetValue((int)GammaTransferProperties.GreenExponent, 1 / look.Gamma);
            e.SetValue((int)GammaTransferProperties.BlueExponent, 1 / look.Gamma);
            e.SetValue((int)GammaTransferProperties.RedOffset, look.Brightness + look.Temperature * .14f);
            e.SetValue((int)GammaTransferProperties.GreenOffset, look.Brightness);
            e.SetValue((int)GammaTransferProperties.BlueOffset, look.Brightness - look.Temperature * .14f);
            e.SetValue((int)GammaTransferProperties.ClampOutput, true);
        });
        return current;
    }

    private void ClearGraph()
    {
        graph = null;
        for (var index = resources.Count - 1; index >= 0; index--) resources[index].Dispose();
        resources.Clear();
    }

    public void Dispose()
    {
        ClearGraph();
        video?.Dispose();
        frame?.Dispose();
        context.Dispose();
        direct2d.Dispose();
        DxgiDevice.Dispose();
        device.Dispose();
    }
}

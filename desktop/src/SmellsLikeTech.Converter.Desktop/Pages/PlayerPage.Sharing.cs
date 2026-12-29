using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private async void OnMediaInfo(object sender, RoutedEventArgs args)
    {
        if (activeFile is not { } file) return;
        var lines = new List<string> { file.Name };
        try
        {
            lines.Add(file.ContentType);
            var data = await file.GetBasicPropertiesAsync();
            lines.Add($"{data.Size:N0} B · {data.DateModified:g}");
            var properties = await file.Properties.RetrievePropertiesAsync([
                "System.Media.Duration", "System.Video.FrameWidth", "System.Video.FrameHeight",
                "System.Image.HorizontalSize", "System.Image.VerticalSize",
                "System.Audio.SampleRate", "System.Audio.EncodingBitrate", "System.Music.Artist"]);
            object? Get(string key) => properties.TryGetValue(key, out var value) ? value : null;
            if (Get("System.Music.Artist") is string[] artists) lines.Add(string.Join(", ", artists));
            if (Get("System.Media.Duration") is ulong time) lines.Add($"{time / 1e7:F2} s");
            var width = Get("System.Video.FrameWidth") ?? Get("System.Image.HorizontalSize");
            var height = Get("System.Video.FrameHeight") ?? Get("System.Image.VerticalSize");
            if (width is not null && height is not null) lines.Add($"{width} × {height} px");
            if (Get("System.Audio.SampleRate") is uint rate) lines.Add($"{rate} Hz");
            if (Get("System.Audio.EncodingBitrate") is uint bitrate) lines.Add($"{bitrate / 1000} kb/s");
        }
        catch (Exception e) when (e is not OutOfMemoryException) { /* Metadados opcionais. */ }
        if (activeFile != file || XamlRoot is null) return;
        try
        {
            await new ContentDialog
            {
                XamlRoot = XamlRoot, Title = Linguagem.T("Informações da mídia"), CloseButtonText = Linguagem.T("Fechar"),
                Content = new TextBlock { Text = string.Join("\n", lines), TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true },
            }.ShowAsync();
        }
        catch (COMException) { /* Outra caixa de diálogo aberta. */ }
    }

    [ComImport, Guid("3A3DCD6C-3EAB-43DC-BCDE-45671CE800C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDataTransferManagerInterop
    {
        nint GetForWindow(nint window, [In] ref Guid iid);
        void ShowShareUIForWindow(nint window);
    }

    private DataTransferManager? shareManager;
    private StorageFile? sharedFile;

    private void DetachShare()
    {
        if (shareManager is not null) shareManager.DataRequested -= ProvideMedia;
        shareManager = null;
        sharedFile = null;
    }

    private void ProvideMedia(DataTransferManager sender, DataRequestedEventArgs args)
    {
        if (sharedFile is not { } file) return;
        DetachShare();
        args.Request.Data.Properties.Title = file.Name;
        args.Request.Data.SetStorageItems([file], readOnly: true);
        args.Request.Data.RequestedOperation = DataPackageOperation.Copy;
    }

    private void OnShareMedia(object sender, RoutedEventArgs args)
    {
        if (activeFile is not { } file || App.MainWindow is not { } window) return;
        try
        {
            DetachShare();
            var handle = WinRT.Interop.WindowNative.GetWindowHandle(window);
            var transfer = DataTransferManager.As<IDataTransferManagerInterop>();
            var iid = new Guid("A5CAEE9B-8708-49D1-8D36-67D25A8DA00C");
            var ptr = transfer.GetForWindow(handle, ref iid);
            try { shareManager = WinRT.MarshalInterface<DataTransferManager>.FromAbi(ptr); }
            finally { Marshal.Release(ptr); }
            sharedFile = file;
            shareManager.DataRequested += ProvideMedia;
            transfer.ShowShareUIForWindow(handle);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            DetachShare();
            Status.Text = Linguagem.T("Não foi possível compartilhar este arquivo.");
        }
    }
}

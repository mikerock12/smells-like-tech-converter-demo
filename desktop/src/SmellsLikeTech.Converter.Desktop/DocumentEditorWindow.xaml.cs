using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Engine.Documents;
using Windows.Storage.Pickers;

namespace SmellsLikeTech.Converter.Desktop;

/// <summary>
/// Editor de documentos do Windows: o mesmo editor do site e do Android (Assets/EditorDocumento,
/// gerado de lib/documento), numa WebView2 que só enxerga essa pasta. Esta janela abre, salva e
/// escolhe os arquivos pedidos pela página, sempre pelos seletores do Windows.
/// </summary>
public sealed partial class DocumentEditorWindow : Window
{
    private const string Host = "editor-documento.slt";
    private const int Limit = 32 * 1024 * 1024;
    private readonly string? initialPath;
    private bool dirty;
    private bool closeConfirmed;

    public DocumentEditorWindow(string? path)
    {
        InitializeComponent();
        initialPath = path;
        if (Content is FrameworkElement raiz && Linguagem.Pacotes.DaDireitaParaEsquerda) raiz.FlowDirection = FlowDirection.RightToLeft;
        Title = path is null ? Linguagem.T("Editor de documentos") : $"{Path.GetFileName(path)} — {Linguagem.T("Editor de documentos")}";
        var icon = BrandInfo.AssetPath("player-document.ico");
        if (!File.Exists(icon)) icon = BrandInfo.AssetPath("icon.ico");
        if (File.Exists(icon)) AppWindow.SetIcon(icon);
        var area = Microsoft.UI.Windowing.DisplayArea.GetFromWindowId(AppWindow.Id, Microsoft.UI.Windowing.DisplayAreaFallback.Primary).WorkArea;
        var width = Math.Max(760, area.Width * 8 / 10);
        var height = Math.Max(520, area.Height * 85 / 100);
        AppWindow.MoveAndResize(new Windows.Graphics.RectInt32(area.X + (area.Width - width) / 2, area.Y + (area.Height - height) / 2, width, height));
        AppWindow.Closing += OnClosing;
        RootGrid.Loaded += async (_, _) => await StartAsync();
    }

    private async Task StartAsync()
    {
        try
        {
            var data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SmellsLikeTechConverter", "WebView2");
            Directory.CreateDirectory(data);
            var environment = await CoreWebView2Environment.CreateWithOptionsAsync(null, data, new CoreWebView2EnvironmentOptions());
            await Web.EnsureCoreWebView2Async(environment);
            var core = Web.CoreWebView2;
            core.Settings.AreDevToolsEnabled = false;
            core.Settings.IsStatusBarEnabled = false;
            core.Settings.AreHostObjectsAllowed = false;
            core.Settings.IsGeneralAutofillEnabled = false;
            core.Settings.IsPasswordAutosaveEnabled = false;
            core.SetVirtualHostNameToFolderMapping(Host, BrandInfo.AssetPath("EditorDocumento"), CoreWebView2HostResourceAccessKind.Deny);
            // Nada sai do editor: nem links, nem janelas novas.
            core.NavigationStarting += (_, e) => { if (!e.Uri.StartsWith($"https://{Host}/", StringComparison.Ordinal)) e.Cancel = true; };
            core.NewWindowRequested += (_, e) => e.Handled = true;
            core.WebMessageReceived += (sender, e) => _ = ReceiveAsync(e.WebMessageAsJson);
            Web.Source = new Uri($"https://{Host}/index.html?idioma={Uri.EscapeDataString(Linguagem.Pacotes.Atual)}");
            Opening.Visibility = Visibility.Collapsed;
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            // Sem o WebView2 Runtime (Windows antigo sem o Edge): explica como resolver.
            OpeningText.Text = Linguagem.T("O editor de documentos precisa do Microsoft Edge WebView2 Runtime. Instale-o pelo site da Microsoft e abra de novo.");
            LogError("documento_webview", error.Message, error);
        }
    }

    private async Task ReceiveAsync(string json)
    {
        JsonObject? message;
        try { message = JsonNode.Parse(json) as JsonObject; }
        catch (JsonException) { return; }
        if (message is null) return;
        var id = message["id"]?.GetValue<int>();
        try
        {
            switch (message["tipo"]?.GetValue<string>())
            {
                case "pronto" when initialPath is not null:
                    var initial = await Task.Run(() => FileMessage(initialPath));
                    if (initial is not null) { initial["tipo"] = "abrir"; Post(initial); }
                    break;
                case "mudou":
                    dirty = message["ok"]?.GetValue<bool>() == true;
                    break;
                case "salvar" when id is int save:
                    Post(await SaveAsync(save, message));
                    break;
                case "escolher" when id is int pick:
                    Post(await PickAsync(pick));
                    break;
            }
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            LogError("documento_ponte", error.Message, error);
            if (id is int failed) Post(new JsonObject { ["tipo"] = "resposta", ["id"] = failed, ["ok"] = false, ["erro"] = Linguagem.T("Não deu para concluir a operação.") });
        }
    }

    private static void LogError(string area, string message, Exception error)
    {
        try { if (App.IsReady) App.Services.Log.Error(area, message, error); } catch (Exception) { }
    }

    private void Post(JsonObject message) => Web.CoreWebView2?.PostWebMessageAsJson(message.ToJsonString());

    /// <summary>O arquivo como a página espera: bytes em base64 e, para PDF e outros formatos, o texto extraído.</summary>
    private static JsonObject? FileMessage(string path)
    {
        var info = new FileInfo(path);
        if (!info.Exists || info.Length > Limit) return null;
        var bytes = File.ReadAllBytes(path);
        var message = new JsonObject { ["nome"] = info.Name, ["dados"] = Convert.ToBase64String(bytes) };
        var extension = info.Extension.ToLowerInvariant();
        string? text = extension switch
        {
            ".sltdoc" or ".docx" or ".txt" or ".md" or ".markdown" or ".json" => null,
            ".pdf" => string.Join("\n\n", PdfReader.ExtractPages(path, 2000, CancellationToken.None).Select(p => p.Text.Trim())),
            _ => bytes.Length <= PlayerDocumentReader.InputLimit ? PlayerDocumentReader.Read(bytes) : null,
        };
        if (text is not null) message["texto"] = text;
        return message;
    }

    private async Task<JsonObject> SaveAsync(int id, JsonObject message)
    {
        var name = message["nome"]?.GetValue<string>() ?? "documento";
        var bytes = Convert.FromBase64String(message["dados"]?.GetValue<string>() ?? "");
        var extension = Path.GetExtension(name).ToLowerInvariant();
        var picker = new FileSavePicker { SuggestedFileName = Path.GetFileNameWithoutExtension(name) };
        picker.FileTypeChoices.Add(extension switch
        {
            ".docx" => "Word",
            ".html" => "HTML",
            _ => Linguagem.T("Projeto do editor de documentos"),
        }, [extension.Length > 0 ? extension : ".sltdoc"]);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
        var target = await picker.PickSaveFileAsync();
        if (target is null) return new JsonObject { ["tipo"] = "resposta", ["id"] = id, ["ok"] = false, ["erro"] = "cancelado" };
        var temporary = target.Path + ".slt-tmp";
        await File.WriteAllBytesAsync(temporary, bytes);
        File.Move(temporary, target.Path, overwrite: true);
        return new JsonObject { ["tipo"] = "resposta", ["id"] = id, ["ok"] = true };
    }

    private async Task<JsonObject> PickAsync(int id)
    {
        var path = NativeFileDialog.PickFile(WinRT.Interop.WindowNative.GetWindowHandle(this), Linguagem.T("Abrir documento"),
        [
            new FileDialogFilter(Linguagem.T("Documentos"), [".sltdoc", ".docx", ".doc", ".odt", ".rtf", ".pdf", ".txt", ".md", ".markdown"]),
        ]);
        var file = path is null ? null : await Task.Run(() => FileMessage(path));
        if (file is null) return new JsonObject { ["tipo"] = "resposta", ["id"] = id, ["ok"] = false };
        file["tipo"] = "resposta";
        file["id"] = id;
        file["ok"] = true;
        return file;
    }

    private async void OnClosing(Microsoft.UI.Windowing.AppWindow sender, Microsoft.UI.Windowing.AppWindowClosingEventArgs args)
    {
        if (!dirty || closeConfirmed) return;
        args.Cancel = true;
        try
        {
            var dialog = new ContentDialog
            {
                XamlRoot = RootGrid.XamlRoot,
                Title = Linguagem.T("Sair sem salvar?"),
                Content = Linguagem.T("As mudanças deste documento ainda não foram salvas."),
                PrimaryButtonText = Linguagem.T("Sair sem salvar"),
                CloseButtonText = Linguagem.T("Continuar editando"),
                DefaultButton = ContentDialogButton.Close,
            };
            if (await dialog.ShowAsync() == ContentDialogResult.Primary) { closeConfirmed = true; Close(); }
        }
        catch (Exception error) when (error is not OutOfMemoryException) { LogError("documento_fechar", error.Message, error); }
    }
}

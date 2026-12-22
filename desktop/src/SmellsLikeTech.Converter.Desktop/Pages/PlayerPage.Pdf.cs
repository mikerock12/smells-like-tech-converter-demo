using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Printing;
using Windows.Data.Pdf;
using Windows.Graphics.Printing;
using Windows.Storage.Streams;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>PDF page text for selection and copy, and printing through the Windows print dialog.</summary>
public sealed partial class PlayerPage
{
    private const int PrintPageLimit = 500;
    private PrintDocument? printDocument;
    private PrintManager? printManager;
    private IPrintDocumentSource? printSource;
    private readonly List<UIElement> printPages = [];
    private int pageTextRequest;

    private async void OnPdfPageText(object sender, RoutedEventArgs args)
    {
        if (PdfPageText.IsChecked != true)
        {
            PdfText.Visibility = Visibility.Collapsed;
            Picture.Visibility = Visibility.Visible;
            await LoadPdfGlyphsAsync(generation, pdfRender, (int)page + 1);
            return;
        }
        await ShowPdfTextAsync();
    }

    /// <summary>Shows the text layer of the current page in a selectable read-only box.</summary>
    private async Task ShowPdfTextAsync()
    {
        if (pdf is null || activeFile is not { } file) return;
        var (selected, request, number) = (generation, ++pageTextRequest, (int)page + 1);
        try
        {
            using var fileStream = await file.OpenReadAsync();
            if (fileStream.Size > PreviewLimit) throw new IOException();
            using var stream = fileStream.AsStreamForRead();
            var text = await Task.Run(() => Engine.Documents.PdfReader.PageText(stream, number, CancellationToken.None));
            if (selected != generation || request != pageTextRequest || PdfPageText.IsChecked != true) return;
            PdfText.Text = text.Length > 0 ? text : Linguagem.T("Esta página não tem texto selecionável.");
            PdfText.Visibility = Visibility.Visible;
            Picture.Visibility = Visibility.Collapsed;
            ClearPdfSelectionLayer();
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            if (selected == generation) Status.Text = Linguagem.T("Não foi possível ler o texto desta página.");
        }
    }

    private async void OnPrintPdf(object sender, RoutedEventArgs args)
    {
        if (pdf is not { } doc || App.MainWindow is not { } window) return;
        if (doc.PageCount > PrintPageLimit)
        {
            Status.Text = string.Format(System.Globalization.CultureInfo.CurrentCulture, Linguagem.T("A impressão pelo Player aceita até {0} páginas."), PrintPageLimit);
            return;
        }
        PrintPdf.IsEnabled = false;
        var selected = generation;
        try
        {
            printPages.Clear();
            for (uint number = 0; number < doc.PageCount; number++)
            {
                using var current = doc.GetPage(number);
                using var bitmap = new InMemoryRandomAccessStream();
                // 150 dpi keeps print quality without holding the whole document at screen resolution.
                await current.RenderToStreamAsync(bitmap, new PdfPageRenderOptions
                {
                    DestinationWidth = (uint)Math.Max(1, current.Size.Width / 72 * 150),
                    DestinationHeight = (uint)Math.Max(1, current.Size.Height / 72 * 150),
                });
                if (selected != generation) return;
                var image = new BitmapImage();
                await image.SetSourceAsync(bitmap);
                printPages.Add(new Image { Source = image, Stretch = Microsoft.UI.Xaml.Media.Stretch.Uniform });
            }
            var handle = WinRT.Interop.WindowNative.GetWindowHandle(window);
            if (printDocument is null)
            {
                printDocument = new PrintDocument();
                printSource = printDocument.DocumentSource;
                printDocument.Paginate += (_, _) => printDocument.SetPreviewPageCount(printPages.Count, PreviewPageCountType.Final);
                printDocument.GetPreviewPage += (_, request) => printDocument.SetPreviewPage(request.PageNumber, printPages[request.PageNumber - 1]);
                printDocument.AddPages += (_, _) =>
                {
                    foreach (var element in printPages) printDocument.AddPage(element);
                    printDocument.AddPagesComplete();
                };
            }
            if (printManager is null)
            {
                printManager = PrintManagerInterop.GetForWindow(handle);
                printManager.PrintTaskRequested += OnPrintTaskRequested;
            }
            await PrintManagerInterop.ShowPrintUIForWindowAsync(handle);
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível abrir a impressão.");
        }
        finally { PrintPdf.IsEnabled = true; }
    }

    private void OnPrintTaskRequested(PrintManager sender, PrintTaskRequestedEventArgs args)
    {
        var name = activeFile?.Name ?? "PDF";
        var task = args.Request.CreatePrintTask(name, source => source.SetSource(printSource));
        task.Completed += (_, _) => Ui(printPages.Clear);
    }
}

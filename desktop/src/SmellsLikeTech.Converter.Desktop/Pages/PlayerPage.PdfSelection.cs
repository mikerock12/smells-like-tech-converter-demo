using Microsoft.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Core.Player;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.System;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Seleção de texto direto na página do PDF: arrastar (mouse ou dedo) seleciona, dois cliques pegam
/// a palavra, as alças nas pontas ajustam o começo e o fim, e o menu traz Copiar e Selecionar tudo.
/// A regra (letra sob o ponteiro, texto copiado, destaque) é a mesma do site e do Android.
/// </summary>
public sealed partial class PlayerPage
{
    private IReadOnlyList<PdfGlyph> pdfGlyphs = [];
    private int pdfSelectionStart = -1;
    private int pdfSelectionEnd = -1;
    private int pdfGlyphRequest;
    private enum PdfDrag { None, Text, StartHandle, EndHandle }
    private PdfDrag pdfDrag;
    private readonly SolidColorBrush pdfSelectionBrush = new(Windows.UI.Color.FromArgb(0x55, 0x3D, 0x8B, 0xFF));
    private readonly SolidColorBrush pdfHandleBrush = new(Windows.UI.Color.FromArgb(0xFF, 0x3D, 0x8B, 0xFF));

    private async Task LoadPdfGlyphsAsync(int selected, int render, int number)
    {
        ClearPdfSelectionLayer();
        if (pdf is null || activeFile is not { } file || rotation.Angle != 0) return;
        var request = ++pdfGlyphRequest;
        try
        {
            using var fileStream = await file.OpenReadAsync();
            if (fileStream.Size > PreviewLimit) return;
            using var stream = fileStream.AsStreamForRead();
            var glyphs = await Task.Run(() => Engine.Documents.PdfReader.PageGlyphs(stream, number, CancellationToken.None));
            if (selected != generation || render != pdfRender || request != pdfGlyphRequest || PdfPageText.IsChecked == true) return;
            pdfGlyphs = glyphs;
            PdfSelectionLayer.Visibility = glyphs.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            DrawPdfSelection();
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            // Sem as letras, a página continua visível; o "Texto da página" segue disponível.
        }
    }

    private void ClearPdfSelectionLayer()
    {
        pdfGlyphRequest++;
        pdfGlyphs = [];
        pdfSelectionStart = pdfSelectionEnd = -1;
        pdfDrag = PdfDrag.None;
        PdfSelectionLayer.Children.Clear();
        PdfSelectionLayer.Visibility = Visibility.Collapsed;
    }

    /// <summary>Retângulo da página dentro da imagem (Stretch Uniform centraliza e deixa margens).</summary>
    private Rect PdfPageRect()
    {
        if (Picture.Source is not Microsoft.UI.Xaml.Media.Imaging.BitmapSource source || source.PixelWidth <= 0 || source.PixelHeight <= 0)
            return default;
        var (aw, ah) = (PdfSelectionLayer.ActualWidth, PdfSelectionLayer.ActualHeight);
        if (aw <= 0 || ah <= 0) return default;
        var ratio = (double)source.PixelWidth / source.PixelHeight;
        var (w, h) = aw / ah > ratio ? (ah * ratio, ah) : (aw, aw / ratio);
        return new Rect((aw - w) / 2, (ah - h) / 2, w, h);
    }

    private int PdfGlyphAt(Point point)
    {
        var page = PdfPageRect();
        if (page.Width <= 0 || pdfGlyphs.Count == 0) return -1;
        return PdfTextSelection.GlyphAt(pdfGlyphs, (point.X - page.X) / page.Width, (point.Y - page.Y) / page.Height);
    }

    private void OnPdfLayerSizeChanged(object sender, SizeChangedEventArgs args) => DrawPdfSelection();

    private void DrawPdfSelection()
    {
        PdfSelectionLayer.Children.Clear();
        if (pdfSelectionStart < 0 || pdfGlyphs.Count == 0) return;
        var page = PdfPageRect();
        if (page.Width <= 0) return;
        var boxes = PdfTextSelection.Boxes(pdfGlyphs, pdfSelectionStart, pdfSelectionEnd);
        foreach (var box in boxes)
        {
            var rect = new Rectangle
            {
                Width = box.W * page.Width,
                Height = box.H * page.Height,
                Fill = pdfSelectionBrush,
                IsHitTestVisible = false,
            };
            Canvas.SetLeft(rect, page.X + box.X * page.Width);
            Canvas.SetTop(rect, page.Y + box.Y * page.Height);
            PdfSelectionLayer.Children.Add(rect);
        }
        if (boxes.Count == 0) return;
        AddPdfHandle(page.X + boxes[0].X * page.Width, page.Y + (boxes[0].Y + boxes[0].H) * page.Height, PdfDrag.StartHandle, Linguagem.T("Começo da seleção"));
        var last = boxes[^1];
        AddPdfHandle(page.X + (last.X + last.W) * page.Width, page.Y + (last.Y + last.H) * page.Height, PdfDrag.EndHandle, Linguagem.T("Fim da seleção"));
    }

    private void AddPdfHandle(double x, double y, PdfDrag kind, string name)
    {
        const double Size = 16;
        var handle = new Ellipse { Width = Size, Height = Size, Fill = pdfHandleBrush, Tag = kind };
        AutomationProperties.SetName(handle, name);
        Canvas.SetLeft(handle, x - Size / 2);
        Canvas.SetTop(handle, y);
        PdfSelectionLayer.Children.Add(handle);
    }

    private void OnPdfSelectionPressed(object sender, PointerRoutedEventArgs args)
    {
        var point = args.GetCurrentPoint(PdfSelectionLayer);
        if (point.Properties.IsRightButtonPressed) return;
        PdfSelectionLayer.Focus(FocusState.Pointer);
        if (args.OriginalSource is Ellipse { Tag: PdfDrag handle })
        {
            pdfDrag = handle;
        }
        else
        {
            var index = PdfGlyphAt(point.Position);
            if (index < 0) return;
            pdfDrag = PdfDrag.Text;
            pdfSelectionStart = pdfSelectionEnd = -1;
            pressedPdfGlyph = index;
            DrawPdfSelection();
        }
        PdfSelectionLayer.CapturePointer(args.Pointer);
        args.Handled = true;
    }

    private int pressedPdfGlyph = -1;

    private void OnPdfSelectionMoved(object sender, PointerRoutedEventArgs args)
    {
        if (pdfDrag == PdfDrag.None) return;
        var position = args.GetCurrentPoint(PdfSelectionLayer).Position;
        // As alças ficam logo abaixo do texto: o ponto mirado fica um pouco acima.
        if (pdfDrag != PdfDrag.Text) position = new Point(position.X, position.Y - 12);
        var index = PdfGlyphAt(position);
        if (index < 0) return;
        switch (pdfDrag)
        {
            case PdfDrag.Text:
                if (pdfSelectionStart < 0 && index == pressedPdfGlyph) return;
                pdfSelectionStart = pressedPdfGlyph;
                pdfSelectionEnd = index;
                break;
            case PdfDrag.StartHandle:
                (pdfSelectionStart, pdfSelectionEnd) = (index, Math.Max(pdfSelectionStart, pdfSelectionEnd));
                break;
            case PdfDrag.EndHandle:
                (pdfSelectionStart, pdfSelectionEnd) = (Math.Min(pdfSelectionStart, pdfSelectionEnd), index);
                break;
        }
        DrawPdfSelection();
        args.Handled = true;
    }

    private void OnPdfSelectionReleased(object sender, PointerRoutedEventArgs args)
    {
        if (pdfDrag == PdfDrag.None) return;
        pdfDrag = PdfDrag.None;
        PdfSelectionLayer.ReleasePointerCapture(args.Pointer);
        if (pdfSelectionStart >= 0) ShowPdfSelectionMenu(args.GetCurrentPoint(PdfSelectionLayer).Position);
        args.Handled = true;
    }

    private void OnPdfSelectionDoubleTapped(object sender, DoubleTappedRoutedEventArgs args)
    {
        var index = PdfGlyphAt(args.GetPosition(PdfSelectionLayer));
        if (index < 0) return;
        (pdfSelectionStart, pdfSelectionEnd) = PdfTextSelection.WordAt(pdfGlyphs, index);
        DrawPdfSelection();
        ShowPdfSelectionMenu(args.GetPosition(PdfSelectionLayer));
        args.Handled = true;
    }

    private void OnPdfSelectionRightTapped(object sender, RightTappedRoutedEventArgs args)
    {
        if (pdfGlyphs.Count == 0) return;
        ShowPdfSelectionMenu(args.GetPosition(PdfSelectionLayer));
        args.Handled = true;
    }

    private void OnPdfSelectionKeyDown(object sender, KeyRoutedEventArgs args)
    {
        var control = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);
        if (!control) return;
        if (args.Key == VirtualKey.C) { CopyPdfSelection(); args.Handled = true; }
        else if (args.Key == VirtualKey.A) { SelectAllPdfText(); args.Handled = true; }
    }

    private void ShowPdfSelectionMenu(Point at)
    {
        var copy = new MenuFlyoutItem { Text = Linguagem.T("Copiar"), Icon = new FontIcon { Glyph = "" }, IsEnabled = pdfSelectionStart >= 0 };
        copy.Click += (_, _) => CopyPdfSelection();
        var all = new MenuFlyoutItem { Text = Linguagem.T("Selecionar tudo"), Icon = new FontIcon { Glyph = "" } };
        all.Click += (_, _) => SelectAllPdfText();
        var clear = new MenuFlyoutItem { Text = Linguagem.T("Limpar seleção"), IsEnabled = pdfSelectionStart >= 0 };
        clear.Click += (_, _) => { pdfSelectionStart = pdfSelectionEnd = -1; DrawPdfSelection(); };
        var menu = new MenuFlyout();
        menu.Items.Add(copy);
        menu.Items.Add(all);
        menu.Items.Add(clear);
        menu.ShowAt(PdfSelectionLayer, new FlyoutShowOptions { Position = at, ShowMode = FlyoutShowMode.Transient });
    }

    private void CopyPdfSelection()
    {
        if (pdfSelectionStart < 0 || pdfGlyphs.Count == 0) return;
        var package = new DataPackage();
        package.SetText(PdfTextSelection.Text(pdfGlyphs, pdfSelectionStart, pdfSelectionEnd));
        Clipboard.SetContent(package);
        Status.Text = Linguagem.T("Texto copiado.");
    }

    private void SelectAllPdfText()
    {
        if (pdfGlyphs.Count == 0) return;
        (pdfSelectionStart, pdfSelectionEnd) = (0, pdfGlyphs.Count - 1);
        DrawPdfSelection();
    }
}

using System.Globalization;
using System.Text.Json;
using Microsoft.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Core.Player;
using Windows.Storage;
using Windows.System;
using Windows.UI;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Editor views: line numbers, highlighted code, CSV table, inert Markdown preview, zoom and
/// themes, edits kept per file while switching the queue, saving over the original and paging
/// for files above the editor budget.
/// </summary>
public sealed partial class PlayerPage
{
    private const int HighlightChars = 512 * 1024;
    private const int HighlightLines = 20_000;
    private const int CsvPage = 100;
    private const int MaxCsvColumns = 200;

    private sealed record TextStash(string Text, PlayerTextHistory? History);
    private sealed record EditorSettings(double Size, int Theme);

    private readonly Dictionary<StorageFile, TextStash> stashes = [];
    private readonly SolidColorBrush editorBackground = new(Color.FromArgb(255, 0x10, 0x10, 0x15));
    private readonly SolidColorBrush editorForeground = new(Color.FromArgb(255, 0xF8, 0xF7, 0xFB));
    private readonly SolidColorBrush editorMuted = new(Color.FromArgb(255, 0x8A, 0x8A, 0x96));
    private readonly SolidColorBrush[] tokenBrushes = Enumerable.Range(0, 9).Select(_ => new SolidColorBrush(Colors.White)).ToArray();
    private double editorSize = 15;
    private int editorTheme;
    private bool settingView;
    private byte textLanguage;
    private bool textExact = true;
    private (DateTime Written, long Length)? openedStamp;
    private ScrollViewer? textScroller;
    private string codeText = "";
    private int[] codeStarts = [];
    private PlayerTextTools.Token[] codeTokens = [];
    private int csvFirst;
    private byte csvDelimiter;
    private PlayerLargeText.Layout? largeLayout;
    private int largePart;

    private string EditorSettingsPath => System.IO.Path.Combine(App.Services.Paths.Root, "player", "editor.json");

    /// <summary>Called once from the constructor: theme brushes become the TextBox resources, so a theme change repaints live.</summary>
    private void SetUpEditor()
    {
        foreach (var key in new[] { "TextControlBackground", "TextControlBackgroundPointerOver", "TextControlBackgroundFocused", "TextControlBackgroundDisabled" })
            TextPreview.Resources[key] = editorBackground;
        foreach (var key in new[] { "TextControlForeground", "TextControlForegroundPointerOver", "TextControlForegroundFocused", "TextControlForegroundDisabled" })
            TextPreview.Resources[key] = editorForeground;
        Gutter.Background = CodeLines.Background = editorBackground;
        LineNumbers.Foreground = editorMuted;
        TextEncoding.Items.Add(Linguagem.T("Detectada"));
        foreach (var (_, name) in PlayerLegacyText.Encodings) TextEncoding.Items.Add(name);
        try
        {
            if (File.Exists(EditorSettingsPath) && JsonSerializer.Deserialize<EditorSettings>(File.ReadAllText(EditorSettingsPath)) is { } saved)
                (editorSize, editorTheme) = (Math.Clamp(saved.Size, 10, 32), Math.Clamp(saved.Theme, 0, 2));
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException) { }
        settingView = true;
        EditorTheme.SelectedIndex = editorTheme;
        settingView = false;
        ApplyEditorLook();
    }

    private void ApplyEditorLook()
    {
        (Color background, Color foreground, Color muted, uint[] tokens) = editorTheme switch
        {
            1 => (Rgb(0xFBFBF8), Rgb(0x1D1D22), Rgb(0x5F5F68), new uint[] { 0x1D1D22, 0x9A4A00, 0x1D6B1D, 0x1452A3, 0x5F5F68, 0x7A2A9E, 0x0D6B66, 0x45454D, 0x7A5600 }),
            2 => (Rgb(0x000000), Rgb(0xFFFFFF), Rgb(0xD0D0D0), new uint[] { 0xFFFFFF, 0xFFFF00, 0x00FF7F, 0x00E5FF, 0xD0D0D0, 0xFF9CFF, 0x7FFFD4, 0xFFFFFF, 0xFFD700 }),
            _ => (Rgb(0x101015), Rgb(0xF8F7FB), Rgb(0x8A8A96), new uint[] { 0xF8F7FB, 0xFFAD56, 0x9BE59B, 0x8FC7FF, 0x9A9AA6, 0xE2A8FF, 0x7FD8D0, 0xB1B1BC, 0xFFD37A }),
        };
        editorBackground.Color = background;
        editorForeground.Color = foreground;
        editorMuted.Color = muted;
        for (var index = 0; index < tokenBrushes.Length; index++) tokenBrushes[index].Color = Rgb(tokens[index]);
        TextPreview.FontSize = LineNumbers.FontSize = editorSize;
        FontSizeLabel.Text = string.Format(CultureInfo.CurrentCulture, "{0:0}%", editorSize / 15 * 100);
        if (CodeLines.Visibility == Visibility.Visible) ShowCode();
    }

    private static Color Rgb(uint value) => Color.FromArgb(255, (byte)(value >> 16), (byte)(value >> 8), (byte)value);

    private void SaveEditorSettings()
    {
        var (size, theme, path) = (editorSize, editorTheme, EditorSettingsPath);
        _ = Task.Run(() =>
        {
            try
            {
                Directory.CreateDirectory(System.IO.Path.GetDirectoryName(path)!);
                File.WriteAllText(path, JsonSerializer.Serialize(new EditorSettings(size, theme)));
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        });
    }

    private void OnFontSmaller(object sender, RoutedEventArgs args) => Zoom(-1);
    private void OnFontLarger(object sender, RoutedEventArgs args) => Zoom(1);

    private void Zoom(int step)
    {
        editorSize = step == 0 ? 15 : Math.Clamp(editorSize + step, 10, 32);
        ApplyEditorLook();
        UpdateGutter();
        SaveEditorSettings();
    }

    private void OnEditorTheme(object sender, SelectionChangedEventArgs args)
    {
        if (settingView || EditorTheme.SelectedIndex < 0) return;
        editorTheme = EditorTheme.SelectedIndex;
        ApplyEditorLook();
        SaveEditorSettings();
    }

    // ---- Line numbers ----

    private void OnTextPreviewLoaded(object sender, RoutedEventArgs args)
    {
        textScroller = FindScroller(TextPreview);
        if (textScroller is not null) textScroller.ViewChanging += (_, change) => GutterShift.Y = -change.NextView.VerticalOffset;
        if (textScroller is not null) textScroller.ViewChanged += (_, _) => GutterShift.Y = -textScroller.VerticalOffset;
    }

    private static ScrollViewer? FindScroller(DependencyObject root)
    {
        for (var index = 0; index < VisualTreeHelper.GetChildrenCount(root); index++)
        {
            var child = VisualTreeHelper.GetChild(root, index);
            if (child is ScrollViewer scroller) return scroller;
            if (FindScroller(child) is { } found) return found;
        }
        return null;
    }

    private void OnGutterSizeChanged(object sender, SizeChangedEventArgs args) =>
        Gutter.Clip = new RectangleGeometry { Rect = new Windows.Foundation.Rect(0, 0, args.NewSize.Width, args.NewSize.Height) };

    /// <summary>Numbers follow logical lines, so they show only without automatic wrapping.</summary>
    private void UpdateGutter()
    {
        var text = TextPreview.Text;
        var show = history is not null && TextPreview.Visibility == Visibility.Visible && WrapText.IsChecked != true
            && text.Length <= HighlightChars;
        var lines = 1;
        if (show)
            foreach (var character in text)
                if (character == '\r' && ++lines > HighlightLines) { show = false; break; }
        Gutter.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        if (!show) { LineNumbers.Text = ""; return; }
        // Border (1) + top padding (6) of the editor.
        LineNumbers.Margin = new Thickness(0, 7, 0, 0);
        if (LineNumbers.Tag is not int shown || shown != lines)
        {
            LineNumbers.Text = string.Join('\n', Enumerable.Range(1, lines));
            LineNumbers.Tag = lines;
        }
        GutterShift.Y = -(textScroller?.VerticalOffset ?? 0);
    }

    // ---- Views ----

    /// <summary>Called when a text opens for editing: chooses which views make sense for the file.</summary>
    private void PrepareViews(string name)
    {
        textLanguage = PlayerTextTools.LanguageOf(name);
        settingView = true;
        TextView.SelectedIndex = 0;
        settingView = false;
        ((ComboBoxItem)TextView.Items[1]).IsEnabled = textLanguage != PlayerTextTools.Plain;
        ((ComboBoxItem)TextView.Items[2]).IsEnabled = textLanguage == PlayerTextTools.Csv;
        ((ComboBoxItem)TextView.Items[3]).IsEnabled = textLanguage == PlayerTextTools.Markdown;
        csvFirst = 0;
        csvDelimiter = 0;
        ShowView(0);
    }

    private void OnTextView(object sender, SelectionChangedEventArgs args)
    {
        if (!settingView && TextView.SelectedIndex >= 0) ShowView(TextView.SelectedIndex);
    }

    private void SelectView(int view)
    {
        settingView = true;
        TextView.SelectedIndex = view;
        settingView = false;
        ShowView(view);
    }

    private void ShowView(int view)
    {
        TextPreview.Visibility = view == 0 ? Visibility.Visible : Visibility.Collapsed;
        CodeLines.Visibility = view == 1 ? Visibility.Visible : Visibility.Collapsed;
        CsvView.Visibility = view == 2 ? Visibility.Visible : Visibility.Collapsed;
        MarkdownView.Visibility = view == 3 ? Visibility.Visible : Visibility.Collapsed;
        if (view == 1) ShowCode();
        else CodeLines.ItemsSource = null;
        if (view == 2) ShowCsv();
        else CsvGrid.Children.Clear();
        if (view == 3) ShowMarkdown();
        else MarkdownBlocks.Children.Clear();
        UpdateGutter();
    }

    private void HideViews()
    {
        CodeLines.ItemsSource = null;
        CsvGrid.Children.Clear();
        MarkdownBlocks.Children.Clear();
        CodeLines.Visibility = CsvView.Visibility = MarkdownView.Visibility = Gutter.Visibility = Visibility.Collapsed;
        LineNumbers.Text = "";
        LineNumbers.Tag = null;
        codeText = "";
        codeStarts = [];
        codeTokens = [];
    }

    // ---- Highlighted code ----

    private async void ShowCode()
    {
        var text = TextPreview.Text;
        if (text.Length > HighlightChars)
        {
            Status.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Numeração e realce desligados em textos acima de {0} linhas ou 512 KiB."), HighlightLines.ToString("N0", CultureInfo.CurrentCulture));
            SelectView(0);
            return;
        }
        var starts = new List<int> { 0 };
        for (var index = 0; index < text.Length; index++)
            if (text[index] == '\r') starts.Add(index + 1);
        if (starts.Count > HighlightLines)
        {
            Status.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Numeração e realce desligados em textos acima de {0} linhas ou 512 KiB."), HighlightLines.ToString("N0", CultureInfo.CurrentCulture));
            SelectView(0);
            return;
        }
        var language = textLanguage;
        try
        {
            // The TextBox keeps CR line breaks; LF has the same length and keeps the offsets.
            var (_, tokens) = await Task.Run(() => PlayerTextTools.Highlight(text.Replace('\r', '\n'), language));
            if (TextPreview.Text != text || TextView.SelectedIndex != 1) return;
            (codeText, codeStarts, codeTokens) = (text, [.. starts], [.. tokens]);
            CodeLines.ItemsSource = Enumerable.Range(0, codeStarts.Length).ToList();
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível montar a prévia.");
            SelectView(0);
        }
    }

    private void OnCodeLineContent(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not int line || args.ItemContainer.ContentTemplateRoot is not Grid { Children: [TextBlock number, TextBlock code] }) return;
        number.Text = (line + 1).ToString(CultureInfo.CurrentCulture);
        number.Foreground = editorMuted;
        number.FontSize = code.FontSize = editorSize;
        code.Foreground = editorForeground;
        code.Inlines.Clear();
        var start = codeStarts[line];
        var end = line + 1 < codeStarts.Length ? codeStarts[line + 1] - 1 : codeText.Length;
        var position = start;
        var index = FirstToken(start);
        for (; index < codeTokens.Length && codeTokens[index].Start < end; index++)
        {
            var token = codeTokens[index];
            var from = Math.Max(token.Start, start);
            var to = Math.Min(token.End, end);
            if (from > position) code.Inlines.Add(new Run { Text = codeText[position..from] });
            if (to > from)
            {
                var run = new Run { Text = codeText[from..to], Foreground = tokenBrushes[Math.Min(token.Kind, (byte)8)] };
                if (token.Kind == PlayerTextTools.Comment) run.FontStyle = Windows.UI.Text.FontStyle.Italic;
                code.Inlines.Add(run);
            }
            position = Math.Max(position, to);
        }
        if (position < end) code.Inlines.Add(new Run { Text = codeText[position..end] });
        args.Handled = true;
    }

    private int FirstToken(int offset)
    {
        var (low, high) = (0, codeTokens.Length);
        while (low < high)
        {
            var middle = (low + high) / 2;
            if (codeTokens[middle].End <= offset) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    private void OnCodeLineClick(object sender, ItemClickEventArgs args)
    {
        if (args.ClickedItem is not int line || line >= codeStarts.Length) return;
        var offset = codeStarts[line];
        SelectView(0);
        Select(offset, 0);
    }

    // ---- CSV table ----

    private async void ShowCsv()
    {
        var text = TextPreview.Text;
        var (first, delimiter) = (csvFirst, csvDelimiter);
        try
        {
            var (status, window) = await Task.Run(() => PlayerTextTools.CsvRows(text, delimiter, first, CsvPage));
            if (TextPreview.Text != text || TextView.SelectedIndex != 2) return;
            if (window is null)
            {
                Status.Text = Linguagem.T(status == PlayerTextTools.Limit ? "A tabela é grande demais para esta página." : "Não foi possível ler a tabela.");
                SelectView(0);
                return;
            }
            csvDelimiter = window.Delimiter;
            if (window.Total > 0 && first >= window.Total)
            {
                csvFirst = Math.Max(0, (window.Total - 1) / CsvPage * CsvPage);
                ShowCsv();
                return;
            }
            BuildCsv(window, first);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível ler a tabela.");
            SelectView(0);
        }
    }

    private void BuildCsv(PlayerTextTools.CsvWindow window, int first)
    {
        CsvGrid.Children.Clear();
        CsvGrid.RowDefinitions.Clear();
        CsvGrid.ColumnDefinitions.Clear();
        var columns = Math.Min(window.Columns, MaxCsvColumns);
        for (var column = 0; column <= columns; column++) CsvGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var editable = !TextPreview.IsReadOnly;
        for (var row = 0; row < window.Rows.Count; row++)
        {
            CsvGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            var label = new TextBlock
            {
                Text = (first + row + 1).ToString(CultureInfo.CurrentCulture),
                Opacity = 0.65,
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Right,
            };
            Grid.SetRow(label, row);
            CsvGrid.Children.Add(label);
            var cells = window.Rows[row];
            for (var column = 0; column < columns; column++)
            {
                var value = column < cells.Count ? cells[column] : "";
                FrameworkElement cell;
                if (editable)
                {
                    var box = new TextBox { Text = value, MinWidth = 72, MaxWidth = 320, Tag = (first + row, column, value) };
                    box.LostFocus += OnCsvCellCommit;
                    box.KeyDown += OnCsvCellKey;
                    if (first + row == 0) box.FontWeight = FontWeights.SemiBold;
                    cell = box;
                }
                else cell = new TextBlock { Text = value, IsTextSelectionEnabled = true, MaxWidth = 320, TextTrimming = TextTrimming.CharacterEllipsis, Padding = new Thickness(6, 4, 6, 4) };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(cell, string.Format(CultureInfo.CurrentCulture, Linguagem.T("Linha {0}, coluna {1}"), first + row + 1, column + 1));
                Grid.SetRow(cell, row);
                Grid.SetColumn(cell, column + 1);
                CsvGrid.Children.Add(cell);
            }
        }
        var last = first + window.Rows.Count;
        CsvRange.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Linhas {0}–{1} de {2}"),
            window.Rows.Count == 0 ? 0 : first + 1, last, window.Total);
        CsvSeparator.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Separador: {0}"), window.Delimiter switch
        {
            (byte)'\t' => "Tab",
            var other => ((char)other).ToString(),
        });
        CsvPrevious.IsEnabled = first > 0;
        CsvNext.IsEnabled = last < window.Total;
    }

    private void OnCsvPrevious(object sender, RoutedEventArgs args) { csvFirst = Math.Max(0, csvFirst - CsvPage); ShowCsv(); }
    private void OnCsvNext(object sender, RoutedEventArgs args) { csvFirst += CsvPage; ShowCsv(); }

    private void OnCsvCellKey(object sender, KeyRoutedEventArgs args)
    {
        if (sender is not TextBox { Tag: (int, int, string original) } box) return;
        if (args.Key == VirtualKey.Escape) { box.Text = original; args.Handled = true; }
        else if (args.Key == VirtualKey.Enter) { args.Handled = true; Commit(box); }
    }

    private void OnCsvCellCommit(object sender, RoutedEventArgs args)
    {
        if (sender is TextBox box) Commit(box);
    }

    private void Commit(TextBox box)
    {
        if (box.Tag is not (int row, int column, string original) || box.Text == original || TextPreview.IsReadOnly) return;
        try
        {
            var (status, text) = PlayerTextTools.CsvSet(TextPreview.Text, csvDelimiter, row, column, box.Text);
            if (status != PlayerTextTools.Ok || text is null)
            {
                Status.Text = Linguagem.T("Não foi possível alterar a célula.");
                box.Text = original;
                return;
            }
            ApplyText(text);
            box.Tag = (row, column, box.Text);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível alterar a célula.");
            box.Text = original;
        }
    }

    // ---- Markdown preview ----

    private async void ShowMarkdown()
    {
        var text = TextPreview.Text;
        try
        {
            var (status, blocks) = await Task.Run(() => PlayerTextTools.MarkdownPreview(text.Replace('\r', '\n')));
            if (TextPreview.Text != text || TextView.SelectedIndex != 3) return;
            MarkdownBlocks.Children.Clear();
            if (status == PlayerTextTools.Limit)
                MarkdownBlocks.Children.Add(new TextBlock { Text = Linguagem.T("O documento é grande demais para a prévia completa. Mostrando o início."), TextWrapping = TextWrapping.Wrap });
            for (var index = 0; index < blocks.Count; index++)
            {
                if (blocks[index].Kind == PlayerTextTools.Row)
                {
                    var rows = new List<PlayerTextTools.MarkdownBlock>();
                    while (index < blocks.Count && blocks[index].Kind == PlayerTextTools.Row) rows.Add(blocks[index++]);
                    index--;
                    MarkdownBlocks.Children.Add(MarkdownTable(rows));
                }
                else MarkdownBlocks.Children.Add(MarkdownBlock(blocks[index]));
            }
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível montar a prévia.");
            SelectView(0);
        }
    }

    private static UIElement MarkdownBlock(PlayerTextTools.MarkdownBlock block)
    {
        if (block.Kind == PlayerTextTools.Rule)
            return new Rectangle { Height = 1, Fill = new SolidColorBrush(Colors.Gray), Margin = new Thickness(0, 6, 0, 6) };
        if (block.Kind == PlayerTextTools.CodeBlock)
        {
            var runs = block.Runs.Count > 0 && (block.Runs[0].Style & PlayerTextTools.Url) != 0 ? block.Runs.Skip(1) : block.Runs;
            return new Border
            {
                Padding = new Thickness(12),
                CornerRadius = new CornerRadius(6),
                Background = new SolidColorBrush(Color.FromArgb(40, 128, 128, 128)),
                Child = new TextBlock { Text = string.Concat(runs.Select(run => run.Text)), FontFamily = new FontFamily("Consolas"), IsTextSelectionEnabled = true, TextWrapping = TextWrapping.Wrap },
            };
        }
        var paragraph = new Paragraph();
        foreach (var run in block.Runs) paragraph.Inlines.Add(Styled(run));
        var text = new RichTextBlock { IsTextSelectionEnabled = true, TextWrapping = TextWrapping.Wrap };
        text.Blocks.Add(paragraph);
        if (block.Kind == PlayerTextTools.Heading)
        {
            text.FontSize = block.Level switch { 1 => 28, 2 => 24, 3 => 20, 4 => 17, _ => 15 };
            text.FontWeight = FontWeights.SemiBold;
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetHeadingLevel(text, (Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel)Math.Clamp((int)block.Level, 1, 9));
        }
        if (block.Kind == PlayerTextTools.Item) text.Margin = new Thickness(block.Level * 20, 0, 0, 0);
        if (block.Kind == PlayerTextTools.Quote)
            return new Border { BorderThickness = new Thickness(3, 0, 0, 0), BorderBrush = new SolidColorBrush(Colors.Gray), Padding = new Thickness(12, 0, 0, 0), Margin = new Thickness(block.Level * 12, 0, 0, 0), Child = text };
        return text;
    }

    private static Run Styled(PlayerTextTools.MarkdownRun source)
    {
        var run = new Run { Text = source.Text };
        if ((source.Style & PlayerTextTools.Bold) != 0) run.FontWeight = FontWeights.SemiBold;
        if ((source.Style & PlayerTextTools.Italic) != 0) run.FontStyle = Windows.UI.Text.FontStyle.Italic;
        if ((source.Style & PlayerTextTools.InlineCode) != 0) run.FontFamily = new FontFamily("Consolas");
        if ((source.Style & PlayerTextTools.Strike) != 0) run.TextDecorations = Windows.UI.Text.TextDecorations.Strikethrough;
        if ((source.Style & PlayerTextTools.Link) != 0) run.TextDecorations |= Windows.UI.Text.TextDecorations.Underline;
        if ((source.Style & PlayerTextTools.Url) != 0) run.Foreground = new SolidColorBrush(Colors.Gray);
        return run;
    }

    private static UIElement MarkdownTable(List<PlayerTextTools.MarkdownBlock> rows)
    {
        var grid = new Grid { ColumnSpacing = 16, RowSpacing = 6 };
        var columns = 0;
        for (var row = 0; row < rows.Count; row++)
        {
            grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            var cells = new List<List<PlayerTextTools.MarkdownRun>>();
            foreach (var run in rows[row].Runs)
            {
                if ((run.Style & PlayerTextTools.Cell) != 0 || cells.Count == 0) cells.Add([]);
                cells[^1].Add(run);
            }
            while (columns < cells.Count) { grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto }); columns++; }
            for (var column = 0; column < cells.Count; column++)
            {
                var paragraph = new Paragraph();
                foreach (var run in cells[column]) paragraph.Inlines.Add(Styled(run));
                var cell = new RichTextBlock { IsTextSelectionEnabled = true, TextWrapping = TextWrapping.Wrap, MaxWidth = 320 };
                if (rows[row].Level == 1) cell.FontWeight = FontWeights.SemiBold;
                cell.Blocks.Add(paragraph);
                Grid.SetRow(cell, row);
                Grid.SetColumn(cell, column);
                grid.Children.Add(cell);
            }
        }
        return grid;
    }

    // ---- Edits kept per file (tabs with dirty state) ----

    private string QueueLabel(StorageFile file) =>
        (stashes.ContainsKey(file) || (file == activeFile && HasUnsavedText) ? "● " : "") + file.Name;

    private void OnQueueItemContent(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (!args.InRecycleQueue && args.Item is StorageFile file && args.ItemContainer.ContentTemplateRoot is TextBlock label)
        {
            label.Text = QueueLabel(file);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(args.ItemContainer, label.Text);
        }
    }

    private void RefreshQueueLabels()
    {
        foreach (var file in files)
            if (Queue.ContainerFromItem(file) is ListViewItem { ContentTemplateRoot: TextBlock label } item && label.Text != QueueLabel(file))
            {
                label.Text = QueueLabel(file);
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(item, label.Text);
            }
    }

    /// <summary>Keeps the unsaved text of the active file so switching the queue loses nothing.</summary>
    private bool StashActiveText()
    {
        if (savingText || activeFile is not { } file || !HasUnsavedText || TextPreview.IsReadOnly) return false;
        stashes[file] = new TextStash(TextPreview.Text, history);
        _ = StoreDraftAsync();
        return true;
    }

    private void RestoreStash(StorageFile file)
    {
        if (!stashes.Remove(file, out var stash) || TextPreview.IsReadOnly) return;
        TextPreview.Text = stash.Text;
        history = stash.History ?? new PlayerTextHistory(TextPreview.Text);
        UpdateTextState();
        HideDraftOffer();
        Status.Text = $"{file.Name} · {Linguagem.T("Alterações não salvas")}";
    }

    // ---- Saving over the original ----

    private void RememberStamp(StorageFile file)
    {
        openedStamp = null;
        if (file.Path.Length == 0) return;
        try
        {
            var info = new FileInfo(file.Path);
            openedStamp = (info.LastWriteTimeUtc, info.Length);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or ArgumentException) { }
    }

    private async void OnSaveOriginal(object sender, RoutedEventArgs args) => await SaveOriginalAsync();

    /// <summary>
    /// Writes a temporary file next to the original and swaps it in with <see cref="File.Replace(string, string, string?)"/>,
    /// after checking that nobody changed the original since it was opened.
    /// </summary>
    private async Task<bool> SaveOriginalAsync()
    {
        if (savingText || textDocument is not { } document || activeFile is not { Path.Length: > 0 } file || TextPreview.IsReadOnly) return false;
        if (!textExact) { Status.Text = Linguagem.T("Esta codificação não preserva os bytes do arquivo. Salve em UTF-8."); return false; }
        savingText = true;
        SaveOriginal.IsEnabled = SaveText.IsEnabled = false;
        TextPreview.IsReadOnly = true;
        var edited = TextPreview.Text;
        var path = file.Path;
        string? temporary = null;
        try
        {
            var info = new FileInfo(path);
            if (openedStamp is not { } stamp || !info.Exists || info.LastWriteTimeUtc != stamp.Written || info.Length != stamp.Length)
            {
                var conflict = new ContentDialog
                {
                    XamlRoot = XamlRoot,
                    Title = Linguagem.T("Salvar"),
                    Content = Linguagem.T("O arquivo foi alterado fora do Player depois de aberto. Substituir mesmo assim?"),
                    PrimaryButtonText = Linguagem.T("Salvar"),
                    SecondaryButtonText = Linguagem.T("Salvar como"),
                    CloseButtonText = Linguagem.T("Voltar à edição"),
                    DefaultButton = ContentDialogButton.Close,
                };
                var choice = await conflict.ShowAsync();
                if (choice == ContentDialogResult.Secondary)
                {
                    savingText = false;
                    return await SaveTextCopyAsync();
                }
                if (choice != ContentDialogResult.Primary) return false;
            }
            if (!await ReviewChangesAsync(edited)) return false;
            var bytes = await Task.Run(() => document.SaveCopy(edited));
            temporary = System.IO.Path.Combine(System.IO.Path.GetDirectoryName(path)!, $".slt-texto-{Guid.NewGuid():N}.tmp");
            await Task.Run(() =>
            {
                using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                {
                    output.Write(bytes);
                    output.Flush(flushToDisk: true);
                }
                File.Replace(temporary, path, null, ignoreMetadataErrors: true);
            });
            temporary = null;
            RememberStamp(file);
            savedText = edited;
            if (TextPreview.Text == edited) ForgetDraft();
            Status.Text = $"{Linguagem.T("Arquivo salvo")} · {file.Name}";
            RefreshQueueLabels();
            return true;
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T(exception is System.Text.EncoderFallbackException
                ? "Esta codificação não representa todos os caracteres do texto."
                : "Não foi possível salvar o arquivo. O original não foi alterado; use Salvar como.");
            return false;
        }
        finally
        {
            if (temporary is not null)
                try { File.Delete(temporary); }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
            TextPreview.IsReadOnly = document.MixedLineEndings || !textExact;
            SaveOriginal.IsEnabled = SaveText.IsEnabled = true;
            savingText = false;
        }
    }

    // ---- Large files ----

    private async Task OpenLargeTextAsync(StorageFile file, int selected)
    {
        using var stream = await file.OpenReadAsync();
        using var input = stream.AsStreamForRead();
        var head = new byte[(int)Math.Min(4, stream.Size)];
        await input.ReadExactlyAsync(head);
        if (selected != generation) return;
        largeLayout = PlayerLargeText.Detect(head, (long)stream.Size);
        largePart = 0;
        LargeNav.Visibility = Visibility.Visible;
        await ShowLargePartAsync(0);
        if (selected == generation) Status.Text = $"{file.Name} · {Linguagem.T("Arquivo grande aberto em modo de leitura, uma parte por vez.")}";
    }

    private async Task ShowLargePartAsync(int part)
    {
        if (largeLayout is not { } layout || activeFile is not { } file) return;
        part = Math.Clamp(part, 0, layout.Parts - 1);
        var selected = generation;
        try
        {
            using var stream = await file.OpenReadAsync();
            using var input = stream.AsStreamForRead();
            var text = await Task.Run(() => PlayerLargeText.ReadPart(input, layout, part));
            if (selected != generation) return;
            largePart = part;
            TextPreview.IsReadOnly = true;
            TextPreview.Text = text;
            TextPreview.Visibility = Visibility.Visible;
            TextPreview.Select(0, 0);
            textScroller?.ChangeView(null, 0, null, true);
            LargePart.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Parte {0} de {1}"), part + 1, layout.Parts);
            LargePrevious.IsEnabled = part > 0;
            LargeNext.IsEnabled = part + 1 < layout.Parts;
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation) Status.Text = Linguagem.T("Não foi possível ler esta parte do arquivo.");
        }
    }

    private async void OnLargeFirst(object sender, RoutedEventArgs args) => await ShowLargePartAsync(0);
    private async void OnLargePrevious(object sender, RoutedEventArgs args) => await ShowLargePartAsync(largePart - 1);
    private async void OnLargeNext(object sender, RoutedEventArgs args) => await ShowLargePartAsync(largePart + 1);
    private async void OnLargeLast(object sender, RoutedEventArgs args) => await ShowLargePartAsync(int.MaxValue);

    private void HideLargeText()
    {
        largeLayout = null;
        largePart = 0;
        LargeNav.Visibility = Visibility.Collapsed;
    }
}

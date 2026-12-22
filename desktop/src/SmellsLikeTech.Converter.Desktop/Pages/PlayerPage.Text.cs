using System.Globalization;
using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.System;
using Windows.UI.Core;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>Editor tools: undo/redo, find and replace, go to line, counts, JSON and the diff before saving.</summary>
public sealed partial class PlayerPage
{
    private PlayerTextHistory? history;
    private IReadOnlyList<(int Start, int End)> matches = [];
    private int currentMatch = -1;
    private int findGeneration;
    private int countGeneration;
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? findTimer;
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? countTimer;

    private byte FindFlags => (byte)((FindRegex.IsChecked == true ? PlayerTextTools.Regex : 0)
        | (FindCase.IsChecked == true ? 0 : PlayerTextTools.IgnoreCase)
        | (FindWord.IsChecked == true ? PlayerTextTools.WholeWord : 0));

    /// <summary>Shows the tools for a text opened for editing.</summary>
    private void ShowTextTools(string name)
    {
        history = new PlayerTextHistory(TextPreview.Text);
        TextTools.Visibility = Visibility.Visible;
        var json = name.EndsWith(".json", StringComparison.OrdinalIgnoreCase)
            || name.EndsWith(".geojson", StringComparison.OrdinalIgnoreCase)
            || name.EndsWith(".webmanifest", StringComparison.OrdinalIgnoreCase);
        ValidateJson.Visibility = FormatJson.Visibility = json ? Visibility.Visible : Visibility.Collapsed;
        UpdateTextState();
        Schedule(ref countTimer, 400, RefreshCount);
    }

    private void HideTextTools()
    {
        history = null;
        matches = [];
        currentMatch = -1;
        ++findGeneration;
        ++countGeneration;
        findTimer?.Stop();
        countTimer?.Stop();
        TextTools.Visibility = Visibility.Collapsed;
        FindStatus.Text = CaretInfo.Text = TextCount.Text = "";
    }

    private void Schedule(ref Microsoft.UI.Dispatching.DispatcherQueueTimer? timer, int milliseconds, Action action)
    {
        if (timer is null)
        {
            timer = DispatcherQueue.CreateTimer();
            timer.IsRepeating = false;
            timer.Interval = TimeSpan.FromMilliseconds(milliseconds);
            timer.Tick += (_, _) => Guard(action);
        }
        timer.Stop();
        timer.Start();
    }

    /// <summary>Called from TextChanged: typing joins the current undo step.</summary>
    private void TrackTextChange()
    {
        if (history is null) return;
        history.Record(TextPreview.Text, DateTimeOffset.UtcNow);
        UpdateTextState();
        Schedule(ref countTimer, 400, RefreshCount);
        if (FindQuery.Text.Length != 0) Schedule(ref findTimer, 250, RefreshFind);
    }

    /// <summary>Replaces the whole text as its own undo step. TextBox normalizes line breaks, so the stored text is read back.</summary>
    private void ApplyText(string value)
    {
        if (history is null || TextPreview.IsReadOnly) return;
        TextPreview.Text = value;
        history.Record(TextPreview.Text, DateTimeOffset.UtcNow, group: false);
        UpdateTextState();
    }

    private void UpdateTextState()
    {
        var editable = history is not null && !TextPreview.IsReadOnly;
        UndoText.IsEnabled = editable && history!.CanUndo;
        RedoText.IsEnabled = editable && history!.CanRedo;
        ReplaceOne.IsEnabled = ReplaceAll.IsEnabled = FormatJson.IsEnabled = editable;
        var (line, column) = PlayerTextHistory.Position(TextPreview.Text, TextPreview.SelectionStart);
        CaretInfo.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("Linha {0}, coluna {1}"), line, column);
    }

    private async void RefreshCount()
    {
        var generation = ++countGeneration;
        var text = TextPreview.Text;
        try
        {
            var stats = await Task.Run(() => PlayerTextTools.Count(text));
            if (generation != countGeneration) return;
            TextCount.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("{0} linhas · {1} palavras · {2} caracteres"),
                stats.Lines.ToString("N0", CultureInfo.CurrentCulture), stats.Words.ToString("N0", CultureInfo.CurrentCulture),
                stats.Characters.ToString("N0", CultureInfo.CurrentCulture));
        }
        catch (Exception error) when (error is not OutOfMemoryException) { TextCount.Text = ""; }
    }

    private async void RefreshFind()
    {
        var generation = ++findGeneration;
        var (text, query, flags) = (TextPreview.Text, FindQuery.Text, FindFlags);
        if (query.Length == 0)
        {
            matches = [];
            currentMatch = -1;
            FindStatus.Text = "";
            return;
        }
        try
        {
            var (status, ranges) = await Task.Run(() => PlayerTextTools.Find(text, query, flags));
            if (generation != findGeneration) return;
            matches = ranges;
            currentMatch = -1;
            FindStatus.Text = status switch
            {
                PlayerTextTools.InvalidPattern => Linguagem.T("Expressão inválida. O Player aceita expressões sem retrovisores nem lookaround."),
                PlayerTextTools.Limit => string.Format(CultureInfo.CurrentCulture, Linguagem.T("Mostrando as primeiras {0} ocorrências."), ranges.Count),
                _ => ranges.Count.ToString(CultureInfo.CurrentCulture),
            };
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (generation == findGeneration) FindStatus.Text = Linguagem.T("A busca falhou.");
        }
    }

    private void OnFindChanged(object sender, TextChangedEventArgs args) => Schedule(ref findTimer, 250, RefreshFind);
    private void OnFindOptions(object sender, RoutedEventArgs args) => Schedule(ref findTimer, 250, RefreshFind);
    private void OnFindNext(object sender, RoutedEventArgs args) => Go(1);
    private void OnFindPrevious(object sender, RoutedEventArgs args) => Go(-1);

    private void OnFindKeyDown(object sender, KeyRoutedEventArgs args)
    {
        if (args.Key != VirtualKey.Enter) return;
        args.Handled = true;
        Go(InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(CoreVirtualKeyStates.Down) ? -1 : 1);
    }

    private void Go(int direction)
    {
        if (matches.Count == 0) return;
        var from = TextPreview.SelectionStart;
        int next;
        if (direction > 0)
        {
            next = -1;
            for (var index = 0; index < matches.Count && next < 0; index++)
                if (matches[index].Start > from || (matches[index].Start == from && currentMatch < 0)) next = index;
            if (next < 0) next = 0;
        }
        else
        {
            next = matches.Count - 1;
            while (next >= 0 && matches[next].Start >= from) next--;
            if (next < 0) next = matches.Count - 1;
        }
        currentMatch = next;
        Select(matches[next].Start, matches[next].End - matches[next].Start);
        FindStatus.Text = $"{next + 1} / {matches.Count}";
    }

    private void Select(int start, int length)
    {
        var limit = TextPreview.Text.Length;
        start = Math.Clamp(start, 0, limit);
        TextPreview.Focus(FocusState.Programmatic);
        TextPreview.Select(start, Math.Clamp(length, 0, limit - start));
        UpdateTextState();
    }

    private async void OnReplaceOne(object sender, RoutedEventArgs args)
    {
        if (currentMatch < 0 || currentMatch >= matches.Count) { Go(1); return; }
        await ReplaceAsync(currentMatch);
    }

    private async void OnReplaceAll(object sender, RoutedEventArgs args) => await ReplaceAsync(null);

    private async Task ReplaceAsync(int? only)
    {
        if (history is null || TextPreview.IsReadOnly || FindQuery.Text.Length == 0) return;
        var (text, query, replacement, flags) = (TextPreview.Text, FindQuery.Text, ReplaceWith.Text, FindFlags);
        var start = only is { } one ? matches[one].Start : 0;
        try
        {
            var (status, count, result) = await Task.Run(() => PlayerTextTools.Replace(text, query, replacement, flags, only));
            if (TextPreview.Text != text) return;
            if (status == PlayerTextTools.InvalidPattern)
                FindStatus.Text = Linguagem.T("Expressão inválida. O Player aceita expressões sem retrovisores nem lookaround.");
            else if (result is null)
                Status.Text = Linguagem.T("O resultado passaria do limite do editor e não foi aplicado.");
            else
            {
                ApplyText(result);
                Status.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("{0} substituições."), count);
                if (only is not null) Select(start, 0);
                RefreshFind();
            }
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("A substituição falhou.");
        }
    }

    private void OnGoLineKeyDown(object sender, KeyRoutedEventArgs args)
    {
        if (args.Key != VirtualKey.Enter) return;
        args.Handled = true;
        OnGoLine(sender, args);
    }

    private async void OnGoLine(object sender, RoutedEventArgs args)
    {
        if (history is null || double.IsNaN(GoLine.Value) || GoLine.Value < 1) return;
        var (text, line) = (TextPreview.Text, (int)Math.Min(GoLine.Value, int.MaxValue));
        try
        {
            var (offset, _) = await Task.Run(() => PlayerTextTools.Line(text, line));
            if (TextPreview.Text == text) Select(offset, 0);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível ir à linha.");
        }
    }

    private void OnWrapText(object sender, RoutedEventArgs args)
    {
        var wrap = WrapText.IsChecked == true;
        TextPreview.TextWrapping = wrap ? TextWrapping.Wrap : TextWrapping.NoWrap;
        ScrollViewer.SetHorizontalScrollBarVisibility(TextPreview, wrap ? ScrollBarVisibility.Disabled : ScrollBarVisibility.Auto);
        UpdateGutter();
    }

    private async void OnValidateJson(object sender, RoutedEventArgs args) => await JsonAsync(false);
    private async void OnFormatJson(object sender, RoutedEventArgs args) => await JsonAsync(true);

    private async Task JsonAsync(bool format)
    {
        if (history is null) return;
        var text = TextPreview.Text;
        try
        {
            var (status, result, line, column) = await Task.Run(() => PlayerTextTools.Json(text, 2));
            if (TextPreview.Text != text) return;
            if (status == PlayerTextTools.InvalidJson)
            {
                Status.Text = string.Format(CultureInfo.CurrentCulture, Linguagem.T("JSON inválido na linha {0}, coluna {1}."), line, column);
                var (offset, _) = await Task.Run(() => PlayerTextTools.Line(text, line));
                var position = offset;
                for (var step = 1; step < column && position < text.Length; step++)
                    position += char.IsHighSurrogate(text[position]) ? 2 : 1;
                Select(position, 0);
            }
            else if (result is null)
                Status.Text = Linguagem.T("O resultado passaria do limite do editor e não foi aplicado.");
            else if (format && !TextPreview.IsReadOnly)
            {
                ApplyText(result);
                Status.Text = Linguagem.T("JSON formatado.");
            }
            else Status.Text = Linguagem.T("JSON válido.");
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Status.Text = Linguagem.T("Não foi possível ler o JSON.");
        }
    }

    private void OnUndoText(object sender, RoutedEventArgs args) => Restore(history?.Undo());
    private void OnRedoText(object sender, RoutedEventArgs args) => Restore(history?.Redo());

    private void Restore(string? value)
    {
        if (value is null || TextPreview.IsReadOnly) return;
        TextPreview.Text = value;
        TextPreview.Select(TextPreview.Text.Length, 0);
        UpdateTextState();
    }

    private void OnTextSelectionChanged(object sender, RoutedEventArgs args)
    {
        if (history is not null) UpdateTextState();
    }

    private void OnTextKeyDown(object sender, KeyRoutedEventArgs args)
    {
        if (history is null || !InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(CoreVirtualKeyStates.Down)) return;
        var shift = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(CoreVirtualKeyStates.Down);
        switch (args.Key)
        {
            case VirtualKey.Z when !shift:
                args.Handled = true;
                OnUndoText(sender, args);
                break;
            case VirtualKey.Y:
            case VirtualKey.Z:
                args.Handled = true;
                OnRedoText(sender, args);
                break;
            case VirtualKey.F:
                args.Handled = true;
                FindQuery.Focus(FocusState.Keyboard);
                break;
            case VirtualKey.G:
                args.Handled = true;
                GoLine.Focus(FocusState.Keyboard);
                break;
            case VirtualKey.S when !shift && SaveOriginal.Visibility == Visibility.Visible:
                args.Handled = true;
                OnSaveOriginal(sender, args);
                break;
            case VirtualKey.S:
                args.Handled = true;
                OnSaveText(sender, args);
                break;
            case VirtualKey.Add:
            case (VirtualKey)187:
                args.Handled = true;
                Zoom(1);
                break;
            case VirtualKey.Subtract:
            case (VirtualKey)189:
                args.Handled = true;
                Zoom(-1);
                break;
            case VirtualKey.Number0:
            case VirtualKey.NumberPad0:
                args.Handled = true;
                Zoom(0);
                break;
        }
    }

    /// <summary>Shows the changes before saving. Returns false when the user goes back to editing.</summary>
    private async Task<bool> ReviewChangesAsync(string edited)
    {
        if (edited == savedText) return true;
        string diff;
        bool limited;
        try
        {
            var saved = savedText;
            (var status, diff) = await Task.Run(() => PlayerTextTools.Diff(saved, edited));
            limited = status == PlayerTextTools.Limit;
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            App.Services.Log.Error("player_text_diff_failed", Linguagem.T("Não foi possível mostrar as diferenças. Salvar a cópia mesmo assim?"), error);
            diff = Linguagem.T("Não foi possível mostrar as diferenças. Salvar a cópia mesmo assim?");
            limited = false;
        }
        var lines = new StackPanel { Spacing = 8 };
        if (limited) lines.Children.Add(new TextBlock { Text = Linguagem.T("Há alterações demais para mostrar todas. O resumo exibe o início."), TextWrapping = TextWrapping.Wrap });
        lines.Children.Add(new TextBlock
        {
            Text = diff,
            FontFamily = new FontFamily("Consolas"),
            IsTextSelectionEnabled = true,
            TextWrapping = TextWrapping.NoWrap,
        });
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(lines.Children[^1], "Diferenças");
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = Linguagem.T("Revisar alterações antes de salvar"),
            Content = new ScrollViewer
            {
                Content = lines,
                MaxHeight = 420,
                HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
                HorizontalScrollMode = ScrollMode.Auto,
            },
            PrimaryButtonText = Linguagem.T("Confirmar e salvar"),
            CloseButtonText = Linguagem.T("Voltar à edição"),
            DefaultButton = ContentDialogButton.Primary,
        };
        return await dialog.ShowAsync() == ContentDialogResult.Primary;
    }
}

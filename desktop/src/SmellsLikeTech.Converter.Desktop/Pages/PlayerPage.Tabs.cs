using Microsoft.UI.Xaml;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>Cada arquivo da fila funciona como uma aba: as edições ficam guardadas até salvar ou fechar.</summary>
public sealed partial class PlayerPage
{
    private async void OnCloseTab(object sender, RoutedEventArgs args)
    {
        if (Queue.SelectedItem is not StorageFile file) return;
        // O item selecionado é sempre o arquivo ativo; com alterações, o usuário decide antes de fechar.
        if (file == activeFile && !await ConfirmActiveTextAsync()) return;
        var index = files.IndexOf(file);
        if (file == activeFile)
        {
            ForgetDraft();
            await OpenFileAsync(null);
            activeFile = null;
        }
        restoringSelection = true;
        try
        {
            stashes.Remove(file);
            files.Remove(file);
        }
        finally { restoringSelection = false; }
        if (files.Count > 0) Queue.SelectedIndex = Math.Min(index, files.Count - 1);
        else Status.Text = Linguagem.T("Nenhum arquivo aberto");
        RefreshQueueLabels();
    }
}

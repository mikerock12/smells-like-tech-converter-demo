using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Infrastructure.Configuration;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class SettingsPage
{
    private IdiomaDisponivel? IdiomaSelecionado => IdiomaCombo.SelectedItem as IdiomaDisponivel;

    private void AtualizarBotoesDeIdioma()
    {
        if (IdiomaSelecionado is not { } idioma || BaixarIdioma is null) return;
        var pacote = Linguagem.Pacotes;
        var instalado = pacote.Instalado(idioma.Id);
        IdiomaCombo.IsEnabled = idiomaEmDownload is null;
        BaixarIdioma.IsEnabled = idiomaEmDownload is null && !instalado;
        UsarIdioma.IsEnabled = idiomaEmDownload is null && instalado && pacote.Preferido != idioma.Id;
        ExcluirIdioma.IsEnabled = idiomaEmDownload is null && instalado && idioma.Id != PacotesDeIdioma.Base;
    }

    private void AoEscolherIdioma(object sender, SelectionChangedEventArgs e) => AtualizarBotoesDeIdioma();

    private async void AoBaixarIdioma(object sender, RoutedEventArgs e)
    {
        if (IdiomaSelecionado is not { } idioma || idiomaEmDownload is not null) return;
        using var controle = new CancellationTokenSource();
        idiomaEmDownload = controle;
        AtualizarBotoesDeIdioma();
        AvisoIdioma.Text = Linguagem.T("Baixando o idioma…");
        try
        {
            await Linguagem.Pacotes.BaixarAsync(idioma.Id, controle.Token);
            AvisoIdioma.Text = Linguagem.T("Idioma baixado.");
        }
        catch (OperationCanceledException) when (controle.IsCancellationRequested) { }
        catch (Exception e2) when (e2 is IOException or HttpRequestException or InvalidDataException or UnauthorizedAccessException or OperationCanceledException)
        { AvisoIdioma.Text = Linguagem.T("Não foi possível baixar o idioma."); }
        finally { idiomaEmDownload = null; AtualizarBotoesDeIdioma(); }
    }

    private void AoUsarIdioma(object sender, RoutedEventArgs e)
    {
        if (IdiomaSelecionado is not { } idioma) return;
        RegistrarIdioma(() => Linguagem.Pacotes.Escolher(idioma.Id));
    }

    private void AoExcluirIdioma(object sender, RoutedEventArgs e)
    {
        if (IdiomaSelecionado is not { } idioma) return;
        RegistrarIdioma(() => Linguagem.Pacotes.Excluir(idioma.Id));
    }

    private void RegistrarIdioma(Action salvar)
    {
        try
        {
            salvar();
            AvisoIdioma.Text = Linguagem.Pacotes.Preferido != Linguagem.Pacotes.Atual
                ? Linguagem.T("O idioma será aplicado na próxima abertura do aplicativo.") : Linguagem.T("Preferência de idioma salva.");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or System.Text.Json.JsonException)
        { AvisoIdioma.Text = Linguagem.T("Não foi possível atualizar o idioma."); }
        AtualizarBotoesDeIdioma();
    }
}

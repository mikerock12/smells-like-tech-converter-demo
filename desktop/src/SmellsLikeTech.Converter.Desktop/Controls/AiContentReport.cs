using System.Net.Http.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>
/// Denúncia de voz ou fala criada por IA, sem sair do aplicativo. Vai só o motivo, a versão, a qualidade e o
/// idioma: nenhum arquivo, texto ou identificação. Igual no Android e no site.
/// </summary>
public static class AiContentReport
{
    private static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(15) };

    private static readonly (string Id, string Label)[] Reasons =
    [
        ("ofensivo", "Ofensivo ou discurso de ódio"), ("sexual", "Conteúdo sexual"), ("voz", "Imita a voz de alguém sem autorização"),
        ("golpe", "Golpe ou informação falsa"), ("outro", "Outro problema"),
    ];

    public static UIElement Create(Func<(string Model, string Language)> choice)
    {
        var box = new ComboBox { Header = Linguagem.T("O que há de errado com a voz ou a fala criada?"), MinWidth = 320, ItemsSource = Reasons.Select(r => Linguagem.T(r.Label)).ToList(), SelectedIndex = 0 };
        var note = new TextBlock { Text = Linguagem.T("Vai só o motivo, a versão do app, a qualidade escolhida e o idioma. Nenhum arquivo, texto ou identificação é enviado."), TextWrapping = TextWrapping.Wrap, FontSize = 12 };
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap, FontSize = 12 };
        var send = new Button { Content = Linguagem.T("Enviar denúncia") };
        box.SelectionChanged += (_, _) => { send.IsEnabled = true; status.Text = ""; };
        send.Click += async (_, _) =>
        {
            send.IsEnabled = false;
            var (model, language) = choice();
            var sent = false;
            try
            {
                using var answer = await Http.PostAsJsonAsync("https://converter.smellsliketech.com.br/api/denuncia-ia",
                    new { motivo = Reasons[Math.Max(0, box.SelectedIndex)].Id, app = "windows", versao = BrandInfo.Version, modelo = model, idioma = language });
                sent = answer.IsSuccessStatusCode;
            }
            catch (Exception e) when (e is HttpRequestException or TaskCanceledException) { /* Sem internet: o aviso abaixo pede para tentar de novo. */ }
            send.IsEnabled = !sent;
            status.Text = Linguagem.T(sent ? "Denúncia enviada. Vamos analisar. Para contar mais, escreva para converter@smellsliketech.com.br." : "Não foi possível enviar agora. Confira a internet e tente de novo.");
        };
        return new Expander
        {
            Header = Linguagem.T("Denunciar conteúdo criado por IA"), HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Content = new StackPanel { Spacing = 10, Children = { box, note, send, status } },
        };
    }
}

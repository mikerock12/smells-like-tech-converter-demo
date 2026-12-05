using System.Diagnostics;
using System.Windows.Forms;
using SmellsLikeTech.Converter.Infrastructure.Configuration;

namespace SmellsLikeTech.Converter.Bridge.Tray;

/// <summary>
/// A unica presenca visivel do plugin: um icone perto do relogio.
///
/// Ele nao abre janela nem rouba foco. Existe para o cliente saber que o programa esta
/// ligado, ver de onde vem, e conseguir desligar sem procurar no gerenciador de tarefas.
/// </summary>
public sealed class TrayPresence : IDisposable
{
    private readonly NotifyIcon icone;
    private readonly string enderecoDoSite;
    private readonly PacotesDeIdioma idiomas = new("Plugin");

    public TrayPresence(string enderecoDoSite, int porta, Func<Task> aoSair, Func<string> novoCodigo)
    {
        this.enderecoDoSite = enderecoDoSite;

        var menu = new ContextMenuStrip();
        icone = new NotifyIcon
        {
            Icon = CarregarIcone(),
            Text = Encurtar(T("Smells Like Tech Converter — plugin ligado")),
            Visible = true,
            ContextMenuStrip = menu
        };

        menu.Opening += (_, e) =>
        {
            e.Cancel = false;
            foreach (var item in menu.Items.Cast<ToolStripItem>().ToArray()) item.Dispose();
            menu.RightToLeft = idiomas.DaDireitaParaEsquerda ? RightToLeft.Yes : RightToLeft.No;
            menu.Items.Add(T("Abrir o conversor no navegador"), null, (_, _) => Abrir(enderecoDoSite));
            menu.Items.Add(T("Copiar código para vincular navegador"), null, (_, _) =>
            {
                try
                {
                    Clipboard.SetText(novoCodigo());
                    Abrir(enderecoDoSite + "/plugin");
                }
                catch (System.Runtime.InteropServices.ExternalException)
                {
                    Avisar("Área de transferência indisponível", "Tente copiar o código de novo.");
                }
            });
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(T("Escutando em 127.0.0.1:{0}", porta)).Enabled = false;
            menu.Items.Add(T("Pasta dos resultados"), null, (_, _) => AoAbrirPasta?.Invoke());
            menu.Items.Add(MenuDeIdiomas());
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(T("Sair"), null, async (_, _) =>
            {
                await aoSair();
                Application.Exit();
            });
        };

        icone.DoubleClick += (_, _) => Abrir(enderecoDoSite);
    }

    /// <summary>Ligado pelo programa principal, que sabe qual e a pasta de saida.</summary>
    public Action? AoAbrirPasta { get; set; }

    /// <summary>Aviso curto, usado so quando algo impede o plugin de trabalhar.</summary>
    public void Avisar(string titulo, string mensagem)
    {
        icone.BalloonTipTitle = T(titulo);
        icone.BalloonTipText = T(mensagem);
        icone.BalloonTipIcon = ToolTipIcon.Warning;
        icone.ShowBalloonTip(8_000);
    }

    public void MostrarPronto(string processador)
    {
        icone.Text = Encurtar(T("Smells Like Tech Converter — pronto · {0}", processador));
    }

    private string T(string texto, params object?[] partes) => idiomas.Texto(texto, partes);

    private ToolStripMenuItem MenuDeIdiomas()
    {
        var opcoes = new ToolStripMenuItem(T("Idioma"));
        foreach (var idioma in PacotesDeIdioma.Disponiveis)
        {
            var instalado = idiomas.Instalado(idioma.Id);
            var opcao = new ToolStripMenuItem(idioma.Nome) { Checked = idiomas.Atual == idioma.Id };
            if (!instalado) opcao.DropDownItems.Add(T("Baixar idioma"), null, async (_, _) => await MudarIdioma(async () =>
            {
                await idiomas.BaixarAsync(idioma.Id);
                Avisar("Idioma", "Idioma baixado.");
            }));
            if (instalado && idiomas.Atual != idioma.Id)
                opcao.DropDownItems.Add(T("Usar idioma"), null, async (_, _) => await MudarIdioma(() =>
                {
                    idiomas.Escolher(idioma.Id, aplicarAgora: true);
                    return Task.CompletedTask;
                }));
            if (instalado && idioma.Id != PacotesDeIdioma.Base)
                opcao.DropDownItems.Add(T("Excluir idioma"), null, async (_, _) => await MudarIdioma(() =>
                {
                    idiomas.Excluir(idioma.Id);
                    if (idiomas.Atual == idioma.Id) idiomas.Escolher(PacotesDeIdioma.Base, aplicarAgora: true);
                    return Task.CompletedTask;
                }));
            opcoes.DropDownItems.Add(opcao);
        }
        return opcoes;
    }

    private bool alterandoIdioma;

    private async Task MudarIdioma(Func<Task> acao)
    {
        if (alterandoIdioma) return;
        alterandoIdioma = true;
        try { await acao(); }
        catch (Exception e) when (e is IOException or InvalidDataException or HttpRequestException or UnauthorizedAccessException or OperationCanceledException)
        { Avisar("Idioma", "Não foi possível atualizar o idioma."); }
        finally { alterandoIdioma = false; }
    }

    /// <summary>O texto do icone tem limite de 63 caracteres no Windows.</summary>
    private static string Encurtar(string texto) => texto.Length <= 63 ? texto : texto[..60] + "...";

    private static Icon CarregarIcone()
    {
        var caminho = Path.Combine(AppContext.BaseDirectory, "Assets", "icon.ico");
        if (File.Exists(caminho))
        {
            return new Icon(caminho);
        }

        return SystemIcons.Application;
    }

    private static void Abrir(string endereco)
    {
        try
        {
            using var processo = Process.Start(new ProcessStartInfo { FileName = endereco, UseShellExecute = true });
        }
        catch (Exception excecao) when (excecao is System.ComponentModel.Win32Exception or IOException)
        {
            // Sem navegador padrao configurado: nada a fazer, e nao vale derrubar o plugin.
        }
    }

    public void Dispose()
    {
        icone.Visible = false;
        icone.Dispose();
    }
}

using Microsoft.UI.Xaml.Markup;
using SmellsLikeTech.Converter.Infrastructure.Configuration;

namespace SmellsLikeTech.Converter.Desktop;

public static class Linguagem
{
    public static PacotesDeIdioma Pacotes { get; } = new("Converter");
    public static string T(string original, params object?[] argumentos) => Pacotes.Texto(original, argumentos);

    /// <summary>Andamento com partes separadas por " · " e números no meio: "Criando as vozes · fala 3 de 12".</summary>
    public static string Andamento(string mensagem) => string.Join(" · ", mensagem.Split(" · ").Select(parte =>
    {
        // "Colab: dublando": o nome da máquina fica, a etapa é traduzida.
        foreach (var maquina in new[] { "Colab: ", "VPS: " })
            if (parte.StartsWith(maquina, StringComparison.Ordinal)) return maquina + Andamento(parte[maquina.Length..]);
        var numeros = new List<object?>();
        var molde = System.Text.RegularExpressions.Regex.Replace(parte, @"\d+", m => { numeros.Add(m.Value); return $"{{{numeros.Count - 1}}}"; });
        var frase = T(molde, [.. numeros]);
        return frase == parte ? T(parte) : frase;
    }));
}

[MarkupExtensionReturnType(ReturnType = typeof(string))]
public sealed class TraducaoExtension : MarkupExtension
{
    public string Original { get; set; } = "";
    protected override object ProvideValue() => Linguagem.T(Original);
}

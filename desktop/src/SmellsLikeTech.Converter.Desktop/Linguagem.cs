using Microsoft.UI.Xaml.Markup;
using SmellsLikeTech.Converter.Infrastructure.Configuration;

namespace SmellsLikeTech.Converter.Desktop;

public static class Linguagem
{
    public static PacotesDeIdioma Pacotes { get; } = new("Converter");
    public static string T(string original, params object?[] argumentos) => Pacotes.Texto(original, argumentos);
}

[MarkupExtensionReturnType(ReturnType = typeof(string))]
public sealed class TraducaoExtension : MarkupExtension
{
    public string Original { get; set; } = "";
    protected override object ProvideValue() => Linguagem.T(Original);
}

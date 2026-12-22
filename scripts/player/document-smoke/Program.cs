using SmellsLikeTech.Converter.Desktop.Services;

var fixtures = Path.GetFullPath(args.Single());
var documents = new Dictionary<string, string?>
{
    ["texto.docx"] = "Olá, texto local!\nSegunda linha.",
    ["planilha.xlsx"] = "Dados locais\n\nPopulação\t\t42",
    ["slides.pptx"] = "Primeiro slide\n\nConclusão",
    ["aberto.odt"] = "Documento aberto\n\nParágrafo com acentos.",
    ["aberto.ods"] = "Planilha aberta\n\nTotal\t42",
    ["aberto.odp"] = "Apresentação aberta",
    ["livro.epub"] = "Começo do livro\n\nCapítulo local.\n\nFim do livro",
    ["texto.rtf"] = "Olá!\n😀\t世 Local.",
    ["dados.zip"] = null,
    ["limite.docx"] = null,
    ["entidade.docx"] = null,
    ["fora.epub"] = null,
    ["truncado.rtf"] = null,
};
foreach (var (name, expected) in documents)
{
    var output = PlayerDocumentReader.Read(File.ReadAllBytes(Path.Combine(fixtures, name)));
    if (output != expected) throw new InvalidDataException($"Prévia de {name} divergente.");
    Console.WriteLine(expected is null ? $"Recusa confirmada: {name}" : $"Prévia conferida: {name}");
}

// Codificações legadas pela mesma ABI C: ida e volta exata e recusa sem substituição.
byte[] cp1252 = [0x50, 0x72, 0x65, 0xe7, 0x6f, 0x20, 0x80, 0x0d, 0x0a];
if (PlayerLegacyText.Decode(1, cp1252) != "Preço €\r\n") throw new InvalidDataException("Windows-1252 divergente.");
if (!PlayerLegacyText.Encode(1, "Preço €\r\n")!.SequenceEqual(cp1252)) throw new InvalidDataException("Ida e volta Windows-1252 divergente.");
if (PlayerLegacyText.Decode(3, [0xa4]) != "€" || PlayerLegacyText.Decode(2, [0xa4]) != "¤") throw new InvalidDataException("ISO-8859 divergente.");
if (PlayerLegacyText.Decode(1, [0x41, 0x81]) is not null || PlayerLegacyText.Encode(2, "€") is not null || PlayerLegacyText.Encode(1, "世") is not null)
    throw new InvalidDataException("A codificação legada aceitou bytes ou caracteres inválidos.");
Console.WriteLine("Codificações legadas conferidas: Windows-1252, ISO-8859-1 e ISO-8859-15");

// Ferramentas do editor pela mesma ABI C, com o texto normalizado do TextBox (CR).
var text = "😀 Café\rcafé CAFÉ";
var (found, ranges) = PlayerTextTools.Find(text, "café", PlayerTextTools.IgnoreCase);
if (found != PlayerTextTools.Ok || !ranges.SequenceEqual([(3, 7), (8, 12), (13, 17)])) throw new InvalidDataException("Busca divergente.");
if (PlayerTextTools.Find("a", "(?=a)", PlayerTextTools.Regex).Status != PlayerTextTools.InvalidPattern) throw new InvalidDataException("Regex com lookaround aceita.");
var hostile = System.Diagnostics.Stopwatch.StartNew();
if (PlayerTextTools.Find(new string('a', 100_000) + "!", "(a+)+$", PlayerTextTools.Regex).Ranges.Count != 0 || hostile.Elapsed > TimeSpan.FromSeconds(5))
    throw new InvalidDataException("Regex hostil não terminou em tempo linear.");
if (PlayerTextTools.Replace("a1 a2 a3", "a(\\d)", "<$1>", PlayerTextTools.Regex, 1) != (PlayerTextTools.Ok, 1, "a1 <2> a3")) throw new InvalidDataException("Substituição divergente.");
if (PlayerTextTools.Count("um dois\rtrês") != new PlayerTextTools.Stats(2, 3, 12, 13)) throw new InvalidDataException("Contagem divergente.");
if (PlayerTextTools.Line("😀\rb\rc", 3) != (5, 3)) throw new InvalidDataException("Ir à linha divergente.");
if (PlayerTextTools.Json("{\"a\":[1,2.0]}", 2) != (PlayerTextTools.Ok, "{\n  \"a\": [\n    1,\n    2.0\n  ]\n}", 0, 0)) throw new InvalidDataException("JSON divergente.");
if (PlayerTextTools.Json("{\"a\":\r  tru}", 2) != (PlayerTextTools.InvalidJson, null, 2, 3)) throw new InvalidDataException("Posição do erro JSON divergente.");
if (PlayerTextTools.Diff("a\rb\rc", "a\rB\rc") != (PlayerTextTools.Ok, "@@ -1,3 +1,3 @@\n a\n-b\n+B\n c\n")) throw new InvalidDataException("Diff divergente.");
Console.WriteLine("Ferramentas do editor conferidas: busca, regex linear, substituição, contagem, linha, JSON e diff");


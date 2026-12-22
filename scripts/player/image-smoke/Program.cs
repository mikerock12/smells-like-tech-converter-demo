using System.Text.Json;
using SmellsLikeTech.Converter.Bridge;
using SmellsLikeTech.Converter.Bridge.Hosting;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Infrastructure.Storage;

var state = new ConverterPaths(Path.GetFullPath(args[0]));
var origin = args[1];
var ready = Path.GetFullPath(args[2]);
using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(15));
await using var services = await AppServices.StartAsync(initialPaths: state, cancellationToken: timeout.Token);
var options = new BridgeOptions { Port = 0, AllowedOrigins = new HashSet<string> { origin } };
await using var isolated = new BridgeServer(services, options, null!);
await isolated.IniciarAsync(timeout.Token);
await File.WriteAllTextAsync(ready, JsonSerializer.Serialize(new { address = isolated.Endereco.AbsoluteUri, code = isolated.NovoCodigoDePareamento() }));
Console.WriteLine("Ponte de imagens disponível sem abrir janelas.");
try { await Task.Delay(Timeout.Infinite, timeout.Token); }
catch (OperationCanceledException) when (timeout.IsCancellationRequested) { }

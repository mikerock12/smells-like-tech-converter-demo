using System.Text.Json;
using System.Text.Json.Serialization;

namespace SmellsLikeTech.Converter.Core.Music;

/// <summary>Configuração portátil de um VST3 dentro do projeto musical.</summary>
public static class MusicVst3
{
    public sealed record ParameterValue(uint Id, double Value);

    public static string PathOf(MusicEffect effect) => Text(effect, "caminho");
    public static string ClassIdOf(MusicEffect effect) => Text(effect, "classe");

    public static MusicNative.Plugin Open(MusicEffect effect, uint sampleRate = MusicRules.DefaultSampleRate)
    {
        var plugin = new MusicNative.Plugin(PathOf(effect), ClassIdOf(effect), sampleRate);
        Restore(plugin, effect);
        return plugin;
    }

    public static IReadOnlyList<ParameterValue> Parameters(MusicEffect effect)
    {
        if (effect.Extra?.TryGetValue("parametros", out var json) != true || json.ValueKind != JsonValueKind.Array)
            return [];
        var parameters = new List<ParameterValue>();
        foreach (var item in json.EnumerateArray())
        {
            if (item.ValueKind != JsonValueKind.Object ||
                !item.TryGetProperty("id", out var id) || !id.TryGetUInt32(out var parameterId) ||
                !item.TryGetProperty("valor", out var value) || value.ValueKind != JsonValueKind.Number ||
                !value.TryGetDouble(out var parameterValue) || !double.IsFinite(parameterValue) ||
                parameterValue < 0 || parameterValue > 1)
                throw new InvalidDataException("Parâmetro VST3 inválido no projeto.");
            parameters.Add(new ParameterValue(parameterId, parameterValue));
        }
        return parameters;
    }

    public static void SetParameter(MusicEffect effect, uint id, double value)
    {
        if (!double.IsFinite(value) || value < 0 || value > 1) throw new ArgumentOutOfRangeException(nameof(value));
        var parameters = Parameters(effect).ToDictionary(p => p.Id);
        parameters[id] = new ParameterValue(id, value);
        WriteParameters(effect, parameters.Values);
    }

    public static byte[]? State(MusicEffect effect)
    {
        if (effect.Extra?.TryGetValue("estado", out var json) != true || json.ValueKind != JsonValueKind.String)
            return null;
        var text = json.GetString();
        if (string.IsNullOrEmpty(text)) return null;
        var state = Convert.FromBase64String(text);
        if (state.Length < 12 || state.Length > 16 * 1024 * 1024)
            throw new InvalidDataException("Estado VST3 inválido no projeto.");
        return state;
    }

    public static void Restore(MusicNative.Plugin plugin, MusicEffect effect)
    {
        if (State(effect) is { } state) plugin.SetState(state);
        var available = plugin.Parameters().Where(p => !p.IsReadOnly).ToDictionary(p => p.Id);
        foreach (var parameter in Parameters(effect))
            if (available.ContainsKey(parameter.Id)) plugin.SetParameter(parameter.Id, parameter.Value);
    }

    public static void Capture(MusicNative.Plugin plugin, MusicEffect effect)
    {
        var parameters = plugin.Parameters();
        WriteParameters(effect, parameters.Where(p => !p.IsReadOnly)
            .Select(p => new ParameterValue(p.Id, p.Value)));
        effect.Extra ??= [];
        if (plugin.GetState() is { } state)
            effect.Extra["estado"] = JsonSerializer.SerializeToElement(Convert.ToBase64String(state));
        else
            effect.Extra.Remove("estado");
    }

    public static void ResetAll(MusicNative.Plugin plugin, MusicEffect effect)
    {
        foreach (var parameter in plugin.Parameters())
            if (!parameter.IsReadOnly) plugin.SetParameter(parameter.Id, parameter.DefaultValue);
        Capture(plugin, effect);
    }

    private static void WriteParameters(MusicEffect effect, IEnumerable<ParameterValue> parameters)
    {
        effect.Extra ??= [];
        effect.Extra["parametros"] = JsonSerializer.SerializeToElement(parameters
            .OrderBy(p => p.Id)
            .Select(p => new { id = p.Id, valor = p.Value })
            .ToArray());
    }

    private static string Text(MusicEffect effect, string key)
    {
        if (effect.Extra?.TryGetValue(key, out var json) == true && json.ValueKind == JsonValueKind.String &&
            json.GetString() is { Length: > 0 } text && !text.Contains('\0'))
            return text;
        throw new InvalidDataException($"O efeito VST3 não tem o campo “{key}”.");
    }
}

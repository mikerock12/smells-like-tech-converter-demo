using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace SmellsLikeTech.Converter.Core.Music;

public static partial class MusicNative
{
    public sealed record PluginInfo(string Path, string ClassId, string Name, string Vendor, string Version);

    public sealed record PluginParameterInfo(uint Id, uint Flags, double DefaultValue, double Value,
        int StepCount, string Name, string Units, string ValueText)
    {
        public bool IsReadOnly => (Flags & (1u << 1)) != 0;
        public bool IsDiscrete => StepCount > 0;
    }

    [StructLayout(LayoutKind.Sequential)]
    private unsafe struct PluginInfoNative
    {
        public fixed byte Path[1024];
        public fixed byte ClassId[33];
        public fixed byte Name[128];
        public fixed byte Vendor[128];
        public fixed byte Version[64];
    }

    [StructLayout(LayoutKind.Sequential)]
    private unsafe struct PluginParameterNative
    {
        public uint Id;
        public uint Flags;
        public double DefaultValue;
        public double Value;
        public int StepCount;
        public fixed byte Name[128];
        public fixed byte Units[64];
        public fixed byte ValueText[256];
    }

    public static bool HasVst3 => IsAvailable && (Capabilities() & (1u << 7)) != 0;
    public static bool HasVst3Configuration => HasVst3 && (Capabilities() & (1u << 17)) != 0;

    [LibraryImport(Library, EntryPoint = "slt_plugin_scan", StringMarshalling = StringMarshalling.Utf8)]
    private static unsafe partial int ScanVst3(string? path, PluginInfoNative* infos, uint capacity, out uint count);
    [LibraryImport(Library, EntryPoint = "slt_plugin_open", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int OpenVst3(string path, string classId, uint sampleRate, uint maxFrames, out PluginHandle plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_close")]
    private static partial void CloseVst3(nint plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_latency")]
    private static partial uint PluginLatency(PluginHandle plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_parameter_count")]
    private static partial uint PluginParameterCount(PluginHandle plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_get_parameter")]
    private static partial int GetPluginParameter(PluginHandle plugin, uint index, out PluginParameterNative parameter);
    [LibraryImport(Library, EntryPoint = "slt_plugin_set_parameter_ui")]
    private static partial int SetPluginParameter(PluginHandle plugin, uint id, double value);
    [LibraryImport(Library, EntryPoint = "slt_plugin_format_parameter")]
    private static unsafe partial int FormatPluginParameter(PluginHandle plugin, uint id, double value, byte* text, uint capacity);
    [LibraryImport(Library, EntryPoint = "slt_plugin_get_state")]
    private static unsafe partial int GetPluginState(PluginHandle plugin, byte* data, uint capacity, out uint size);
    [LibraryImport(Library, EntryPoint = "slt_plugin_set_state")]
    private static unsafe partial int SetPluginState(PluginHandle plugin, byte* data, uint size);
    [LibraryImport(Library, EntryPoint = "slt_plugin_has_editor")]
    private static partial uint HasPluginEditor(PluginHandle plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_open_editor", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int OpenPluginEditor(PluginHandle plugin, nint owner, string title);
    [LibraryImport(Library, EntryPoint = "slt_plugin_close_editor")]
    private static partial int ClosePluginEditor(PluginHandle plugin);
    [LibraryImport(Library, EntryPoint = "slt_plugin_editor_is_open")]
    private static partial uint PluginEditorIsOpen(PluginHandle plugin);

    public static unsafe IReadOnlyList<PluginInfo> ScanPlugins(string? path = null)
    {
        if (!HasVst3) return [];
        if (path?.Contains('\0') == true) throw new ArgumentException("Caminho VST3 inválido.", nameof(path));
        var dados = new PluginInfoNative[64];
        uint quantidade;
        fixed (PluginInfoNative* buffer = dados) Conferir(ScanVst3(path, buffer, (uint)dados.Length, out quantidade));
        if (quantidade > dados.Length)
        {
            if (quantidade > 4096) throw new InvalidOperationException("Quantidade de plugins VST3 acima do limite.");
            dados = new PluginInfoNative[quantidade];
            fixed (PluginInfoNative* buffer = dados) Conferir(ScanVst3(path, buffer, (uint)dados.Length, out quantidade));
        }
        var resultado = new List<PluginInfo>();
        fixed (PluginInfoNative* buffer = dados)
        {
            for (var i = 0; i < Math.Min(quantidade, (uint)dados.Length); i++)
            {
                var p = buffer + i;
                resultado.Add(new PluginInfo(Texto(p->Path, 1024), Texto(p->ClassId, 33),
                    Texto(p->Name, 128), Texto(p->Vendor, 128), Texto(p->Version, 64)));
            }
        }
        return resultado;
    }

    private static unsafe string Texto(byte* dados, int capacidade)
    {
        var texto = new ReadOnlySpan<byte>(dados, capacidade);
        var fim = texto.IndexOf((byte)0);
        return Encoding.UTF8.GetString(fim < 0 ? texto : texto[..fim]);
    }

    private sealed class PluginHandle : SafeHandleZeroOrMinusOneIsInvalid
    {
        public PluginHandle() : base(true) { }
        protected override bool ReleaseHandle() { CloseVst3(handle); return true; }
    }

    public sealed class Plugin : IDisposable
    {
        private readonly PluginHandle handle;

        public Plugin(string path, string classId, uint sampleRate = MusicRules.DefaultSampleRate, uint maxFrames = 128)
        {
            if (!HasVst3Configuration) throw new PlatformNotSupportedException("Este núcleo não tem a configuração VST3 da ABI 1.8.");
            Conferir(OpenVst3(path, classId, sampleRate, maxFrames, out handle));
        }

        public uint Latency => PluginLatency(handle);
        public bool HasEditor => HasPluginEditor(handle) != 0;
        public bool IsEditorOpen => !handle.IsClosed && PluginEditorIsOpen(handle) != 0;

        public unsafe IReadOnlyList<PluginParameterInfo> Parameters()
        {
            var count = PluginParameterCount(handle);
            if (count > 4096) throw new InvalidOperationException("Quantidade de parâmetros VST3 acima do limite.");
            var parameters = new List<PluginParameterInfo>((int)count);
            for (uint i = 0; i < count; ++i)
            {
                Conferir(GetPluginParameter(handle, i, out var parameter));
                parameters.Add(new PluginParameterInfo(parameter.Id, parameter.Flags, parameter.DefaultValue,
                    parameter.Value, parameter.StepCount, Texto(parameter.Name, 128), Texto(parameter.Units, 64),
                    Texto(parameter.ValueText, 256)));
            }
            return parameters;
        }

        public void SetParameter(uint id, double value) => Conferir(SetPluginParameter(handle, id, value));

        public unsafe string FormatParameter(uint id, double value)
        {
            var text = new byte[256];
            fixed (byte* data = text)
            {
                Conferir(FormatPluginParameter(handle, id, value, data, (uint)text.Length));
                return Texto(data, text.Length);
            }
        }

        public unsafe byte[]? GetState()
        {
            uint size;
            var query = GetPluginState(handle, null, 0, out size);
            if (query == 7) return null;
            if (query != 4) Conferir(query);
            if (size < 12 || size > 16 * 1024 * 1024) throw new InvalidOperationException("Estado VST3 inválido ou grande demais.");
            var state = new byte[size];
            fixed (byte* data = state) Conferir(GetPluginState(handle, data, size, out size));
            if (size != state.Length) Array.Resize(ref state, (int)size);
            return state;
        }

        public unsafe void SetState(ReadOnlySpan<byte> state)
        {
            if (state.Length < 12 || state.Length > 16 * 1024 * 1024) throw new ArgumentException("Estado VST3 inválido.", nameof(state));
            fixed (byte* data = state) Conferir(SetPluginState(handle, data, (uint)state.Length));
        }

        public void OpenEditor(nint owner, string title) => Conferir(OpenPluginEditor(handle, owner, title));
        public void CloseEditor() => Conferir(ClosePluginEditor(handle));

        public void Dispose()
        {
            if (handle.IsClosed) return;
            if (IsEditorOpen) CloseEditor();
            handle.Dispose();
        }
    }
}

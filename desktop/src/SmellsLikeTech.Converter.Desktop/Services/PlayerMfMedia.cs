using System.Runtime.InteropServices;
using NAudio.CoreAudioApi.Interfaces;
using NAudio.MediaFoundation;
using NAudio.Wave;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal static class PlayerMfMedia
{
    public static IMFSourceReader Open(string path)
    {
        MediaFoundationApi.Startup();
        MediaFoundationInterop.MFCreateSourceReaderFromURL(path, null, out var source);
        return source;
    }

    public static int Select(IMFSourceReader reader, Guid kind, int ordinal)
    {
        reader.SetStreamSelection(MediaFoundationInterop.MF_SOURCE_READER_ALL_STREAMS, false);
        for (var index = 0; index < 64; index++)
        {
            IMFMediaType type;
            try { reader.GetNativeMediaType(index, 0, out type); }
            catch (COMException error) when (error.HResult == unchecked((int)0xc00d36b3)) { break; }
            try
            {
                type.GetGUID(MediaFoundationAttributes.MF_MT_MAJOR_TYPE, out var major);
                if (major != kind || ordinal-- != 0) continue;
                reader.SetStreamSelection(index, true);
                return index;
            }
            finally { Marshal.ReleaseComObject(type); }
        }
        throw new NotSupportedException("A trilha escolhida não está disponível na Media Foundation.");
    }

    public static void Seek(IMFSourceReader reader, TimeSpan position)
    {
        var value = PropVariant.FromLong(position.Ticks);
        var pointer = Marshal.AllocCoTaskMem(Marshal.SizeOf<PropVariant>());
        try
        {
            Marshal.StructureToPtr(value, pointer, false);
            reader.SetCurrentPosition(Guid.Empty, pointer);
        }
        finally { Marshal.FreeCoTaskMem(pointer); }
    }

    public static TimeSpan Duration(IMFSourceReader reader)
    {
        var pointer = Marshal.AllocCoTaskMem(Marshal.SizeOf<PropVariant>());
        try
        {
            Marshal.StructureToPtr(default(PropVariant), pointer, false);
            reader.GetPresentationAttribute(MediaFoundationInterop.MF_SOURCE_READER_MEDIASOURCE, MediaFoundationAttributes.MF_PD_DURATION, pointer);
            var value = Marshal.PtrToStructure<PropVariant>(pointer);
            return TimeSpan.FromTicks(Convert.ToInt64(value.Value));
        }
        finally
        {
            PropVariant.Clear(pointer);
            Marshal.FreeCoTaskMem(pointer);
        }
    }
}

/// <summary>Lê PCM da trilha selecionada, mantendo a posição em tempo da fonte.</summary>
internal sealed class PlayerMfAudioTrack : WaveStream
{
    private readonly IMFSourceReader source;
    private readonly int streamIndex;
    private byte[] pending = [];
    private int pendingRead;
    private int pendingEnd;
    private bool ended;
    private long position;
    private long seekUntil;
    private bool disposed;

    public PlayerMfAudioTrack(string path, int track)
    {
        source = PlayerMfMedia.Open(path);
        try
        {
            streamIndex = PlayerMfMedia.Select(source, MediaTypes.MFMediaType_Audio, track);
            var request = MediaFoundationApi.CreateMediaType();
            try
            {
                request.SetGUID(MediaFoundationAttributes.MF_MT_MAJOR_TYPE, MediaTypes.MFMediaType_Audio);
                request.SetGUID(MediaFoundationAttributes.MF_MT_SUBTYPE, AudioSubtypes.MFAudioFormat_Float);
                source.SetCurrentMediaType(streamIndex, IntPtr.Zero, request);
            }
            finally { Marshal.ReleaseComObject(request); }
            source.GetCurrentMediaType(streamIndex, out var format);
            try
            {
                format.GetUINT32(MediaFoundationAttributes.MF_MT_AUDIO_SAMPLES_PER_SECOND, out var sampleRate);
                format.GetUINT32(MediaFoundationAttributes.MF_MT_AUDIO_NUM_CHANNELS, out var channels);
                WaveFormat = WaveFormat.CreateIeeeFloatWaveFormat(sampleRate, channels);
            }
            finally { Marshal.ReleaseComObject(format); }
            Length = checked((long)(PlayerMfMedia.Duration(source).TotalSeconds * WaveFormat.SampleRate) * WaveFormat.BlockAlign);
        }
        catch { Marshal.ReleaseComObject(source); throw; }
    }

    public override WaveFormat WaveFormat { get; }
    public override long Length { get; }
    public override long Position
    {
        get => position;
        set
        {
            position = Math.Clamp(value, 0, Length);
            position -= position % WaveFormat.BlockAlign;
            seekUntil = TimeSpan.FromSeconds(position / (double)WaveFormat.AverageBytesPerSecond).Ticks;
            PlayerMfMedia.Seek(source, TimeSpan.FromTicks(seekUntil));
            pendingRead = pendingEnd = 0;
            ended = false;
        }
    }

    public override int Read(byte[] buffer, int offset, int count)
    {
        var total = 0;
        while (total < count)
        {
            if (pendingRead == pendingEnd && (ended || !ReadPacket())) break;
            var n = Math.Min(count - total, pendingEnd - pendingRead);
            Buffer.BlockCopy(pending, pendingRead, buffer, offset + total, n);
            pendingRead += n;
            total += n;
        }
        position += total;
        return total;
    }

    private bool ReadPacket()
    {
        for (var attempts = 0; attempts < 4096; attempts++)
        {
            source.ReadSample(streamIndex, 0, out _, out var flags, out var ticks, out var sample);
            try
            {
                if ((flags & (MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_ERROR | MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED)) != 0)
                    throw new InvalidDataException("A trilha de áudio mudou durante a reprodução.");
                ended = (flags & MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_ENDOFSTREAM) != 0;
                if (sample is null)
                {
                    if (ended) return false;
                    continue;
                }

                sample.ConvertToContiguousBuffer(out var media);
                try
                {
                    media.Lock(out var data, out _, out var bytes);
                    try
                    {
                        if (bytes <= 0 || bytes > 4 * 1024 * 1024 || bytes % WaveFormat.BlockAlign != 0)
                            throw new InvalidDataException("Pacote PCM inválido.");
                        var before = Math.Max(0, seekUntil - (long)ticks);
                        var skip = (int)Math.Min(bytes, Math.Round(before * (double)WaveFormat.SampleRate / TimeSpan.TicksPerSecond) * WaveFormat.BlockAlign);
                        if (skip == bytes) { if (ended) return false; continue; }
                        seekUntil = 0;
                        pendingEnd = bytes - skip;
                        pendingRead = 0;
                        if (pending.Length < pendingEnd) pending = new byte[pendingEnd];
                        Marshal.Copy(data + skip, pending, 0, pendingEnd);
                        return true;
                    }
                    finally { media.Unlock(); }
                }
                finally { Marshal.ReleaseComObject(media); }
            }
            finally { if (sample is not null) Marshal.ReleaseComObject(sample); }
        }
        throw new InvalidDataException("A trilha não entregou PCM após a busca.");
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing && !disposed)
        {
            disposed = true;
            Marshal.ReleaseComObject(source);
        }
        base.Dispose(disposing);
    }
}

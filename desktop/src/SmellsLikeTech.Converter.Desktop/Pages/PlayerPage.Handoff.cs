using Microsoft.UI.Xaml;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.Media.Playback;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class PlayerPage
{
    private PlayerSessionStore? sessionStore;
    private PlayerStateFile playerState = PlayerStateFile.Default();
    private MediaPlaybackItem? activePlaybackItem;
    private long? pendingRestorePositionUs;
    private IReadOnlyDictionary<string, string>? pendingRestoreTracks;

    private PlayerSessionStore SessionStore =>
        sessionStore ??= new(Path.Combine(App.Services.Paths.Root, "player"));

    private void InitHandoff()
    {
        playerState = SessionStore.Load();
        HandoffBar.SetCloudBackupEnabled(playerState.CloudBackupEnabled);
        HandoffBar.CurrentPositionUs = CurrentMediaPositionUs;
        HandoffBar.RangeChanged += _ => SavePlayerSession();
        HandoffBar.TracksChanged += tracks =>
        {
            ApplyTracksToPlaybackItem(tracks);
            SavePlayerSession();
        };
        HandoffBar.CloudBackupToggled += OnCloudBackupToggled;
        HandoffBar.RestoreFromCloudRequested += OnRestoreFromCloudRequested;
    }

    private long CurrentMediaPositionUs()
    {
        return Math.Max(0, CurrentPlaybackPosition.Ticks / 10);
    }

    private async Task RestoreOrMergeSessionAsync(IReadOnlyList<string>? explicitPaths)
    {
        var inbound = PlayerHandoffService.Take("player");
        var paused = PlayerHandoffService.ResumeSession();
        var mergedPaths = new List<string>();
        string? targetActivePath = null;

        if (paused is not null)
        {
            mergedPaths.AddRange(paused.QueuePaths);
            targetActivePath = paused.ActivePath;
            pendingRestorePositionUs = paused.PositionUs > 0 ? paused.PositionUs : null;
            pendingRestoreTracks = paused.Tracks;
            HandoffBar.SetRange(paused.Selection);
        }
        // O Player nunca reabre sozinho o último arquivo: ele começa vazio e mostra a lista
        // de recentes, que o usuário toca para reabrir. Só a volta de um estúdio, na mesma
        // sessão, restaura a fila acima.

        if (inbound is not null && !string.IsNullOrWhiteSpace(inbound.FilePath))
        {
            if (!mergedPaths.Contains(inbound.FilePath, StringComparer.OrdinalIgnoreCase))
                mergedPaths.Add(inbound.FilePath);
            // Exportação retornada vira item selecionado sem substituir o original na fila.
            targetActivePath = inbound.FilePath;
            pendingRestorePositionUs = null;
        }

        if (explicitPaths is not null)
        {
            foreach (var p in explicitPaths)
            {
                if (!string.IsNullOrWhiteSpace(p) && !mergedPaths.Contains(p, StringComparer.OrdinalIgnoreCase))
                    mergedPaths.Add(p);
            }
            if (explicitPaths.Count > 0 && inbound is null && !string.Equals(targetActivePath, explicitPaths[0], StringComparison.OrdinalIgnoreCase))
            {
                targetActivePath = explicitPaths[0];
                pendingRestorePositionUs = null;
                pendingRestoreTracks = null;
                HandoffBar.SetRange(null);
            }
        }

        if (mergedPaths.Count == 0) return;

        var existingSet = new HashSet<string>(files.Select(f => f.Path), StringComparer.OrdinalIgnoreCase);
        var toAdd = mergedPaths.Where(p => !existingSet.Contains(p)).ToList();
        if (toAdd.Count > 0) await AddPathsAsync(toAdd);

        if (!string.IsNullOrWhiteSpace(targetActivePath))
        {
            var match = files.FirstOrDefault(f => string.Equals(f.Path, targetActivePath, StringComparison.OrdinalIgnoreCase));
            if (match is not null && !ReferenceEquals(Queue.SelectedItem, match))
                Queue.SelectedItem = match;
        }
    }

    private void AttachPlaybackItemForHandoff(MediaPlaybackItem item)
    {
        activePlaybackItem = item;
        HandoffBar.SetMediaMode(true);
        item.AudioTracksChanged += (_, _) => Ui(() => RefreshPlaybackTracks(item));
        item.VideoTracksChanged += (_, _) => Ui(() => RefreshPlaybackTracks(item));
        RefreshPlaybackTracks(item);
    }

    private void RefreshPlaybackTracks(MediaPlaybackItem item)
    {
        if (!ReferenceEquals(activePlaybackItem, item)) return;
        var audioList = new List<(string Id, string Label)>();
        for (var i = 0; i < item.AudioTracks.Count; i++)
        {
            var tr = item.AudioTracks[i];
            var label = string.IsNullOrWhiteSpace(tr.Name)
                ? (string.IsNullOrWhiteSpace(tr.Language) ? $"{Linguagem.T("Áudio")} {i + 1}" : $"{Linguagem.T("Áudio")} {i + 1} · {tr.Language}")
                : tr.Name;
            audioList.Add(($"track-audio-{i}", label));
        }
        var videoList = new List<(string Id, string Label)>();
        for (var i = 0; i < item.VideoTracks.Count; i++)
        {
            var tr = item.VideoTracks[i];
            var label = string.IsNullOrWhiteSpace(tr.Name) ? $"{Linguagem.T("Vídeo")} {i + 1}" : tr.Name;
            videoList.Add(($"track-video-{i}", label));
        }
        HandoffBar.SetTracks(audioList, videoList, pendingRestoreTracks);
        if (pendingRestoreTracks is not null)
        {
            ApplyTracksToPlaybackItem(pendingRestoreTracks);
            pendingRestoreTracks = null;
        }
    }

    private void ApplyTracksToPlaybackItem(IReadOnlyDictionary<string, string> tracks)
    {
        if (activePlaybackItem is not { } item) return;
        if (tracks.TryGetValue("audio", out var audioId) && audioId.StartsWith("track-audio-", StringComparison.Ordinal) &&
            int.TryParse(audioId["track-audio-".Length..], out var audioIdx) &&
            audioIdx >= 0 && audioIdx < item.AudioTracks.Count)
        {
            item.AudioTracks.SelectedIndex = audioIdx;
        }
        if (tracks.TryGetValue("video", out var videoId) && videoId.StartsWith("track-video-", StringComparison.Ordinal) &&
            int.TryParse(videoId["track-video-".Length..], out var videoIdx) &&
            videoIdx >= 0 && videoIdx < item.VideoTracks.Count)
        {
            item.VideoTracks.SelectedIndex = videoIdx;
        }
    }

    private void PrepareHandoffAndRemember(string target, StorageFile file, string mediaKind)
    {
        var posUs = CurrentMediaPositionUs();
        var range = HandoffBar.CurrentRange;
        var tracks = HandoffBar.SelectedTracks();
        PlayerHandoffService.Offer(target, file.Path, mediaKind, posUs, range, tracks);
        PlayerHandoffService.RememberSession(files.Select(f => f.Path).ToList(), file.Path, posUs, tracks, range);
        SavePlayerSession();
    }

    private void SavePlayerSession()
    {
        try
        {
            var queuePaths = files.Select(f => f.Path).Where(p => !string.IsNullOrWhiteSpace(p)).Take(200).ToList();
            var descriptors = files.Select(f => new PlayerQueueDescriptor(
                PlayerSessionStore.SanitizeLabel(f.Name),
                PlayerSessionStore.InferMediaKind(f.Name))).Take(200).ToList();
            var activeIdx = activeFile is not null ? Math.Max(0, files.IndexOf(activeFile)) : 0;
            var tracks = HandoffBar.SelectedTracks();
            playerState = SessionStore.Save(new PlayerStateFile(
                PlayerSessionStore.Schema,
                playerState.CloudBackupEnabled,
                player is { } current && advancedAudio is null
                    ? playerState.Preferences with { Volume = current.Volume, Tempo = current.PlaybackSession.PlaybackRate }
                    : playerState.Preferences,
                playerState.Playlists,
                new PlayerSessionSnapshot(
                    queuePaths,
                    descriptors,
                    activeIdx,
                    CurrentMediaPositionUs(),
                    tracks,
                    HandoffBar.CurrentRange,
                    DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())));

            if (playerState.CloudBackupEnabled && App.IsReady)
            {
                App.Services.CloudSync.SyncPlayerBackup(playerState);
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or PlayerHandoffException)
        {
            App.Services.Log.Error("player_session_save_failed", Linguagem.T("Não foi possível salvar a sessão do Player."), ex);
        }
    }

    private void OnCloudBackupToggled(bool enabled)
    {
        try
        {
            playerState = SessionStore.Save(playerState with { CloudBackupEnabled = enabled });
            if (App.IsReady)
            {
                var (synced, tombstoned) = App.Services.CloudSync.SyncPlayerBackup(playerState, clearOnDisable: !enabled);
                if (enabled && synced)
                    HandoffBar.ShowStatus(Linguagem.T("Backup de preferências, playlists e sessão ativado no SLT Cloud (sem mídia nem modelos)."));
                else if (!enabled && tombstoned)
                    HandoffBar.ShowStatus(Linguagem.T("Backup no SLT Cloud desativado e cópias anteriores marcadas para remoção."));
            }
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            HandoffBar.ShowStatus(Linguagem.T("Não foi possível atualizar o backup no SLT Cloud."));
            App.Services.Log.Error("player_cloud_backup_failed", "Falha no backup do Player", ex);
        }
    }

    private void OnRestoreFromCloudRequested()
    {
        if (!App.IsReady) return;
        try
        {
            var (restored, found) = App.Services.CloudSync.RestorePlayerBackup(playerState);
            if (!found)
            {
                HandoffBar.ShowStatus(Linguagem.T("Nenhuma sessão ou preferência do Player encontrada no SLT Cloud."));
                return;
            }
            playerState = SessionStore.Save(restored with { CloudBackupEnabled = playerState.CloudBackupEnabled });
            HandoffBar.SetRange(playerState.Session.Selection);
            pendingRestorePositionUs = playerState.Session.PositionUs > 0 ? playerState.Session.PositionUs : null;
            pendingRestoreTracks = playerState.Session.Tracks;
            HandoffBar.ShowStatus(Linguagem.T("Preferências, playlists e sessão restauradas do SLT Cloud."));
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            HandoffBar.ShowStatus(Linguagem.T("Não foi possível restaurar do SLT Cloud."));
            App.Services.Log.Error("player_cloud_restore_failed", "Falha ao restaurar backup do Player", ex);
        }
    }
}

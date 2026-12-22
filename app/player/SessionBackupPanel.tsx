"use client";

import { useState } from "react";
import { getWebCloudSyncEngine } from "@/lib/cloud-sync/engine";
import {
  restorePlayerStateFromCloud,
  saveLocalPlayerState,
  syncPlayerStateToCloud,
  type PlayerLocalState,
  type PlayerPlaylist,
} from "@/lib/player/session";
import { Texto } from "../IdiomaDoSite";

export default function SessionBackupPanel({
  state,
  onChange,
  onSavePlaylist,
}: {
  state: PlayerLocalState;
  onChange: (next: PlayerLocalState) => void;
  onSavePlaylist: (name: string) => void;
}) {
  const [playlistName, setPlaylistName] = useState("");
  const [status, setStatus] = useState("");
  const [busy, setBusy] = useState(false);

  const toggleCloudBackup = async (enabled: boolean) => {
    setBusy(true);
    setStatus("");
    try {
      const next = saveLocalPlayerState({ ...state, cloudBackupEnabled: enabled });
      onChange(next);
      const cloud = getWebCloudSyncEngine();
      const result = await syncPlayerStateToCloud(cloud, next, { clearOnDisable: !enabled });
      if (enabled && result.synced) {
        setStatus("Backup de preferências, playlists e sessão ativado no SLT Cloud (sem mídia nem modelos).");
      } else if (!enabled && result.tombstoned) {
        setStatus("Backup no SLT Cloud desativado e cópias anteriores marcadas para remoção.");
      }
    } catch {
      setStatus("Não foi possível atualizar o backup no SLT Cloud.");
    } finally {
      setBusy(false);
    }
  };

  const restoreFromCloud = async () => {
    setBusy(true);
    setStatus("");
    try {
      const cloud = getWebCloudSyncEngine();
      const { state: restored, restored: found } = await restorePlayerStateFromCloud(cloud, state);
      if (!found) {
        setStatus("Nenhuma sessão ou preferência do Player encontrada no SLT Cloud.");
      } else {
        const saved = saveLocalPlayerState({ ...restored, cloudBackupEnabled: state.cloudBackupEnabled });
        onChange(saved);
        setStatus("Preferências, playlists e sessão restauradas do SLT Cloud.");
      }
    } catch {
      setStatus("Não foi possível restaurar do SLT Cloud.");
    } finally {
      setBusy(false);
    }
  };

  const createPlaylist = () => {
    const clean = playlistName.trim();
    if (!clean) return;
    onSavePlaylist(clean);
    setPlaylistName("");
    setStatus("Playlist salva localmente.");
  };

  const removePlaylist = (playlist: PlayerPlaylist) => {
    const next = saveLocalPlayerState({
      ...state,
      playlists: state.playlists.filter((item) => item.id !== playlist.id),
    });
    onChange(next);
    if (next.cloudBackupEnabled) {
      void syncPlayerStateToCloud(getWebCloudSyncEngine(), next).catch(() => undefined);
    }
  };

  return (
    <details className="slt-player-cloud-panel">
      <summary><Texto mensagem="Sessão, playlists e backup SLT Cloud" /></summary>
      <div className="slt-player-toolbar">
        <label>
          <input
            type="checkbox"
            checked={state.cloudBackupEnabled}
            disabled={busy}
            onChange={(event) => void toggleCloudBackup(event.target.checked)}
          />
          {" "}
          <Texto mensagem="Sincronizar preferências, playlists e sessão no SLT Cloud (sem mídia nem modelos)" />
        </label>
        <button type="button" disabled={busy} onClick={() => void restoreFromCloud()}>
          <Texto mensagem="Restaurar do SLT Cloud" />
        </button>
      </div>
      <div className="slt-player-toolbar">
        <input
          type="text"
          value={playlistName}
          maxLength={80}
          placeholder="Nome da playlist"
          aria-label="Nome da playlist"
          onChange={(event) => setPlaylistName(event.target.value)}
        />
        <button type="button" onClick={createPlaylist} disabled={!playlistName.trim()}>
          <Texto mensagem="Salvar fila como playlist" />
        </button>
      </div>
      {state.playlists.length > 0 && (
        <ul>
          {state.playlists.map((playlist) => (
            <li key={playlist.id}>
              <span>{playlist.name} ({playlist.items.length})</span>
              {" "}
              <button type="button" onClick={() => removePlaylist(playlist)}>
                <Texto mensagem="Remover" />
              </button>
            </li>
          ))}
        </ul>
      )}
      {status && <p role="status"><Texto mensagem={status} /></p>}
    </details>
  );
}

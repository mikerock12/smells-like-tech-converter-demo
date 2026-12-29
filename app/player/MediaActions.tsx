"use client";

import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useTexto } from "../IdiomaDoSite";

const key = "slt.player.argb";
function subscribe(refresh: () => void) {
  window.addEventListener(key, refresh);
  window.addEventListener("storage", refresh);
  return () => { window.removeEventListener(key, refresh); window.removeEventListener("storage", refresh); };
}
let temporary: boolean | undefined;
function read() {
  try { return temporary ?? (localStorage.getItem(key) !== "off"); } catch { return temporary ?? true; }
}
export function useArgb() { return useSyncExternalStore(subscribe, read, () => true); }

export function SpectrumOption() {
  const t = useTexto();
  const enabled = useArgb();
  return <label><input type="checkbox" checked={enabled} onChange={({ target }) => {
    temporary = target.checked;
    try { localStorage.setItem(key, target.checked ? "on" : "off"); temporary = undefined; } catch { /* Navegação privada. */ }
    window.dispatchEvent(new Event(key));
  }} /> {t("Efeitos ARGB no espectro de áudio")}</label>;
}

export function MediaActions({ file, family }: { file: File; family: number }) {
  const t = useTexto();
  const dialog = useRef<HTMLDialogElement>(null);
  const [panel, show] = useState<"info" | "share">();
  const [detail, setDetail] = useState("");
  const [download, setDownload] = useState("");
  useEffect(() => () => { if (download) URL.revokeObjectURL(download); }, [download]);
  useEffect(() => {
    if (!panel) return;
    dialog.current?.showModal();
    if (panel === "share") return;
    const src = URL.createObjectURL(file);
    const media = document.createElement("video");
    const picture = new Image();
    if (panel === "info" && (family === 1 || family === 2)) {
      media.preload = "metadata";
      media.onloadedmetadata = () => setDetail([
        Number.isFinite(media.duration) ? `${media.duration.toFixed(2)} s` : "",
        media.videoWidth ? `${media.videoWidth} × ${media.videoHeight} px` : "",
      ].filter(Boolean).join(" · "));
      media.src = src;
    } else if (panel === "info" && family === 3) {
      picture.onload = () => setDetail(`${picture.naturalWidth} × ${picture.naturalHeight} px`);
      picture.src = src;
    }
    return () => {
      media.onloadedmetadata = picture.onload = null;
      media.removeAttribute("src");
      media.load();
      URL.revokeObjectURL(src);
    };
  }, [panel, file, family]);
  async function share() {
    const data = { files: [file] };
    try {
      if (navigator.share && navigator.canShare?.(data)) return await navigator.share(data);
    } catch (error) {
      if (error instanceof DOMException && error.name === "AbortError") return;
    }
    setDownload(URL.createObjectURL(file));
    show("share");
  }
  return <>
    <button onClick={() => show("info")}>{t("Informações da mídia")}</button>
    <button onClick={() => void share()}>{t("Compartilhar")}</button>
    <dialog ref={dialog} onClose={() => { show(undefined); setDownload(""); setDetail(""); }}
      style={{ maxWidth: "min(90vw, 32rem)", overflowWrap: "anywhere", borderRadius: 16, padding: 24, color: "inherit", background: "var(--player-bg, #202430)" }}>
      <h3>{panel === "info" ? t("Informações da mídia") : t("Compartilhar")}</h3>
      <p>{file.name}</p>
      {panel === "share" ? <>
        <p>{t("O navegador não permite compartilhar este arquivo. Baixe uma cópia e anexe no aplicativo de destino.")}</p>
        <p><a href={download} download={file.name}>{t("Baixar arquivo")}</a></p>
      </> : <>
        <p>{[file.type, `${file.size.toLocaleString()} B`, detail].filter(Boolean).join(" · ")}</p>
        <p>{new Date(file.lastModified).toLocaleString()}</p>
      </>}
      <button onClick={() => dialog.current?.close()}>{t("Fechar")}</button>
    </dialog>
  </>;
}

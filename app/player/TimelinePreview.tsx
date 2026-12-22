"use client";

import { useEffect, useRef, useState } from "react";
import { Texto } from "../IdiomaDoSite";

function once(video: HTMLVideoElement, event: string, signal: AbortSignal) {
  return new Promise<void>((resolve, reject) => {
    signal.throwIfAborted();
    const timeout = window.setTimeout(() => finish(new Error("Tempo esgotado")), 3000);
    const finish = (error?: Error) => {
      window.clearTimeout(timeout);
      video.removeEventListener(event, ready);
      video.removeEventListener("error", abort);
      signal.removeEventListener("abort", abort);
      if (error) reject(error); else resolve();
    };
    const ready = () => finish();
    const abort = () => finish(new Error("Prévia indisponível"));
    video.addEventListener(event, ready, { once: true });
    video.addEventListener("error", abort, { once: true });
    signal.addEventListener("abort", abort, { once: true });
  });
}

export default function TimelinePreview({ url, position, available }: { url: string; position: () => number; available: boolean }) {
  const current = useRef<AbortController>(null);
  const cache = useRef(new Map<number, string>());
  const canvas = useRef<HTMLCanvasElement>(null);
  const [visible, setVisible] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  useEffect(() => () => {
    current.current?.abort();
    const images = cache.current;
    for (const source of images.values()) URL.revokeObjectURL(source);
    images.clear();
  }, [url]);

  async function preview() {
    const key = Math.max(0, Math.floor(position()));
    const controller = new AbortController();
    current.current = controller;
    const video = document.createElement("video");
    const start = performance.now();
    setBusy(true);
    setFailed(false);
    try {
      let address = cache.current.get(key);
      if (!address) {
        video.preload = "auto";
        video.muted = true;
        const loaded = once(video, "loadeddata", controller.signal);
        video.src = url;
        await loaded;
        if (video.mediaKeys || !video.videoWidth || !video.videoHeight) throw new Error("Prévia indisponível");
        if (key !== video.currentTime) {
          const sought = once(video, "seeked", controller.signal);
          video.currentTime = Math.min(video.duration, key);
          await sought;
        }
        const thumb = document.createElement("canvas");
        const scale = 160 / Math.max(video.videoWidth, video.videoHeight);
        thumb.width = Math.max(1, Math.round(video.videoWidth * scale));
        thumb.height = Math.max(1, Math.round(video.videoHeight * scale));
        thumb.getContext("2d")?.drawImage(video, 0, 0, thumb.width, thumb.height);
        const blob = await new Promise<Blob | null>((done) => thumb.toBlob(done, "image/png"));
        controller.signal.throwIfAborted();
        if (!blob || performance.now() - start > 7000) throw new Error("Prévia indisponível");
        const oldest = cache.current.keys().next().value;
        if (cache.current.size >= 12 && oldest !== undefined) {
          URL.revokeObjectURL(cache.current.get(oldest)!);
          cache.current.delete(oldest);
        }
        address = URL.createObjectURL(blob);
      }
      cache.current.delete(key);
      cache.current.set(key, address);
      const picture = new Image();
      picture.src = address;
      await picture.decode();
      controller.signal.throwIfAborted();
      const target = canvas.current;
      if (target) {
        target.width = picture.naturalWidth;
        target.height = picture.naturalHeight;
        target.getContext("2d")?.drawImage(picture, 0, 0);
        setVisible(true);
      }
    } catch {
      if (!controller.signal.aborted) setFailed(true);
    } finally {
      video.removeAttribute("src");
      video.load();
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  return <div className="slt-player-toolbar">
    <button disabled={!available || busy} onClick={() => void preview()}><Texto mensagem="Prévia da posição" /></button>
    <canvas ref={canvas} hidden={!visible} aria-hidden="true" />
    {failed && <output><Texto mensagem="Não foi possível obter o quadro." /></output>}
  </div>;
}

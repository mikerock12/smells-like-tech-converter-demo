"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { readImageMetadata, type ImageMetadata } from "@/lib/player/image-metadata";
import { decodeImagePreview, imagePageCount, type ImagePreviewFrame } from "@/lib/player/image-preview";
import { ImageTileCache, IMAGE_TILE_SIZE, planImageTiles, type ImageTileRequest } from "@/lib/player/tiles";
import { PluginClient } from "@/lib/plugin/cliente";
import { escalaDeEncaixe, fatorDaRoda, zoomNoPonto, ZOOM_MAXIMO, ZOOM_MINIMO } from "@/packages/converter-core/player-zoom.mjs";
import { BotaoDeIcone } from "./icones";
import { Texto, useTexto } from "../IdiomaDoSite";

type Histogram = { red: Uint32Array; green: Uint32Array; blue: Uint32Array };
type Pixel = { x: number; y: number; red: number; green: number; blue: number; alpha: number; hex: string };
type Tile = { request: ImageTileRequest; bitmap: ImageBitmap };

function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = name;
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function HistogramCanvas({ data }: { data?: Histogram }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const canvas = ref.current;
    if (!canvas || !data) return;
    const context = canvas.getContext("2d");
    if (!context) return;
    context.clearRect(0, 0, canvas.width, canvas.height);
    for (const [key, color] of [["red", "#ff5050"], ["green", "#50d080"], ["blue", "#50a0ff"]] as const) {
      const values = data[key];
      const max = Math.max(1, ...values);
      context.fillStyle = color;
      for (let index = 0; index < 256; index++) context.fillRect(index * 2, canvas.height - values[index] / max * canvas.height, 2, values[index] / max * canvas.height);
    }
  }, [data]);
  return <canvas ref={ref} width={512} height={100} aria-label="Histograma RGB" />;
}

function TileCanvas({ tile, x, y }: { tile: Tile; x: number; y: number }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const canvas = ref.current;
    if (!canvas) return;
    canvas.width = IMAGE_TILE_SIZE;
    canvas.height = IMAGE_TILE_SIZE;
    canvas.getContext("2d")?.drawImage(tile.bitmap, 0, 0, canvas.width, canvas.height);
  }, [tile]);
  return <canvas ref={ref} style={{ position: "absolute", left: x * IMAGE_TILE_SIZE, top: y * IMAGE_TILE_SIZE, width: IMAGE_TILE_SIZE, height: IMAGE_TILE_SIZE }} />;
}

export default function ImageViewer({ file, format, onEdit, onConvert }: {
  file: File; format: number; onEdit: () => void; onConvert: () => void;
}) {
  const t = useTexto();
  const [metadata, setMetadata] = useState<ImageMetadata>();
  const [previewMetadata, setPreviewMetadata] = useState<ImageMetadata>();
  const [frames, setFrames] = useState<ImagePreviewFrame[]>([]);
  const [pages, setPages] = useState(1);
  const [page, setPage] = useState(0);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState("");
  const [playing, setPlaying] = useState(true);
  const [loop, setLoop] = useState(true);
  const [rate, setRate] = useState(1);
  const [zoom, setZoom] = useState(1);
  const [rotation, setRotation] = useState(0);
  const [mirror, setMirror] = useState(false);
  const [checker, setChecker] = useState(true);
  const [grid, setGrid] = useState(false);
  const [magnify, setMagnify] = useState(false);
  const [pixel, setPixel] = useState<Pixel>();
  const [histogram, setHistogram] = useState<Histogram>();
  const [beforeAfter, setBeforeAfter] = useState(false);
  const [exposure, setExposure] = useState(0);
  const [gamma, setGamma] = useState(1);
  const [temperature, setTemperature] = useState(0);
  const [slide, setSlide] = useState(false);
  const [slideSeconds, setSlideSeconds] = useState(3);
  const [pan, setPan] = useState({ x: 0, y: 0 });
  const [tiles, setTiles] = useState<Tile[]>([]);
  const [removeMetadata, setRemoveMetadata] = useState(false);
  const [exporting, setExporting] = useState(false);
  const drag = useRef<{ x: number; y: number; panX: number; panY: number } | undefined>(undefined);
  // Dedos na tela (pinça): posição de cada ponteiro, para medir a distância entre eles.
  const touches = useRef(new Map<number, { x: number; y: number }>());
  const pinch = useRef<{ distance: number } | undefined>(undefined);
  const stage = useRef<HTMLDivElement>(null);
  const [box, setBox] = useState({ width: 0, height: 0 });
  const [fullscreen, setFullscreen] = useState(false);
  const cache = useRef(new ImageTileCache());
  const tileGeneration = useRef(0);
  const loadedKey = useRef("");
  const current = frames[page];
  const shownMetadata = previewMetadata ?? metadata;
  const animated = frames.length > 1;
  // Tamanho da imagem como o navegador a desenha (já com a orientação EXIF); os metadados servem até ela carregar.
  const [drawn, setDrawn] = useState<{ url: string; width: number; height: number }>();
  const naturalWidth = (drawn?.url === current?.url ? drawn?.width : undefined) ?? shownMetadata?.width ?? 0;
  const naturalHeight = (drawn?.url === current?.url ? drawn?.height : undefined) ?? shownMetadata?.height ?? 0;
  // A imagem abre inteira: base é a escala em que ela cabe na área (já com o giro); zoom vale sobre isso.
  const base = escalaDeEncaixe(box.width, box.height, naturalWidth, naturalHeight, rotation);
  const actual = zoom * base;
  const tiled = !!current && !!metadata && !beforeAfter && actual >= 2 && metadata.width! * metadata.height! > 16 * 1024 * 1024;

  useEffect(() => {
    let live = true;
    const generation = tileGeneration;
    const tileCache = cache.current;
    queueMicrotask(() => {
      if (!live) return;
      setBusy(true);
      setError("");
      setFrames([]);
      setMetadata(undefined);
      setPreviewMetadata(undefined);
      setPage(0);
      setPan({ x: 0, y: 0 });
      setZoom(1);
      setRotation(0);
      setMirror(false);
      setHistogram(undefined);
      setPixel(undefined);
      loadedKey.current = "";
      (async () => {
        const bytes = new Uint8Array(await file.arrayBuffer());
        const next = readImageMetadata(bytes, format, file.name);

        if (!live) return;
        setMetadata(next);
        setPages(await imagePageCount(file, format, next, new AbortController().signal));
      })().catch((failure) => { if (live) { setError(failure instanceof Error ? failure.message : "Não foi possível abrir a imagem."); setBusy(false); } });
    });
    return () => { live = false; generation.current++; tileCache.close(); setTiles([]); };
  }, [file, format]);

  useEffect(() => {
    if (!metadata || (frames.length > 1 && page < frames.length)) return;
    const key = `${file.name}:${file.size}:${file.lastModified}:${page}`;
    if (loadedKey.current === key) return;
    loadedKey.current = key;
    const controller = new AbortController();
    const generation = ++tileGeneration.current;
    queueMicrotask(() => { setBusy(true); setError(""); });
    decodeImagePreview(file, format, metadata, page, controller.signal).then((preview) => {
      if (generation !== tileGeneration.current) { for (const frame of preview.frames) URL.revokeObjectURL(frame.url); return; }

      setFrames((old) => {
        for (const frame of old) URL.revokeObjectURL(frame.url);
        return preview.frames;
      });
      setPreviewMetadata(preview.metadata);
      setPage((value) => Math.min(value, preview.frames.length - 1));
      setPlaying(preview.metadata.animated === true);
    }).catch((failure) => { if (generation === tileGeneration.current) setError(failure instanceof Error ? failure.message : "Não foi possível abrir a imagem."); })
      .finally(() => { if (generation === tileGeneration.current) setBusy(false); });
    return () => controller.abort();
    // Os metadados retornados pela própria prévia não podem apagar os quadros ao reexecutar o efeito.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [file, metadata, page]);

  useEffect(() => () => {
    setFrames((old) => {
      for (const frame of old) URL.revokeObjectURL(frame.url);
      return [];
    });
  }, [file]);

  useEffect(() => {
    if (!animated || !playing || slide) return;
    const delay = Math.max(16, (current?.durationMs || 100) / rate);
    const timer = setTimeout(() => {
      if (page + 1 < frames.length) setPage(page + 1);
      else if (loop) setPage(0);
      else setPlaying(false);
    }, delay);
    return () => clearTimeout(timer);
  }, [animated, playing, slide, current, page, frames.length, loop, rate]);

  useEffect(() => {
    if (!slide || frames.length < 2) return;
    queueMicrotask(() => setPlaying(false));
    const timer = setInterval(() => setPage((value) => (value + 1) % frames.length), slideSeconds * 1000);
    return () => clearInterval(timer);
  }, [slide, slideSeconds, frames.length]);

  useEffect(() => {
    if (!tiled || !current || !metadata) { queueMicrotask(() => setTiles([])); return; }
    const generation = ++tileGeneration.current;
    const centerX = metadata.width! / 2 - pan.x / actual;
    const centerY = metadata.height! / 2 - pan.y / actual;
    const requests = planImageTiles(metadata.width!, metadata.height!, centerX, centerY, 1);
    Promise.all(requests.map((request) => cache.current.get(current.blob, request, generation, () => tileGeneration.current)))
      .then((loaded) => { if (generation === tileGeneration.current) setTiles(loaded); })
      .catch((failure) => { if (generation === tileGeneration.current && failure?.name !== "AbortError") setError("Não foi possível montar os tiles desta imagem."); });
  }, [tiled, current, metadata, actual, pan]);

  // Mede a área da imagem: ela é reenquadrada quando a janela muda ou entra em tela cheia.
  useEffect(() => {
    const element = stage.current;
    if (!element) return;
    const measure = () => setBox({ width: element.clientWidth, height: element.clientHeight });
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, [current]);

  useEffect(() => {
    const changed = () => {
      const active = !!stage.current && document.fullscreenElement === stage.current;
      setFullscreen(active);
      setZoom(1);
      setPan({ x: 0, y: 0 });
    };
    document.addEventListener("fullscreenchange", changed);
    return () => document.removeEventListener("fullscreenchange", changed);
  }, []);

  // A roda e a pinça chegam em sequência rápida: leem o zoom e o deslocamento mais recentes daqui.
  const view = useRef({ zoom, pan });
  useEffect(() => { view.current = { zoom, pan }; }, [zoom, pan]);

  /** Amplia ou reduz em torno de um ponto da área (cursor, dedos), mantendo esse ponto no lugar. */
  const zoomAt = useCallback((clientX: number, clientY: number, factor: number) => {
    const element = stage.current;
    if (!element || factor === 1) return;
    const bounds = element.getBoundingClientRect();
    const { zoom: oldZoom, pan: oldPan } = view.current;
    const next = zoomNoPonto(oldZoom, oldPan.x, oldPan.y, clientX - bounds.left - bounds.width / 2, clientY - bounds.top - bounds.height / 2,
      factor, Math.min(1, ZOOM_MINIMO / (base || 1)), ZOOM_MAXIMO / (base || 1));
    view.current = { zoom: next.zoom, pan: { x: next.panX, y: next.panY } };
    setZoom(next.zoom);
    setPan(view.current.pan);
  }, [base]);

  // A roda do mouse amplia no ponto do cursor (o React registra "wheel" como passivo: aqui não).
  useEffect(() => {
    const element = stage.current;
    if (!element) return;
    const wheel = (event: WheelEvent) => {
      event.preventDefault();
      const lines = event.deltaMode === 1 ? event.deltaY / 3 : event.deltaMode === 2 ? event.deltaY * 3 : event.deltaY / 100;
      zoomAt(event.clientX, event.clientY, fatorDaRoda(-lines));
    };
    element.addEventListener("wheel", wheel, { passive: false });
    return () => element.removeEventListener("wheel", wheel);
  }, [zoomAt, current]);

  const toggleFullscreen = () => {
    if (document.fullscreenElement) void document.exitFullscreen().catch(() => undefined);
    else void stage.current?.requestFullscreen?.().catch(() => undefined);
  };

  const analyze = useCallback((image: HTMLImageElement) => {
    if (image.naturalWidth * image.naturalHeight > 32 * 1024 * 1024) return;
    const canvas = document.createElement("canvas");
    canvas.width = image.naturalWidth;
    canvas.height = image.naturalHeight;
    const context = canvas.getContext("2d", { willReadFrequently: true });
    if (!context) return;
    context.drawImage(image, 0, 0);
    const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
    const red = new Uint32Array(256), green = new Uint32Array(256), blue = new Uint32Array(256);
    for (let index = 0; index < pixels.length; index += 4) { red[pixels[index]]++; green[pixels[index + 1]]++; blue[pixels[index + 2]]++; }
    setHistogram({ red, green, blue });
    (image as HTMLImageElement & { sltAnalysisCanvas?: HTMLCanvasElement }).sltAnalysisCanvas = canvas;
  }, []);

  const inspectPixel = (event: React.PointerEvent<HTMLImageElement>) => {
    if (!magnify) return;
    const image = event.currentTarget;
    const canvas = (image as HTMLImageElement & { sltAnalysisCanvas?: HTMLCanvasElement }).sltAnalysisCanvas;
    if (!canvas) return;
    const bounds = image.getBoundingClientRect();
    const x = Math.max(0, Math.min(canvas.width - 1, Math.floor((event.clientX - bounds.left) / bounds.width * canvas.width)));
    const y = Math.max(0, Math.min(canvas.height - 1, Math.floor((event.clientY - bounds.top) / bounds.height * canvas.height)));
    const [red, green, blue, alpha] = canvas.getContext("2d")!.getImageData(x, y, 1, 1).data;
    setPixel({ x, y, red, green, blue, alpha, hex: `#${[red, green, blue].map((value) => value.toString(16).padStart(2, "0")).join("").toUpperCase()}` });
  };

  const exportCopy = async () => {
    setExporting(true);
    setError("");
    try {
      if (!removeMetadata) { download(file, file.name.includes(".") ? `${file.name.replace(/(\.[^.]+)$/, "-copia$1")}` : `${file.name}-copia`); return; }
      const plugin = new PluginClient();
      const status = await plugin.procurar();
      if (status.situacao !== "ligado" || !status.apresentacao.player?.imagensTecnicas) throw new Error("A remoção de metadados precisa do plugin.");
      const copy = await plugin.playerImageCopy(file, true);
      download(copy, file.name.replace(/(\.[^.]+)$/, "-sem-metadados$1"));
    } catch (failure) { setError(failure instanceof Error ? failure.message : "Não foi possível exportar a cópia."); }
    finally { setExporting(false); }
  };

  const transform = `translate(-50%, -50%) translate(${pan.x}px, ${pan.y}px) rotate(${rotation}deg) scale(${actual * (mirror ? -1 : 1)}, ${actual})`;
  const compareTransform = `translate(${pan.x}px, ${pan.y}px) rotate(${rotation}deg) scale(${zoom * (mirror ? -1 : 1)}, ${zoom})`;
  const filter = `brightness(${2 ** exposure}) contrast(${gamma}) sepia(${Math.abs(temperature) / 400}) hue-rotate(${temperature}deg)`;
  const fit = () => { setZoom(1); setPan({ x: 0, y: 0 }); };
  return <section className="slt-image-viewer" aria-label={t("Visualizador de imagens")}>
    {busy && <p role="status"><Texto mensagem="Decodificando imagem…" /></p>}
    {error && <p role="alert"><Texto mensagem={error} /></p>}
    {current && <>
      <div ref={stage} className={`slt-image slt-image-stage ${checker ? "slt-image-checker" : ""} ${grid && actual >= 8 ? "slt-image-grid" : ""}`}
        aria-label={t("Imagem: role para ampliar, arraste para mover")}
        onDoubleClick={(event) => { if (zoom > 1.001) fit(); else zoomAt(event.clientX, event.clientY, Math.max(2, 1 / (base || 1)) / zoom); }}
        onPointerDown={(event) => {
          // Botões sobre a imagem (Sair da tela cheia) recebem o próprio clique: a captura do arrasto o roubaria.
          if ((event.target as Element).closest("button")) return;
          touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
          try { event.currentTarget.setPointerCapture(event.pointerId); } catch { /* ponteiro sintético ou já solto */ }
          if (touches.current.size === 2) {
            const [a, b] = [...touches.current.values()];
            pinch.current = { distance: Math.hypot(a.x - b.x, a.y - b.y) };
            drag.current = undefined;
          } else drag.current = { x: event.clientX, y: event.clientY, panX: pan.x, panY: pan.y };
        }}
        onPointerMove={(event) => {
          if (!touches.current.has(event.pointerId)) return;
          touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
          if (pinch.current && touches.current.size >= 2) {
            const [a, b] = [...touches.current.values()];
            const distance = Math.hypot(a.x - b.x, a.y - b.y);
            if (pinch.current.distance > 0) zoomAt((a.x + b.x) / 2, (a.y + b.y) / 2, distance / pinch.current.distance);
            pinch.current = { distance };
          } else if (drag.current && zoom > 1) setPan({ x: drag.current.panX + event.clientX - drag.current.x, y: drag.current.panY + event.clientY - drag.current.y });
        }}
        onPointerUp={(event) => { touches.current.delete(event.pointerId); if (touches.current.size < 2) pinch.current = undefined; drag.current = undefined; }}
        onPointerCancel={(event) => { touches.current.delete(event.pointerId); pinch.current = undefined; drag.current = undefined; }}>
        {tiled ? <div className="slt-image-tiles slt-image-centered" style={{ width: metadata!.width, height: metadata!.height, transform }}>
          {tiles.map((tile) => <TileCanvas key={tile.request.key} tile={tile} x={tile.request.x} y={tile.request.y} />)}
        </div> : beforeAfter ? <div className="slt-image-compare">
          <img key={current.url} src={current.url} alt={file.name} style={{ transform: compareTransform, filter }} onLoad={(event) => analyze(event.currentTarget)} onPointerMove={inspectPixel} />
          <img src={current.url} alt={t("Original sem ajustes visuais")} style={{ transform: compareTransform }} />
        </div> : <img key={current.url} className="slt-image-centered" src={current.url} alt={file.name} draggable={false}
          style={{ width: naturalWidth || undefined, height: naturalHeight || undefined, transform, filter }}
          onLoad={(event) => { const image = event.currentTarget; setDrawn({ url: current.url, width: image.naturalWidth, height: image.naturalHeight }); analyze(image); }}
          onPointerMove={inspectPixel} />}
        {magnify && pixel && <div className="slt-magnifier" style={{ backgroundImage: `url(${current.url})` }} aria-hidden="true" />}
        {fullscreen && <BotaoDeIcone className="slt-image-exit-fullscreen" nome="sairDaTelaCheia" rotulo={t("Sair da tela cheia")} onClick={toggleFullscreen} />}
      </div>
      <div className="slt-player-toolbar slt-gallery-tools">
        <BotaoDeIcone nome={fullscreen ? "sairDaTelaCheia" : "telaCheia"} rotulo={t(fullscreen ? "Sair da tela cheia" : "Tela cheia")} onClick={toggleFullscreen} />
        <button onClick={fit}><Texto mensagem="Ajustar" /></button>
        <button onClick={() => { setZoom(1 / (base || 1)); setPan({ x: 0, y: 0 }); }}>100%</button>
        <label>Zoom <input type="range" aria-label="Zoom" min={ZOOM_MINIMO} max={ZOOM_MAXIMO} step=".05" value={actual}
          onChange={(event) => { const next = event.target.valueAsNumber / (base || 1); setZoom(next); if (next <= 1) setPan({ x: 0, y: 0 }); }} /></label>
        <output>{Math.round(actual * 100)}%</output>
        <button onClick={() => { setRotation((rotation + 90) % 360); fit(); }}><Texto mensagem="Girar" /></button>
        <button aria-pressed={mirror} onClick={() => setMirror(!mirror)}><Texto mensagem="Espelhar" /></button>
        <button aria-pressed={checker} onClick={() => setChecker(!checker)}><Texto mensagem="Xadrez de fundo" /></button>
        <button aria-pressed={grid} onClick={() => setGrid(!grid)}><Texto mensagem="Grade de pixels" /></button>
        <button aria-pressed={magnify} onClick={() => { setMagnify(!magnify); setPixel(undefined); }}><Texto mensagem="Lupa e conta-gotas" /></button>
        <button aria-pressed={beforeAfter} onClick={() => setBeforeAfter(!beforeAfter)}><Texto mensagem="Antes/depois" /></button>
      </div>
      <div className="slt-player-toolbar">
        <label><Texto mensagem="Exposição" /><input type="range" min="-2" max="2" step=".05" value={exposure} onChange={(event) => setExposure(event.target.valueAsNumber)} /></label>
        <label><Texto mensagem="Gama" /><input type="range" min=".5" max="2" step=".05" value={gamma} onChange={(event) => setGamma(event.target.valueAsNumber)} /></label>
        <label><Texto mensagem="Temperatura" /><input type="range" min="-100" max="100" value={temperature} onChange={(event) => setTemperature(event.target.valueAsNumber)} /></label>
      </div>
      {animated && <div className="slt-player-toolbar slt-animation-tools">
        <button onClick={() => setPlaying(!playing)}><Texto mensagem={playing ? "Pausar" : "Reproduzir"} /></button>
        <button disabled={page === 0} onClick={() => { setPlaying(false); setPage(page - 1); }}><Texto mensagem="Quadro anterior" /></button>
        <button disabled={page + 1 >= frames.length} onClick={() => { setPlaying(false); setPage(page + 1); }}><Texto mensagem="Próximo quadro" /></button>
        <span>{page + 1} / {Math.max(pages, frames.length)}{current.durationMs ? ` · ${current.durationMs} ms` : ""}</span>
        <button aria-pressed={loop} onClick={() => setLoop(!loop)}><Texto mensagem="Repetir" /></button>
        <label><Texto mensagem="Velocidade" /><select value={rate} onChange={(event) => setRate(Number(event.target.value))}>{[.25, .5, 1, 2, 4].map((value) => <option key={value} value={value}>{value}×</option>)}</select></label>
        <button aria-pressed={slide} onClick={() => setSlide(!slide)}><Texto mensagem="Slideshow" /></button>
        <label><Texto mensagem="Duração (s)" /><input type="number" min="1" max="60" value={slideSeconds} onChange={(event) => setSlideSeconds(Math.max(1, Math.min(60, event.target.valueAsNumber)))} /></label>
      </div>}
      {pixel && <output className="slt-pixel">x={pixel.x}, y={pixel.y} · RGB({pixel.red}, {pixel.green}, {pixel.blue}) · A={pixel.alpha} · {pixel.hex} · {shownMetadata?.colorSpace ?? "sRGB"}</output>}
      <HistogramCanvas data={histogram} />
      <details className="slt-image-metadata">
        <summary><Texto mensagem="Metadados e informações da imagem" /></summary>
        <dl>
          {Object.entries({ Formato: shownMetadata?.format, Dimensões: `${shownMetadata?.width ?? "?"} × ${shownMetadata?.height ?? "?"}`, "Bits por canal": shownMetadata?.bitDepth, HDR: shownMetadata?.floatHdr ? "float/HDR · prévia SDR com tone mapping" : undefined,
            Alfa: shownMetadata?.alpha ? "sim" : "não", "Tons de cinza": shownMetadata?.grayscale ? "sim" : "não", Quadros: shownMetadata?.frameCount ?? frames.length,
            "Espaço de cor": shownMetadata?.colorSpace, Orientação: shownMetadata?.orientation, ICC: shownMetadata?.icc, "Prévia embutida": shownMetadata?.embeddedPreview ? "sim" : undefined,
            EXIF: shownMetadata?.exif && JSON.stringify(shownMetadata.exif), XMP: shownMetadata?.xmp, IPTC: shownMetadata?.iptc, GPS: shownMetadata?.gps && JSON.stringify(shownMetadata.gps) }).filter(([, value]) => value !== undefined && value !== "")
            .map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{String(value)}</dd></div>)}
        </dl>
      </details>
      <div className="slt-player-toolbar">
        <button onClick={onEdit}><Texto mensagem="Abrir no Editor de Imagem" /></button>
        <button onClick={onConvert}><Texto mensagem="Converter imagem" /></button>
        <label><input type="checkbox" checked={removeMetadata} onChange={(event) => setRemoveMetadata(event.target.checked)} /><Texto mensagem="Remover metadados na cópia" /></label>
        <button disabled={exporting} onClick={() => void exportCopy()}><Texto mensagem={exporting ? "Exportando…" : "Exportar cópia"} /></button>
      </div>
    </>}
  </section>;
}

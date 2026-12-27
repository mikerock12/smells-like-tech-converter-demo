"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { openStereoWorklet } from "@/lib/player/stereo";
import { BrowserTransport, sessionOp } from "@/lib/player/browser-transport";
import { legacyEncodings, playerEngine, type PlayerWasm } from "@/lib/player/native";
import type { AdvancedPlayback } from "@/lib/player/advanced";
import type { PitchMode, TrackOption, TrackSelection, TrackKind } from "@/lib/player/advanced-protocol";
import type { PlayerRange } from "@/lib/player/handoff";
import { listEmbeddedSubtitles, readEmbeddedSubtitle, type EmbeddedSubtitle } from "@/lib/player/embedded-subtitles";
import { languageName } from "@/lib/player/language-name";
import { activeCues, adjustedCues, readSubtitles } from "@/lib/player/subtitles";
import { DEFAULT_SHORTCUTS, matchShortcut, type PlayerShortcutMap } from "@/lib/player/shortcuts";
import {
  bindMediaSessionHandlers,
  supportsPictureInPicture,
  toggleFullscreen,
  togglePictureInPicture,
  updateMediaSessionState,
} from "@/lib/player/media-session";
import { Texto, useTexto } from "../IdiomaDoSite";
import { pcmOutputRates, playbackRates, savePlayback } from "@/lib/player/playback";
import { Bookmarks, Chapters, SkipInterval } from "./PlaybackControls";
import { defaultVideo, saveVideoFrame, usesVideoShader, VideoAdjust, videoStyles, type VideoSettings } from "./VideoAdjust";
import { VideoFilterCanvas } from "./VideoFilterCanvas";
import { AudioPanel, getPcmEffects, setWorkletControls, soundDefaults, tempoPresets } from "./AudioPanel";
import { AudioVisualizer } from "./AudioVisualizer";
import TimelinePreview from "./TimelinePreview";
import { BotaoDeIcone } from "./icones";
import MenuDaBarra from "./MenuDaBarra";
import MusicStage from "./MusicStage";
import SubtitleEditor, { type SubtitleTrack } from "./SubtitleEditor";
import SavedSubtitles from "./SavedSubtitles";
import type { SavedTracks } from "@/lib/player/saved-subtitles";
import { embeddedLabel, EmbeddedSubtitles, loadSubtitleStyle, SubtitleAppearance, subtitleStyleVars, DEFAULT_STYLE } from "./SubtitleSources";

const SUBTITLE_ACCEPT = ".srt,.vtt,.ass,.ssa,.ttml,.dfxp,.xml";

const bands = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];

function clock(value: number) {
  const seconds = Math.max(0, Math.floor(value));
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

export default function MediaPreview({ file, url, audio, title, startAt, playAfterOpen, initialSubtitle, shortcuts = DEFAULT_SHORTCUTS, onPosition, onRange, onTracks, onMetric, ended }: {
  file: File; url: string; audio: boolean; title: string; startAt: number; playAfterOpen: boolean; initialSubtitle?: File; shortcuts?: PlayerShortcutMap; onPosition: (seconds: number) => void; ended: () => boolean;
  onRange: (range?: PlayerRange) => void;
  onTracks?: (tracks: Partial<Record<"audio" | "video" | "subtitle", string>>) => void;
  onMetric?: (event: { type: "seek-start" | "seek-end" } | { type: "stats"; droppedFrames: number; bufferedBytes: number; estimatedMemoryBytes: number }) => void;
}) {
  const t = useTexto();
  const media = useRef<HTMLVideoElement>(null);
  const stage = useRef<HTMLDivElement>(null);
  // A tela cheia leva o vídeo e os controles juntos: antes só o vídeo ia, sem barra nem botões.
  const shell = useRef<HTMLElement>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [controlsShown, setControlsShown] = useState(true);
  const [touches, setTouches] = useState(0);
  const canvas = useRef<HTMLCanvasElement>(null);
  const advanced = useRef<AdvancedPlayback>(null);
  const browserTransport = useRef<BrowserTransport>(null);
  const browserCore = useRef<PlayerWasm>(null);
  const opening = useRef<AdvancedPlayback>(null);
  const revision = useRef(0);
  const returning = useRef<{ position: number; play: boolean }>(null);
  const autoPlay = useRef(playAfterOpen);
  const latest = useRef({ onPosition, ended, repeat: false, a: undefined as number | undefined, b: undefined as number | undefined });
  const graph = useRef<{ context: AudioContext; node?: AudioWorkletNode; analyser?: AnalyserNode } | null>(null);
  const advancedDsp = useRef<AudioWorkletNode>(null);
  const subtitleGeneration = useRef([0, 0]);
  const [time, setTime] = useState(0);
  const [skip, setSkip] = useState(10);
  const savedPosition = useRef(startAt);
  const savedAt = useRef(0);
  const rememberPosition = useCallback((value: number) => {
    savedPosition.current = value;
    if (performance.now() - savedAt.current >= 5000) {
      savedAt.current = performance.now();
      savePlayback(file, { position: value });
    }
  }, [file]);
  useEffect(() => () => savePlayback(file, { position: savedPosition.current }), [file]);
  const [duration, setDuration] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [rate, setRate] = useState(1);
  const [volume, setVolume] = useState(1);
  const [muted, setMuted] = useState(false);
  const lastVolumeRef = useRef(1);
  const [preserve, setPreserve] = useState(true);
  const [pitchMode, setPitchMode] = useState<PitchMode>("preserve");
  const [semitones, setSemitones] = useState(0);
  const [cents, setCents] = useState(0);
  const [pcmRate, setPcmRate] = useState(0);
  const [visualizeAudio, setVisualizeAudio] = useState(false);
  const [repeat, setRepeat] = useState(false);
  const [a, setA] = useState<number>();
  const [b, setB] = useState<number>();
  const [error, setError] = useState("");
  // Núcleo de reserva (mediabunny ou o FFmpeg do plugin) quando o navegador recusa o arquivo.
  const [reserva, setReserva] = useState<{ url: string; soAudio: boolean } | null>(null);
  const [preparo, setPreparo] = useState<string | null>(null);
  const tentouReserva = useRef(false);
  const fimDaReserva = useRef<AbortController | null>(null);
  // O Player remonta este componente a cada arquivo (key), o que já zera a reserva.
  useEffect(() => {
    tentouReserva.current = false;
    return () => fimDaReserva.current?.abort();
  }, [file]);
  useEffect(() => () => { if (reserva) URL.revokeObjectURL(reserva.url); }, [reserva]);
  const urlTocada = reserva?.url ?? url;
  const soSom = reserva ? reserva.soAudio : audio;
  const [tracks, setTracks] = useState<[SubtitleTrack | null, SubtitleTrack | null]>([null, null]);
  const [dsp, setDsp] = useState(false);
  const [meter, setMeter] = useState(0);
  const [rms, setRms] = useState(0);
  const [sound, setSound] = useState(soundDefaults);
  const [sampleRate, setSampleRate] = useState(0);
  const [advancedSampleRate, setAdvancedSampleRate] = useState(0);
  const [eqBands, setEqBands] = useState(() => bands.map(() => 0));
  const [pitchToggle, setPitchToggle] = useState(false);
  const [videoSettings, setVideoSettings] = useState(defaultVideo);
  const [protectedVideo, setProtectedVideo] = useState(false);
  const [shaderReady, setShaderReady] = useState<boolean>();
  const styles = videoStyles(videoSettings);
  const [stats, setStats] = useState("");
  const [mode, setMode] = useState<"browser" | "opening" | "advanced">("browser");
  const [frames, setFrames] = useState(0);
  const [advancedPeak, setAdvancedPeak] = useState(0);
  const [trackOptions, setTrackOptions] = useState<TrackOption[]>([]);
  const [selection, setSelection] = useState<TrackSelection>({ audio: null, video: null });
  // Para os menus da barra: as faixas de áudio e as legendas do arquivo, lidas à parte da reprodução.
  const [fileAudio, setFileAudio] = useState<TrackOption[]>([]);
  const [embedded, setEmbedded] = useState<EmbeddedSubtitle[] | null>(null);
  const [library, setLibrary] = useState<Record<string, SubtitleTrack>>({});
  const [menuOpen, setMenuOpen] = useState(false);
  const [secondSubtitle, setSecondSubtitle] = useState(false);
  const [reading, setReading] = useState<number | null>(null);
  const subtitleFile = useRef<HTMLInputElement>(null);
  const subtitleSlot = useRef(0);
  const settings = useRef<HTMLDetailsElement>(null);
  const subtitleSettings = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    void import("@/lib/player/audio-tracks").then(({ listAudioTracks }) => listAudioTracks(file))
      .then((found) => { if (!signal.aborted) setFileAudio(found); }, () => undefined);
    if (!audio) listEmbeddedSubtitles(file, signal)
      .then((found) => { if (!signal.aborted) setEmbedded(found); }, () => { if (!signal.aborted) setEmbedded([]); });
    return () => controller.abort();
  }, [file, audio]);
  const audioOnly = mode === "advanced" ? selection.video === null : soSom;
  const filterVideo = !audioOnly && !protectedVideo && usesVideoShader(videoSettings);
  const filterVisible = filterVideo && shaderReady;
  const originalStyle = filterVisible ? { ...styles.picture, opacity: 0 } : styles.picture;
  function changeVideoSettings(value: VideoSettings) {
    if (usesVideoShader(value) !== usesVideoShader(videoSettings)) setShaderReady(undefined);
    setVideoSettings(value);
  }
  const sourceChannels = trackOptions.find((track) => track.kind === "audio" && track.id === selection.audio)?.channels;
  const selectedVideo = trackOptions.find((track) => track.kind === "video" && track.id === selection.video)?.video;
  const advancedCodecs = trackOptions.filter((track) => selection[track.kind] === track.id).map((track) => track.codec).filter(Boolean).join(" · ");
  const advancedAvailable = typeof Worker === "function"
    && (typeof VideoDecoder === "function" || audio && typeof AudioDecoder === "function");

  useEffect(() => { latest.current = { onPosition, ended, repeat, a, b }; }, [onPosition, ended, repeat, a, b]);

  const startBrowserTransport = useCallback((el: HTMLVideoElement) => {
    if (!browserCore.current || browserTransport.current || !Number.isFinite(el.duration) || el.seeking) return;
    browserTransport.current = new BrowserTransport(browserCore.current, el, () => setError("Não foi possível avançar neste arquivo."));
    if (!el.paused) browserTransport.current.observe(sessionOp.playing);
    browserTransport.current.observe(sessionOp.clock, el.currentTime);
  }, []);

  useEffect(() => {
    let active = true;
    void playerEngine().then((engine) => {
      if (!active || typeof BigInt !== "function" || typeof engine.slt_player_session_new !== "function") return;
      browserCore.current = engine;
      if (media.current && !advanced.current) startBrowserTransport(media.current);
    }).catch(() => undefined);
    return () => {
      active = false;
      browserTransport.current?.close();
      browserTransport.current = null;
      browserCore.current = null;
    };
  }, [startBrowserTransport]);

  useEffect(() => {
    if (mode === "advanced") media.current?.load();
  }, [mode]);

  useEffect(() => () => {
    ++revision.current;
    opening.current?.close();
    advanced.current?.close();
    const active = graph.current;
    graph.current = null;
    active?.node?.port.postMessage({ close: true });
    if (active) void active.context.close().catch(() => undefined);
  }, []);

  const play = async () => {
    if (advanced.current) {
      if (playing) advanced.current.pause();
      else {
        try { await advanced.current.play(); }
        catch { setError("O navegador recusou a saída de áudio do modo avançado."); }
      }
      return;
    }
    const player = media.current;
    if (!player) return;
    try {
      if (player.paused) {
        setError("");
        if (graph.current) void graph.current.context.resume().catch(() => undefined);
        await player.play();
      } else player.pause();
    } catch (event) {
      if (!(event instanceof DOMException && event.name === "AbortError")) setError("O navegador recusou a reprodução deste arquivo.");
    }
  };

  const seek = useCallback((position: number) => {
    if (advanced.current) advanced.current.seek(position);
    else if (browserTransport.current) browserTransport.current.seek(position);
    else if (media.current && duration > 0) media.current.currentTime = Math.max(0, Math.min(duration, position));
  }, [duration]);
  const position = useCallback(() => advanced.current?.position ?? media.current?.currentTime ?? 0, []);
  const analyseAudio = useCallback((bins: Uint8Array<ArrayBuffer>, pcm: Float32Array<ArrayBuffer>) => {
    if (advanced.current) return advanced.current.analyse(bins, pcm);
    const analyser = graph.current?.analyser;
    if (!analyser) return false;
    analyser.getByteFrequencyData(bins);
    analyser.getFloatTimeDomainData(pcm);
    return true;
  }, []);

  const toggleMute = useCallback(() => {
    if (muted || volume === 0) {
      const restored = lastVolumeRef.current > 0 ? lastVolumeRef.current : 1;
      advanced.current?.setVolume(restored);
      if (media.current) { media.current.muted = false; media.current.volume = restored; }
      setVolume(restored);
      setMuted(false);
    } else {
      lastVolumeRef.current = volume;
      advanced.current?.setVolume(0);
      if (media.current) media.current.muted = true;
      setMuted(true);
    }
  }, [muted, volume]);

  const controlsRef = useRef<{
    play: () => void;
    seek: (target: number) => void;
    position: () => number;
    toggleMute: () => void;
    audioOnly: boolean;
  }>({ play: () => undefined, seek: () => undefined, position: () => 0, toggleMute: () => undefined, audioOnly: false });
  useEffect(() => {
    controlsRef.current = {
      play: () => { void play(); },
      seek,
      position,
      toggleMute,
      audioOnly,
    };
  });

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const action = matchShortcut(e, shortcuts);
      if (!action) return;
      if (action === "playPause" || action === "togglePause") {
        e.preventDefault();
        controlsRef.current.play();
      } else if (action === "seekBack" || action === "rewind") {
        e.preventDefault();
        controlsRef.current.seek(controlsRef.current.position() - 10);
      } else if (action === "seekForward" || action === "fastForward") {
        e.preventDefault();
        controlsRef.current.seek(controlsRef.current.position() + 10);
      } else if (action === "mute") {
        e.preventDefault();
        controlsRef.current.toggleMute();
      } else if (action === "fullscreen" && !controlsRef.current.audioOnly) {
        e.preventDefault();
        void toggleFullscreen(shell.current).then((outcome) => {
          if (outcome === "error" || outcome === "unsupported") setError("Tela cheia indisponível neste navegador.");
        });
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [shortcuts]);

  useEffect(() => bindMediaSessionHandlers({
    onPlay: () => {
      if (advanced.current) void advanced.current.play().catch(() => undefined);
      else void media.current?.play().catch(() => undefined);
    },
    onPause: () => {
      if (advanced.current) advanced.current.pause();
      else media.current?.pause();
    },
    onStop: () => {
      advanced.current?.pause();
      media.current?.pause();
      controlsRef.current.seek(0);
    },
    onSeekBackward: (offset) => controlsRef.current.seek(controlsRef.current.position() - offset),
    onSeekForward: (offset) => controlsRef.current.seek(controlsRef.current.position() + offset),
    onSeekTo: (target) => controlsRef.current.seek(target),
  }), []);

  useEffect(() => {
    updateMediaSessionState({
      title,
      playing,
      duration,
      position: time,
      playbackRate: rate,
    });
  }, [title, playing, duration, time, rate]);

  function restoreBrowser(resume: boolean) {
    const player = media.current;
    const engine = advanced.current;
    if (!player || !engine) return;
    returning.current = { position: engine.position, play: resume };
    advanced.current = null;
    engine.close();
    advancedDsp.current = null;
    setAdvancedSampleRate(0);
    setMode("browser");
    setWaiting(false);
    setPlaying(false);
    setDuration(0);
    const browserRate = rate;
    player.playbackRate = browserRate;
    if ("preservesPitch" in player) {
      player.preservesPitch = pitchMode !== "follow";
      setPreserve(player.preservesPitch);
    }
    setRate(browserRate);
  }

  async function changeMode(requested?: { speed: number; pitchMode: PitchMode; semitones: number }, audioTrack?: number) {
    if (advanced.current) { restoreBrowser(playing); return; }
    const player = media.current;
    const target = canvas.current;
    if (!player || !target || mode === "opening") return;
    const current = ++revision.current;
    setMode("opening");
    let engine: AdvancedPlayback | undefined;
    try {
      const { AdvancedPlayback } = await import("@/lib/player/advanced");
      if (current !== revision.current) return;
      const candidate = new AdvancedPlayback(file, target, (next) => {
        if (advanced.current !== candidate) return;
        const controls = latest.current;
        if (controls.a !== undefined && controls.b !== undefined && next.position >= controls.b) {
          candidate.seek(controls.a);
          return;
        }
        setTime(next.position);
        setPlaying(next.playing);
        setWaiting(next.waiting);
        setFrames(next.frames);
        setAdvancedPeak(next.peak);
        controls.onPosition(next.position);
        rememberPosition(next.position);
      }, () => {
        restoreBrowser(false);
        setError("A decodificação avançada foi interrompida. A reprodução padrão está disponível.");
      }, () => {
        const controls = latest.current;
        if (!controls.repeat && controls.b === undefined) {
          savedPosition.current = 0;
          if (!controls.ended()) return;
        }
        candidate.seek(controls.a ?? 0);
        void candidate.play().catch(() => setError("Não foi possível repetir a mídia."));
      });
      engine = opening.current = candidate;
      const info = await engine.ready;
      if (current !== revision.current) { engine.close(); return; }
      const resume = !player.paused;
      advanced.current = engine;
      opening.current = null;
      browserTransport.current?.close();
      browserTransport.current = null;
      player.pause();
      void graph.current?.context.suspend().catch(() => undefined);
      setMode("advanced");
      setError("");
      setDuration(info.duration);
      setTrackOptions(info.tracks);
      const chosen = audioTrack !== undefined && audioTrack !== info.selection.audio && engine.selectTrack("audio", audioTrack);
      setSelection(chosen ? { ...info.selection, audio: audioTrack } : info.selection);
      engine.setPcmEffects(getPcmEffects(sound));
      engine.setTempo(requested ?? { speed: rate, pitchMode, semitones: semitones + cents / 100 });
      if (requested) {
        setRate(requested.speed);
        setPitchMode(requested.pitchMode);
        setSemitones(requested.semitones);
        setCents(0);
      }
      engine.setOutputRate(pcmRate);
      engine.setVolume(volume);
      engine.seek(player.currentTime || startAt);
      if (resume) void engine.play().catch(() => setError("O navegador recusou a saída de áudio do modo avançado."));
    } catch {
      engine?.close();
      if (current === revision.current) {
        opening.current = null;
        setMode("browser");
        setError("A decodificação avançada não está disponível para as trilhas deste arquivo.");
      }
    }
  }

  function changeTrackSelection(kind: TrackKind, id: number) {
    if (advanced.current?.selectTrack(kind, id)) setSelection({ ...selection, [kind]: id });
  }

  // Fora do modo avançado o navegador toca a primeira faixa; as outras passam por ele.
  const audioTracks = mode === "advanced" ? trackOptions.filter((track) => track.kind === "audio") : fileAudio;
  const currentAudio = mode === "advanced" ? selection.audio : fileAudio[0]?.id ?? null;
  function chooseAudio(id: number) {
    if (id === currentAudio) return;
    if (advanced.current) changeTrackSelection("audio", id);
    else void changeMode(undefined, id);
  }

  useEffect(() => {
    if (!onTracks) return;
    const selected: Partial<Record<"audio" | "video" | "subtitle", string>> = {};
    if (selection.audio !== null) selected.audio = `track-audio-${selection.audio}`;
    if (selection.video !== null) selected.video = `track-video-${selection.video}`;
    if (tracks[0]?.id) selected.subtitle = `subtitle-${tracks[0].id.replace(/[^A-Za-z0-9_-]/g, "").slice(0, 64)}`;
    onTracks(selected);
  }, [onTracks, selection.audio, selection.video, tracks]);

  function changeRate(value: number) {
    if (!Number.isFinite(value)) return;
    if (advanced.current) advanced.current.setTempo({ speed: value, pitchMode, semitones: semitones + cents / 100 });
    else if (media.current) media.current.playbackRate = value;
    setRate(value);
  }

  function changePitch(mode: PitchMode, value: number, fine = cents) {
    if (!Number.isFinite(value) || !Number.isFinite(fine)) return;
    advanced.current?.setTempo({ speed: rate, pitchMode: mode, semitones: value + fine / 100 });
    setPitchMode(mode);
    setSemitones(value);
    setCents(fine);
  }

  function setTempoPreset(preset: typeof tempoPresets[number]) {
    if (!advanced.current && preset.pitchMode === "independent") { void changeMode(preset); return; }
    if (advanced.current) advanced.current.setTempo(preset);
    else if (media.current) {
      media.current.playbackRate = preset.speed;
      media.current.preservesPitch = preset.pitchMode !== "follow";
      setPreserve(media.current.preservesPitch);
    }
    setRate(preset.speed);
    setPitchMode(preset.pitchMode);
    setSemitones(preset.semitones);
    setCents(0);
  }

  const [tagGain, setTagGain] = useState(0);
  useEffect(() => {
    if (!sound.normalize) return;
    let current = true;
    void import("@/lib/player/native").then(({ readAudioTagGain }) => readAudioTagGain(file))
      .then((db) => { if (current) setTagGain(db); }).catch(() => { if (current) setTagGain(0); });
    return () => { current = false; };
  }, [file, sound.normalize]);

  useEffect(() => {
    advanced.current?.setPcmEffects(getPcmEffects(sound));
    const node = advanced.current ? advancedDsp.current : graph.current?.node;
    if (node) setWorkletControls(node, sound, tagGain);
  }, [sound, tagGain]);

  function readMeters({ data }: MessageEvent) {
    if (typeof data.peak === "number") setMeter(data.peak);
    if (typeof data.rms === "number") setRms(data.rms);
  }

  const enableDsp = async () => {
    if (advanced.current) {
      const engine = advanced.current;
      try {
        const { node, rate } = await engine.equalizer(() => {
          advancedDsp.current = null;
          setAdvancedSampleRate(0);
          setError("O equalizador falhou. A saída direta foi restaurada.");
        });
        if (advanced.current === engine) {
          advancedDsp.current = node;
          node.port.onmessage = readMeters;
          setWorkletControls(node, sound, tagGain);
          eqBands.forEach((db, band) => node.port.postMessage({ band, db }));
          setAdvancedSampleRate(rate);
        }
      } catch {
        if (advanced.current === engine) setError("O processamento de áudio não está disponível neste navegador.");
      }
      return;
    }
    const player = media.current;
    if (!player || graph.current) return;
    let context: AudioContext | undefined;
    try {
      context = new AudioContext();
      graph.current = { context };
      await context.resume();
      const node = await openStereoWorklet(context);
      if (graph.current?.context !== context) return;
      const source = context.createMediaElementSource(player);
      node.onprocessorerror = () => {
        source.disconnect();
        source.connect(context!.destination);
        setDsp(false);
        setError("O processamento de áudio falhou. A reprodução direta foi restaurada.");
      };
      const analyser = context.createAnalyser();
      analyser.fftSize = 512;
      analyser.minDecibels = -72;
      analyser.maxDecibels = 0;
      source.connect(node).connect(analyser).connect(context.destination);
      graph.current.node = node;
      graph.current.analyser = analyser;
      eqBands.forEach((db, band) => node.port.postMessage({ band, db }));
      node.port.onmessage = readMeters;
      setWorkletControls(node, sound, tagGain);
      setSampleRate(context.sampleRate);
      setDsp(true);
    } catch {
      if (graph.current?.context === context) {
        graph.current = null;
        setError("O processamento de áudio não está disponível neste navegador.");
      }
      if (context && context.state !== "closed") await context.close().catch(() => undefined);
    }
  };

  function setBand(band: number, db: number) {
    setEqBands((settings) => settings.map((value, index) => index === band ? db : value));
    (advanced.current ? advancedDsp.current : graph.current?.node)?.port.postMessage({ band, db });
  }

  const [subtitleEncoding, setSubtitleEncoding] = useState(0);
  const [subtitleStyle, setSubtitleStyle] = useState(DEFAULT_STYLE);
  useEffect(() => { queueMicrotask(() => setSubtitleStyle(loadSubtitleStyle())); }, []);
  const changeTrack = useCallback((index: number, track: SubtitleTrack | null) => {
    setTracks((previous) => index === 0 ? [track, previous[1]] : [previous[0], track]);
    // Uma legenda já aberta continua no menu depois de trocada ou desativada.
    if (track) setLibrary((known) => ({ ...known, [track.name]: track }));
  }, []);

  // A legenda salva só entra com as duas trilhas vazias; uma transcrição recém-chegada tem preferência.
  const loadSaved = useCallback((saved: SavedTracks) => {
    const open = saved.map((track) => track && { id: crypto.randomUUID(), name: track.name, cues: track.cues, timing: track.timing,
      ...(track.translated && { exportName: `${track.name.split(" · ")[0].replace(/\.[^.]+$/, "")}-traduzida` }) });
    setTracks((previous) => previous.some(Boolean) ? previous : [open[0], open[1]]);
    setLibrary((known) => ({ ...known, ...Object.fromEntries(open.flatMap((track) => track ? [[track.name, track]] : [])) }));
  }, []);

  const readTrack = useCallback(async (file: File, index: number) => {
    // A codificação escolhida vale para a próxima trilha aberta; 0 lê UTF-8 e UTF-16 com BOM.
    const revision = ++subtitleGeneration.current[index];
    try {
      const cues = await readSubtitles(file, subtitleEncoding);
      if (revision === subtitleGeneration.current[index]) {
        changeTrack(index, { id: crypto.randomUUID(), name: file.name, cues, timing: { offsetUs: 0, scale: 1 } });
        setError("");
      }
    } catch (failure) {
      if (revision === subtitleGeneration.current[index]) setError(failure instanceof Error ? failure.message : "Não foi possível ler a legenda.");
    }
  }, [changeTrack, subtitleEncoding]);

  useEffect(() => {
    const generations = subtitleGeneration.current;
    let mounted = true;
    if (initialSubtitle) queueMicrotask(() => { if (mounted) void readTrack(initialSubtitle, 0); });
    return () => { mounted = false; ++generations[0]; ++generations[1]; };
  }, [initialSubtitle, readTrack]);

  useEffect(() => {
    const changed = () => {
      const full = !!shell.current && document.fullscreenElement === shell.current;
      setFullscreen(full);
      setControlsShown(true);
    };
    document.addEventListener("fullscreenchange", changed);
    return () => document.removeEventListener("fullscreenchange", changed);
  }, []);
  // Em tela cheia, tocando, os controles somem depois de 3 s; tocar ou mexer o mouse os traz de volta.
  useEffect(() => {
    if (!fullscreen || !playing || !controlsShown || menuOpen) return;
    const timer = setTimeout(() => setControlsShown(false), 3000);
    return () => clearTimeout(timer);
  }, [fullscreen, playing, controlsShown, menuOpen, touches]);
  const wake = () => { setControlsShown(true); setTouches((n) => n + 1); };
  const goFullscreen = () => void toggleFullscreen(shell.current).then((outcome) => {
    if (outcome === "error" || outcome === "unsupported") setError("Tela cheia indisponível neste navegador.");
  });

  async function loadEmbedded(track: EmbeddedSubtitle, index: number) {
    const name = `${file.name} · ${embeddedLabel(track, t)}`;
    if (library[name]) { ++subtitleGeneration.current[index]; changeTrack(index, library[name]); return; }
    const revision = ++subtitleGeneration.current[index];
    setReading(track.order);
    try {
      const cues = await readEmbeddedSubtitle(file, track, {});
      if (revision !== subtitleGeneration.current[index]) return;
      changeTrack(index, { id: crypto.randomUUID(), name, cues, timing: { offsetUs: 0, scale: 1 } });
      setError("");
    } catch (failure) {
      if (revision === subtitleGeneration.current[index]) setError(failure instanceof Error ? failure.message : "Não foi possível ler a legenda.");
    } finally { setReading(null); }
  }

  function moreSubtitleOptions() {
    const show = () => {
      if (settings.current) settings.current.open = true;
      subtitleSettings.current?.scrollIntoView({ block: "center" });
    };
    if (document.fullscreenElement) void document.exitFullscreen().then(show, show);
    else show();
  }

  const page = typeof document === "undefined" ? "pt-BR" : document.documentElement.lang || "pt-BR";
  const channelName = (count?: number) => count === 1 ? t("Mono") : count === 2 ? t("Estéreo") : count ? `${count - 1}.1` : "";
  const audioItems = audioTracks.length ? audioTracks.map((track, index) => ({
    rotulo: [t("Faixa {0}", index + 1), languageName(track.language, page), track.name, channelName(track.channels)].filter(Boolean).join(" · "),
    marcado: track.id === currentAudio, desligado: !track.supported && track.id !== currentAudio || track.id !== currentAudio && mode !== "advanced" && !advancedAvailable,
    aoEscolher: () => chooseAudio(track.id),
  })) : [{ rotulo: t("Sem faixas de áudio"), desligado: true }];
  const slot = secondSubtitle ? 1 : 0;
  const embeddedNames = (embedded ?? []).map((track) => `${file.name} · ${embeddedLabel(track, t)}`);
  const subtitleItems = [
    { rotulo: t("Desativada"), marcado: !tracks[slot], aoEscolher: () => { ++subtitleGeneration.current[slot]; changeTrack(slot, null); } },
    ...(embedded === null ? [{ rotulo: t("Procurando legendas…"), desligado: true }] : embedded.map((track, index) => ({
      rotulo: [t("Legenda {0}", index + 1), languageName(track.language, page), track.name].filter(Boolean).join(" · "),
      detalhe: track.text ? undefined : t("imagem, sem OCR"), desligado: !track.text || reading !== null,
      marcado: tracks[slot]?.name === embeddedNames[index], aoEscolher: () => void loadEmbedded(track, slot),
    }))),
    ...Object.values(library).filter((track) => !embeddedNames.includes(track.name)).map((track) => ({
      rotulo: track.name, marcado: tracks[slot]?.name === track.name,
      aoEscolher: () => { ++subtitleGeneration.current[slot]; changeTrack(slot, track); },
    })),
    ...(secondSubtitle ? [] : [{ rotulo: t("Segunda legenda"), separar: true, mantem: true, aoEscolher: () => setSecondSubtitle(true) }]),
    { rotulo: t("Abrir legenda…"), separar: secondSubtitle, aoEscolher: () => { subtitleSlot.current = slot; subtitleFile.current?.click(); } },
    { rotulo: t("Mais opções de legenda"), detalhe: t("Sincronia, edição, tradução e aparência"), aoEscolher: moreSubtitleOptions },
  ];

  const timelines = useMemo(() => tracks.map((track) => track ? adjustedCues(track.cues, track.timing) : []), [tracks]);
  const captions = timelines.map((cues) => activeCues(cues, Math.round(time * 1_000_000)));
  return <section className="slt-playback" ref={shell} data-controls={fullscreen && !controlsShown ? "hidden" : "shown"}
    onPointerMove={(event) => { if (fullscreen && event.pointerType === "mouse") wake(); }}>
    <div className="slt-viewer" ref={stage} style={styles.stage} onPointerUp={(event) => {
      // Em tela cheia, um toque na imagem mostra (ou esconde) os controles; pelo teclado, qualquer tecla os mostra.
      if (fullscreen && event.button === 0) { if (controlsShown) setControlsShown(false); else wake(); }
    }}>
      {audioOnly && <MusicStage file={file} title={title} track={mode === "advanced" ? selection.audio ?? undefined : undefined} playing={playing && !waiting} position={position} />}
      {/* Cue renderer below supports two user-provided caption tracks and timing offsets. */}
      {/* eslint-disable-next-line jsx-a11y/media-has-caption */}
      <video ref={media} src={mode === "advanced" ? undefined : urlTocada} preload="metadata" playsInline hidden={soSom || mode === "advanced"} aria-label={title}
        style={originalStyle} onEncrypted={() => setProtectedVideo(true)}
        onLoadedMetadata={(e) => {
          if (advanced.current) return;
          const el = e.currentTarget;
          const length = Number.isFinite(el.duration) ? el.duration : 0;
          startBrowserTransport(el);
          const resume = returning.current;
          returning.current = null;
          setDuration(length);
          setPitchToggle("preservesPitch" in el);
          if (duration === 0) {
            el.playbackRate = rate;
            el.volume = volume;
            if ("preservesPitch" in el) el.preservesPitch = preserve;
          }
          const start = resume?.position ?? startAt;
          if (start > 0 && length > 0) {
            if (browserTransport.current) browserTransport.current.seek(start);
            else el.currentTime = Math.min(start, length);
          }
          if (resume?.play || autoPlay.current) {
            autoPlay.current = false;
            void graph.current?.context.resume().catch(() => undefined);
            // Sem um toque antes (arquivo aberto pelo sistema), o navegador pode recusar o som:
            // fica pausado, à espera do play, sem mensagem de erro.
            void el.play().catch((failure: unknown) => {
              if (!(failure instanceof DOMException && (failure.name === "NotAllowedError" || failure.name === "AbortError")))
                setError("O navegador recusou a reprodução deste arquivo.");
            });
          }
        }}
        onTimeUpdate={(e) => {
          if (advanced.current) return;
          const el = e.currentTarget;
          if (browserTransport.current && !browserTransport.current.observe(sessionOp.clock, el.currentTime)) return;
          if (a !== undefined && b !== undefined && el.currentTime >= b && !el.seeking) seek(a);
          setTime(el.currentTime);
          onPosition(el.currentTime);
          rememberPosition(el.currentTime);
          if (!audio && "getVideoPlaybackQuality" in el) {
            const info = el.getVideoPlaybackQuality();
            setStats(`${el.videoWidth} × ${el.videoHeight} · ${info.droppedVideoFrames}/${info.totalVideoFrames} frames`);
            const buffered = el.buffered.length ? Math.max(0, el.buffered.end(el.buffered.length - 1) - el.currentTime) : 0;
            const estimatedMemoryBytes = (performance as Performance & { memory?: { usedJSHeapSize: number } }).memory?.usedJSHeapSize ?? 0;
            onMetric?.({ type: "stats", droppedFrames: info.droppedVideoFrames,
              bufferedBytes: Math.round(buffered * file.size / Math.max(1, el.duration)), estimatedMemoryBytes });
          }
        }} onSeeking={() => onMetric?.({ type: "seek-start" })} onPlay={() => { if (!advanced.current) setPlaying(true); }}
        onPause={() => { if (!advanced.current) { browserTransport.current?.observe(sessionOp.paused); setPlaying(false); } }}
        onWaiting={() => { if (!advanced.current) { browserTransport.current?.observe(sessionOp.buffering); setWaiting(true); } }}
        onPlaying={() => { if (!advanced.current) { browserTransport.current?.observe(sessionOp.playing); setWaiting(false); } }}
        onCanPlay={() => { if (!advanced.current) setWaiting(false); }}
        onSeeked={(e) => {
          if (advanced.current || e.currentTarget.seeking) return;
          onMetric?.({ type: "seek-end" });
          browserTransport.current?.seeked();
          startBrowserTransport(e.currentTarget);
          if (!e.currentTarget.seeking) {
            const current = e.currentTarget.currentTime;
            setTime(current);
            onPosition(current);
            rememberPosition(current);
          }
          graph.current?.node?.port.postMessage({ flush: true });
        }}
        onEnded={(e) => {
          if (!advanced.current && e.currentTarget.ended) {
            browserTransport.current?.observe(sessionOp.ended);
            setPlaying(false);
            if (a !== undefined && b !== undefined) {
              seek(a);
              void e.currentTarget.play().catch(() => setError("Não foi possível repetir a mídia."));
            } else if (!repeat) {
              savedPosition.current = 0;
              if (ended()) { seek(0); void e.currentTarget.play().catch(() => setError("Não foi possível repetir a mídia.")); }
            }
          }
        }} loop={repeat && b === undefined}
        onError={() => {
          if (advanced.current) return;
          setWaiting(false);
          if (!tentouReserva.current) {
            // Como o LAV no MPC-HC: outro leitor tenta antes de desistir.
            tentouReserva.current = true;
            const controle = new AbortController();
            fimDaReserva.current = controle;
            setError("");
            setPreparo(t("O navegador não abriu este arquivo. Preparando outra leitura…"));
            void import("@/lib/player/reserva").then(({ prepararReserva }) => prepararReserva(file, ({ origem, fracao }) => {
              const porcento = Math.round(Math.min(1, Math.max(0, fracao)) * 100);
              setPreparo(`${t(origem === "plugin" ? "Preparando com o FFmpeg do plugin…" : "Preparando no navegador…")} ${porcento}%`);
            }, controle.signal)).then((pronto) => {
              if (controle.signal.aborted) { URL.revokeObjectURL(pronto.url); return; }
              setPreparo(null);
              setReserva({ url: pronto.url, soAudio: pronto.soAudio });
            }).catch(() => {
              if (controle.signal.aborted) return;
              setPreparo(null);
              browserTransport.current?.observe(sessionOp.failed);
              setError("Nem o navegador nem o plugin conseguiram decodificar esta mídia. Com o plugin ligado, o FFmpeg do PC abre quase qualquer formato.");
            });
            return;
          }
          browserTransport.current?.observe(sessionOp.failed);
          setError("Nem o navegador nem o plugin conseguiram decodificar esta mídia. Com o plugin ligado, o FFmpeg do PC abre quase qualquer formato.");
        }} />
      <canvas ref={canvas} hidden={audioOnly || mode !== "advanced"} aria-label={title} data-frames={frames} style={originalStyle} />
      {filterVideo && <VideoFilterCanvas video={media} canvas={canvas} advanced={mode === "advanced"}
        style={{ ...styles.picture, visibility: filterVisible ? "visible" : "hidden" }} settings={videoSettings} ready={setShaderReady} />}
      {captions.map((cues, track) => cues.length > 0 && <div key={track} className={track ? "slt-captions slt-captions-top" : "slt-captions"} style={subtitleStyleVars(subtitleStyle)} aria-live="polite">
        {cues.map((cue, index) => <span key={`${cue.start}-${index}`}>{cue.text}</span>)}</div>)}
    </div>
    <div className="slt-transport" role="group" aria-label="Playback" onPointerDown={() => { if (fullscreen) wake(); }}>
      <div className="slt-timeline"><output>{clock(time)}</output><input aria-label="Timeline" type="range" min={0} max={duration || 1} step="0.05" disabled={!duration} value={Math.min(time, duration)} onChange={(e) => seek(e.target.valueAsNumber)} /><output>{clock(duration)}</output>
        {/* Áudio, legendas, velocidade e tela cheia ficam ao lado da barra, como nos tocadores comuns. */}
        <span className="slt-barra-opcoes">
          {(!audioOnly || audioTracks.length > 1) && <MenuDaBarra icone="audio" rotulo={t("Faixa de áudio")} titulo={t("Faixa de áudio")} desligado={!duration || mode === "opening"}
            itens={audioItems} aoAbrir={setMenuOpen} />}
          {!audioOnly && <MenuDaBarra icone="legendas" rotulo={t("Legendas")} titulo={t(secondSubtitle ? "Segunda legenda" : "Legendas")} ativo={tracks.some(Boolean)}
            itens={subtitleItems} aoAbrir={(open) => { setMenuOpen(open); if (!open) setSecondSubtitle(false); }} />}
          <MenuDaBarra texto={`${String(rate).replace(".", ",")}×`} rotulo={t("Velocidade")} titulo={t("Velocidade")} desligado={mode === "opening"} aoAbrir={setMenuOpen}
            itens={playbackRates.map((value) => ({ rotulo: `${String(value).replace(".", ",")}×`, marcado: value === rate, aoEscolher: () => changeRate(value) }))} />
        <BotaoDeIcone nome={fullscreen ? "sairDaTelaCheia" : "telaCheia"} rotulo={t(fullscreen ? "Sair da tela cheia" : "Tela cheia")} onClick={goFullscreen} />
        </span>
        <input ref={subtitleFile} type="file" hidden accept={SUBTITLE_ACCEPT} aria-label={t("Abrir legenda…")} onChange={(event) => {
          const chosen = event.target.files?.[0];
          if (chosen) void readTrack(chosen, subtitleSlot.current);
          event.target.value = "";
        }} />
      </div>
      <div className="slt-player-toolbar slt-player-icons">
        <BotaoDeIcone nome="parar" rotulo={t("Parar")} onClick={() => { advanced.current?.pause(); media.current?.pause(); seek(0); }} />
        <BotaoDeIcone nome="voltarSegundos" numero={String(skip)} rotulo={`${t("Voltar")} ${skip} s`} disabled={!duration} onClick={() => seek(time - skip)} />
        <BotaoDeIcone nome={playing ? "pausar" : "tocar"} destaque className="slt-play" rotulo={t(playing ? "Pausar" : "Reproduzir")} onClick={() => void play()} onKeyDown={(e) => {
          if (e.key === "ArrowLeft" || e.key === "ArrowRight") { e.preventDefault(); seek(time + (e.key === "ArrowLeft" ? -skip : skip)); }
        }} />
        <BotaoDeIcone nome="avancarSegundos" numero={String(skip)} rotulo={`${t("Avançar")} ${skip} s`} disabled={!duration} onClick={() => seek(time + skip)} />
        <BotaoDeIcone nome="repetir" rotulo={t("Repetir")} aria-pressed={repeat} destaque={false} className={repeat ? "slt-icone-ativo" : undefined} onClick={() => setRepeat(!repeat)} />
        <span className="slt-volume">
          <BotaoDeIcone nome={muted || volume === 0 ? "mudo" : "volume"} rotulo={t(muted ? "Ativar som" : "Silenciar")} aria-pressed={muted} onClick={toggleMute} />
          <input aria-label="Volume" type="range" min="0" max="1" step="0.01" value={muted ? 0 : volume} onChange={(e) => { const v = e.target.valueAsNumber; advanced.current?.setVolume(v); if (media.current) { media.current.muted = v === 0; media.current.volume = v; } setVolume(v); setMuted(v === 0); }} />
        </span>
        {!audioOnly && mode !== "advanced" && supportsPictureInPicture() && <BotaoDeIcone nome="janelaFlutuante" rotulo={t("Janela flutuante")} onClick={() => void togglePictureInPicture(media.current).then((outcome) => { if (outcome === "error" || outcome === "unsupported") setError("Janela flutuante indisponível neste navegador."); })} />}
      </div>
      {waiting && <p role="status"><Texto mensagem="Carregando mídia…" /></p>}
      {preparo && <p role="status">{preparo}</p>}
      {error && <p role="alert"><Texto mensagem={error} /></p>}
      <details className="slt-advanced" ref={settings}>
        <summary><Texto mensagem="Controles avançados" /></summary>
        <div className="slt-player-toolbar">
          <label><Texto mensagem="Velocidade" /><select value={rate} disabled={mode === "opening"} onChange={(e) => changeRate(Number(e.target.value))}>
            {playbackRates.map((value) => <option key={value} value={value}>{value}×</option>)}
            {!playbackRates.includes(rate) && <option value={rate}>{rate}×</option>}
          </select></label>
          <label><Texto mensagem="Ajuste fino de velocidade" />
            <input disabled={mode === "opening"} type="range" min=".25" max="4" step=".05" value={rate} onChange={(e) => changeRate(e.target.valueAsNumber)} />
          </label>
          <SkipInterval value={skip} change={setSkip} />
          {advancedAvailable && mode === "browser" && <button onClick={() =>
            void changeMode({ speed: rate, pitchMode: "independent", semitones: 0 })}><Texto mensagem="Tonalidade independente" /></button>}
          <label><Texto mensagem="Predefinição de reprodução" /><select value="" disabled={mode === "opening"} onChange={(event) => {
            const preset = tempoPresets[Number(event.target.value)];
            if (preset && (preset.pitchMode !== "independent" || advancedAvailable || advanced.current)) setTempoPreset(preset);
          }}>
            <option value="" disabled>—</option>
            {tempoPresets.map((preset, index) => <option key={preset.label} value={index}
              disabled={preset.pitchMode === "independent" && !advancedAvailable && mode !== "advanced"}>{t(preset.label)}</option>)}
          </select></label>
          {pitchToggle && mode !== "advanced" && <label><input type="checkbox" checked={preserve} onChange={(e) => {
            if (media.current) media.current.preservesPitch = e.target.checked;
            setPreserve(e.target.checked);
            setPitchMode(e.target.checked ? "preserve" : "follow");
          }} /><Texto mensagem="Manter tonalidade" /></label>}
          {advancedAvailable && <button disabled={mode === "opening"} onClick={() => void changeMode()}><Texto mensagem={mode === "advanced" ? "Voltar à reprodução padrão" : "Usar decodificação avançada"} /></button>}
          {mode === "advanced" && advancedCodecs && <output>{advancedCodecs}</output>}
          <label><input type="checkbox" checked={repeat} onChange={(e) => setRepeat(e.target.checked)} /><Texto mensagem="Repetir" /></label>
          <button disabled={!duration} onClick={() => { setA(time); setB(undefined); onRange(); }}>A {a === undefined ? "" : clock(a)}</button>
          <button disabled={a === undefined || time <= a} onClick={() => {
            if (a === undefined) return;
            setB(time);
            onRange({ startUs: Math.round(a * 1_000_000), endUs: Math.round(time * 1_000_000) });
          }}>B {b === undefined ? "" : clock(b)}</button>
          {(a !== undefined || b !== undefined) && <button onClick={() => { setA(undefined); setB(undefined); onRange(); }}><Texto mensagem="Limpar intervalo" /></button>}
        </div>
        {duration > 0 && <Chapters file={file} seek={seek} />}
        <Bookmarks file={file} now={position} seek={seek} clock={clock} ready={duration > 0} />
        {(rate === .25 || rate === 4) && <p><Texto mensagem="A qualidade do áudio pode cair nesta velocidade." /></p>}
        {mode === "advanced" && selection.audio !== null && <div className="slt-player-toolbar">
          <label><Texto mensagem="Taxa PCM de saída" />
            <select aria-label={t("Taxa PCM de saída")} value={pcmRate} onChange={(event) => {
              const next = Number(event.target.value);
              advanced.current?.setOutputRate(next);
              setPcmRate(next);
            }}>
              <option value={0}>{t("Taxa da fonte")}</option>
              {pcmOutputRates.map((rate) => <option key={rate} value={rate}>{rate / 1000} kHz</option>)}
            </select>
          </label>
          <label><Texto mensagem="Tonalidade" />
            <select value={pitchMode} onChange={(event) => {
              const value = event.target.value;
              if (value === "preserve" || value === "follow" || value === "independent") changePitch(value, semitones);
            }}>
              <option value="preserve">{t("Manter tonalidade")}</option>
              <option value="follow">{t("Acompanhar velocidade")}</option>
              <option value="independent">{t("Independente")}</option>
            </select>
          </label>
          {pitchMode === "independent" && <label><Texto mensagem="Semitons" />
            <input type="range" min="-12" max="12" step=".1" value={semitones} onChange={(e) => changePitch(pitchMode, e.target.valueAsNumber)} />
            <output>{semitones > 0 ? "+" : ""}{semitones.toFixed(1)}</output>
          </label>}
          {pitchMode === "independent" && <label><Texto mensagem="Centésimos de semitom" />
            <input type="range" min="-50" max="50" step="1" value={cents} onChange={(event) => changePitch(pitchMode, semitones, event.target.valueAsNumber)} />
            <output>{cents}</output>
          </label>}
        </div>}
        {!audioOnly && <>
          {filterVideo && shaderReady === false && <p role="status"><Texto mensagem="Filtros avançados de vídeo indisponíveis" /></p>}
          <VideoAdjust value={videoSettings} change={changeVideoSettings} protectedVideo={protectedVideo} capture={(format) => {
            const source = advanced.current ? canvas.current : media.current;
            if (!source || protectedVideo) return;
            void saveVideoFrame(source, format).catch(() => setError("Não foi possível obter o quadro."));
          }} />
          <TimelinePreview url={url} position={position} available={duration > 0 && !protectedVideo} />
          {mode === "advanced" && <div className="slt-player-toolbar">
            <button onClick={() => advanced.current?.stepFrame(-1)}><Texto mensagem="Quadro anterior" /></button>
            <button onClick={() => advanced.current?.stepFrame(1)}><Texto mensagem="Próximo quadro" /></button>
          </div>}
          <output>{mode === "advanced" ? `${frames} frames` : stats}
            {selectedVideo && ` · ${selectedVideo.width} × ${selectedVideo.height} · ${selectedVideo.fps.toFixed(2)} fps · ${Math.round(selectedVideo.bitrate / 1000)} kb/s`}
            {selectedVideo && [selectedVideo.color.primaries, selectedVideo.color.transfer, selectedVideo.color.matrix,
              selectedVideo.color.fullRange == null ? null : t(selectedVideo.color.fullRange ? "Faixa completa" : "Faixa limitada")].filter(Boolean).map((label) => ` · ${label}`)}
            {selectedVideo && ["pq", "hlg", "smpte2084", "arib-std-b67"].includes(selectedVideo.color.transfer ?? "") && ` · ${t("Saída do canvas em SDR")}`}
          </output>
        </>}
        {mode === "advanced" && <div className="slt-player-toolbar">
          {!audio && selection.audio !== null && <label><input type="checkbox" checked={audioOnly} onChange={(event) => {
            const updated = advanced.current?.audioOnly(event.target.checked);
            if (updated) setSelection(updated);
          }} /><Texto mensagem="Ouvir só o áudio" /></label>}
          {(["video"] as const).map((kind) => {
            const options = trackOptions.filter((track) => track.kind === kind);
            if (options.length < 2 || audioOnly) return null;
            return <label key={kind}><Texto mensagem="Trilha de vídeo" />
              <select value={selection[kind] ?? ""} onChange={(event) => changeTrackSelection(kind, Number(event.target.value))}>
                {options.map((track) => <option key={track.id} value={track.id} disabled={!track.supported}>
                  {track.number} · {[track.name, track.language === "und" ? "" : track.language, track.codec].filter(Boolean).join(" · ")}
                </option>)}
              </select>
            </label>;
          })}
        </div>}
        <div className="slt-player-toolbar" ref={subtitleSettings}>
          <label><Texto mensagem="Codificação da legenda" /> <select value={subtitleEncoding} onChange={(e) => setSubtitleEncoding(Number(e.target.value))}>
            <option value={0}>{t("Automática (UTF-8/UTF-16)")}</option>
            {legacyEncodings.map(({ id, label }) => <option key={id} value={id}>{label}</option>)}
          </select></label>
          {[0, 1].map((index) => <label key={index}><Texto mensagem="Legenda" /> {index + 1}<input type="file" accept={SUBTITLE_ACCEPT} onChange={(e) => { const file = e.target.files?.[0]; if (file) void readTrack(file, index); e.target.value = ""; }} /></label>)}
        </div>
        {!audio && <EmbeddedSubtitles file={file} tracks={embedded} load={(index, name, cues) => {
          ++subtitleGeneration.current[index];
          changeTrack(index, { id: crypto.randomUUID(), name, cues, timing: { offsetUs: 0, scale: 1 } });
        }} />}
        <SavedSubtitles file={file} tracks={tracks} load={loadSaved} />
        {!audioOnly && <SubtitleAppearance style={subtitleStyle} change={setSubtitleStyle} />}
        {tracks.map((track, index) => track && <SubtitleEditor key={track.id} track={track} change={(next) => changeTrack(index, next)}
          translated={(next) => { ++subtitleGeneration.current[1 - index]; changeTrack(1 - index, next); }}
          remove={() => { ++subtitleGeneration.current[index]; changeTrack(index, null); }} seek={seek} position={position} />)}
        {(mode === "advanced" ? selection.audio !== null : dsp) && <>
          <label><input type="checkbox" checked={visualizeAudio} onChange={(event) => setVisualizeAudio(event.target.checked)} />
            <Texto mensagem="Visualizar áudio" /></label>
          {visualizeAudio && <AudioVisualizer file={file} duration={duration} playing={playing} position={position} analyse={analyseAudio} />}
        </>}
        {mode === "advanced" && advancedSampleRate === 0 && <label className="slt-level"><Texto mensagem="Pico de áudio" /><meter min={0} max={1} value={advancedPeak} /></label>}
        {(mode === "advanced" ? advancedSampleRate > 0 : dsp) && <AudioPanel settings={sound} change={setSound} fades={mode === "advanced"} sourceChannels={mode === "advanced" ? sourceChannels : 0}
          peak={playing ? meter : 0} rms={playing ? rms : 0} preset={(values) => {
            setEqBands([...values]);
            const node = advanced.current ? advancedDsp.current : graph.current?.node;
            values.forEach((db, band) => node?.port.postMessage({ band, db }));
          }} />}
        {(mode !== "advanced" || selection.audio !== null) && ((mode === "advanced" ? advancedSampleRate > 0 : dsp)
          ? <div className="slt-eq">{bands.map((frequency, index) => <label key={frequency}>{frequency} Hz<input type="range" min="-12" max="12" step="1" value={eqBands[index]} disabled={frequency >= (mode === "advanced" ? advancedSampleRate : sampleRate) / 2} onChange={(e) => setBand(index, e.target.valueAsNumber)} /></label>)}</div>
          : <button onClick={() => void enableDsp()}><Texto mensagem="Ativar equalizador estéreo" /></button>)}
      </details>
    </div>
  </section>;
}

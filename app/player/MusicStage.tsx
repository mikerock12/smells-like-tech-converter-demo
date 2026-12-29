"use client";

import { useEffect, useRef } from "react";
import type { SpectrumFollower } from "@/lib/player/spectrum";
import { useTexto } from "../IdiomaDoSite";

import { useArgb } from "./MediaActions";

const BARS = 144;

/** A tela da música: o nome e o espectro do som que está tocando, como no Android e no Windows. */
export default function MusicStage({ file, title, track, playing, position }: {
  file: File; title: string; track?: number; playing: boolean; position: () => number;
}) {
  const t = useTexto();
  const effects = useArgb();
  const canvas = useRef<HTMLCanvasElement>(null);
  const follower = useRef<SpectrumFollower>(null);
  const levels = useRef(new Float32Array(BARS));

  useEffect(() => {
    let active = true;
    let current: SpectrumFollower | undefined;
    void import("@/lib/player/spectrum").then(async ({ SpectrumFollower }) => {
      if (!active) return;
      current = new SpectrumFollower(file);
      if (await current.open(track) && active) follower.current = current;
    }).catch(() => undefined);
    return () => { active = false; follower.current = null; current?.close(); };
  }, [file, track]);

  useEffect(() => {
    const target = canvas.current;
    const context = target?.getContext("2d");
    if (!target || !context) return;
    const wanted = new Float32Array(BARS);
    const shown = levels.current;
    const still = matchMedia("(prefers-reduced-motion: reduce)").matches;
    const style = getComputedStyle(target);
    const accent = style.getPropertyValue("--player-accent").trim() || "#ffad56";
    let frame = 0, last = 0;
    const draw = (now: number) => {
      const step = Math.min(.1, (now - last) / 1000);
      last = now;
      const moving = playing && !still;
      if (!moving || !follower.current) wanted.fill(0);
      else if (!follower.current.read(position(), wanted)) for (let i = 0; i < BARS; i++) wanted[i] *= .9;
      const scale = Math.min(2, devicePixelRatio || 1);
      const width = Math.round(target.clientWidth * scale), height = Math.round(target.clientHeight * scale);
      if (target.width !== width || target.height !== height) { target.width = width; target.height = height; }
      context.clearRect(0, 0, width, height);
      const gap = width / BARS, bar = gap * .82;
      let resting = true;
      for (let i = 0; i < BARS; i++) {
        // Sobe na hora e desce devagar, para o olho acompanhar.
        shown[i] = wanted[i] > shown[i] ? wanted[i] : Math.max(wanted[i], shown[i] - step * 1.6);
        if (shown[i] > .002) resting = false;
        const tall = Math.max(bar * .3, height * .9 * shown[i]);
        const top = (height - tall) / 2;
        const x = gap * (i + .5);
        const color = `hsl(${185 - 275 * i / BARS + now * .02} 94% 55%)`;
        context.fillStyle = effects ? color : accent;
        if (effects && tall > 4) {
          const paint = context.createLinearGradient(0, top, 0, top + tall);
          paint.addColorStop(0, color.replace(")", " / 12%)"));
          paint.addColorStop(.5, color);
          paint.addColorStop(1, color.replace(")", " / 12%)"));
          for (const y of [top - tall * .03, top + tall * 1.03]) {
            context.beginPath();
            context.arc(x, y, bar * .4, 0, Math.PI * 2);
            context.fill();
          }
          context.fillStyle = paint;
        }
        context.fillRect(x - bar / 2, top, bar, tall);
      }
      target.dataset.level = Math.max(...shown).toFixed(3);
      if (moving || !resting) frame = requestAnimationFrame(draw);
    };
    frame = requestAnimationFrame((now) => { last = now; draw(now); });
    return () => cancelAnimationFrame(frame);
  }, [playing, position, effects]);

  return <div className="slt-album">
    <strong>{title}</strong>
    <canvas ref={canvas} role="img" aria-label={t("Espectro de áudio")} />
  </div>;
}

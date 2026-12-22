// Gera as fixtures de legendas do Player em fixtures/player/subtitles com o FFmpeg do sistema.
// Conteúdo sintético (quadro preto, textos próprios); rode de novo para recriar.
import { spawnSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const dir = new URL("../../fixtures/player/subtitles/", import.meta.url).pathname.replace(/^\/(\w:)/, "$1");
mkdirSync(dir, { recursive: true });
const srt = "1\n00:00:00,500 --> 00:00:01,200\nOlá, ação\n\n2\n00:00:01,400 --> 00:00:01,900\nsegunda linha\n";
const ass = "[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:00.60,0:00:01.50,Default,,0,0,0,,{\\b1}duas{\\b0}\\Nlinhas\n";
const ttml = '<?xml version="1.0" encoding="UTF-8"?>\n<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:00.500" end="00:00:01.200">Olá<br/>TTML</p></div></body></tt>\n';
writeFileSync(join(dir, "exemplo.srt"), srt);
writeFileSync(join(dir, "exemplo.ass"), ass);
writeFileSync(join(dir, "exemplo.ttml"), ttml);
writeFileSync(join(dir, "latin1.srt"), Buffer.from(srt, "latin1"));

function ffmpeg(args) {
  const run = spawnSync("ffmpeg", ["-hide_banner", "-v", "error", "-y", ...args], { stdio: "inherit" });
  if (run.status !== 0) throw new Error(`ffmpeg falhou: ${args.join(" ")}`);
}
const video = ["-f", "lavfi", "-i", "color=c=black:s=64x64:d=2:r=10"];
ffmpeg([...video, "-i", join(dir, "exemplo.srt"), "-map", "0:v", "-map", "1:s", "-c:v", "mpeg4", "-c:s", "mov_text",
  "-metadata:s:s:0", "language=por", join(dir, "mov-text.mp4")]);
ffmpeg([...video, "-i", join(dir, "exemplo.srt"), "-i", join(dir, "exemplo.ass"), "-map", "0:v", "-map", "1:s", "-map", "2:s",
  "-c:v", "mpeg4", "-c:s:0", "srt", "-c:s:1", "ass", "-metadata:s:s:0", "language=por", join(dir, "srt-ass.mkv")]);
ffmpeg([...video, "-i", join(dir, "exemplo.srt"), "-map", "0:v", "-map", "1:s", "-c:v", "libvpx", "-b:v", "50k", "-c:s", "webvtt",
  join(dir, "webvtt.webm")]);
console.log("Fixtures de legendas geradas em", dir);

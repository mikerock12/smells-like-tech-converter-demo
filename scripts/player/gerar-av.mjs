import { spawnSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const dir = fileURLToPath(new URL("../../fixtures/player/av/", import.meta.url));
mkdirSync(dir, { recursive: true });
const metadata = fileURLToPath(new URL("../../fixtures/player/av/capitulos.ffmetadata", import.meta.url));
writeFileSync(metadata, ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=2000\ntitle=Início\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=2000\nEND=5000\ntitle=Revisão\n");
const inputs = [
  "-f", "lavfi", "-i",
  "color=c=black:s=320x180:r=30:d=5,drawbox=color=white:t=fill:enable='between(t,1,1.1)+between(t,2,2.1)+between(t,3,3.1)+between(t,4,4.1)'",
  "-f", "lavfi", "-i",
  "aevalsrc=exprs='0.9*sin(2*PI*2000*t)*between(floor(t),1,4)*lt(mod(t,1),0.03)':s=48000:d=5",
  "-f", "ffmetadata", "-i", metadata,
  "-map", "0:v:0", "-map", "1:a:0", "-map_chapters", "2", "-pix_fmt", "yuv420p", "-threads", "1",
];
const encodings = [
  ["flash.mp4", ["-c:v", "libx264", "-preset", "fast", "-g", "30", "-c:a", "aac", "-movflags", "+faststart"]],
  ["flash.webm", ["-c:v", "libvpx", "-deadline", "good", "-g", "30", "-c:a", "libopus"]],
];
function encode(name, flags) {
  const path = fileURLToPath(new URL(`../../fixtures/player/av/${name}`, import.meta.url));
  const result = spawnSync(process.env.FFMPEG ?? "ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...flags, path], { stdio: "inherit" });
  if (result.status !== 0) throw result.error ?? new Error(`Falha na geração de ${name}`);
}

if (!process.argv.includes("--hdr")) for (const [name, encoding] of encodings) {
  encode(name, [...inputs, ...encoding]);
}

// Rampa neutra de 10 bits, codificada em PQ (0–1000 cd/m²) ou HLG.
const hdr = [
  ["hdr-pq.webm", "smpte2084", "pow((0.8359375+18.8515625*pow(0.1*X/W,0.1593017578))/(1+18.6875*pow(0.1*X/W,0.1593017578)),78.84375)"],
  ["hdr-hlg.webm", "arib-std-b67", "if(lte(X/W,1/12),sqrt(3*X/W),0.17883277*log(12*X/W-0.28466892)+0.55991073)"],
];
for (const [name, transfer, ramp] of hdr) {
  encode(name, ["-f", "lavfi", "-i",
    `nullsrc=s=320x180:r=24:d=2,format=yuv420p10le,geq=lum='64+876*(${ramp})':cb=512:cr=512,setparams=range=limited:color_primaries=bt2020:color_trc=${transfer}:colorspace=bt2020nc`,
    "-c:v", "libvpx-vp9", "-profile:v", "2", "-pix_fmt", "yuv420p10le", "-threads", "1", "-crf", "36", "-b:v", "0",
    "-color_primaries", "bt2020", "-colorspace", "bt2020nc", "-color_trc", transfer, "-color_range", "tv"]);
}

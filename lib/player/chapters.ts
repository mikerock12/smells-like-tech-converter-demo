import { playerEngine } from "./native";

const windowSize = 2 * 1024 * 1024;

export async function readChapters(file: File, signal?: AbortSignal) {
  const header = new Uint8Array(await file.slice(0, 12).arrayBuffer());
  const mkv = header[0] === 0x1a && header[1] === 0x45 && header[2] === 0xdf && header[3] === 0xa3;
  if (!mkv && String.fromCharCode(...header.slice(4, 8)) !== "ftyp") return [];
  const engine = await playerEngine();
  async function readSection(start: number) {
    const bytes = new Uint8Array(await file.slice(start, start + windowSize).arrayBuffer());
    signal?.throwIfAborted();
    const input = engine.slt_player_text_new(bytes.length);
    if (!input) return "";
    let output = 0;
    try {
      new Uint8Array(engine.memory.buffer, engine.slt_player_text_bytes(input), bytes.length).set(bytes);
      output = engine.slt_player_av_chapters(input, Number(mkv));
      return output ? new TextDecoder().decode(new Uint8Array(engine.memory.buffer,
        engine.slt_player_text_bytes(output), engine.slt_player_text_length(output))) : "";
    } finally {
      if (output) engine.slt_player_text_drop(output);
      engine.slt_player_text_drop(input);
    }
  }
  const prefix = await readSection(0);
  const text = prefix || (!mkv && file.size > windowSize ? await readSection(file.size - windowSize) : "");
  return text.split("\n").filter(Boolean).map((line) => {
    const sep = line.indexOf("\t");
    return { time: Number(line.slice(0, sep)) / 1e6, title: line.slice(sep + 1) };
  });
}

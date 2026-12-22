import { legacyTransform } from "./native.ts";
import { textTools } from "./text-tools.ts";

const MAX_TEXT = 2 * 1024 * 1024;

function utf32(bytes: Uint8Array, little: boolean) {
  if (bytes.length % 4) throw new Error("UTF-32 incompleto.");
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const chunks: string[] = [];
  let chunk: number[] = [];
  for (let offset = 0; offset < view.byteLength; offset += 4) {
    const point = view.getUint32(offset, little);
    if (point > 0x10ffff || (point >= 0xd800 && point <= 0xdfff)) throw new Error("UTF-32 inválido.");
    chunk.push(point);
    if (chunk.length === 4096) { chunks.push(String.fromCodePoint(...chunk)); chunk = []; }
  }
  return chunks.join("") + String.fromCodePoint(...chunk);
}

/**
 * Abre texto para edição. `legacy` é o ID de uma codificação de um byte escolhida
 * pelo usuário; nesse caso a leitura e o salvamento passam pelo núcleo Rust, que
 * recusa bytes indefinidos e caracteres sem representação.
 */
export async function openText(file: Blob, format: number, legacy = 0) {
  if (file.size > MAX_TEXT) throw new Error("O editor abre até 2 MiB por arquivo.");
  const bytes = new Uint8Array(await file.arrayBuffer());
  const bomLength = legacy ? 0 : [0, 0, 3, 2, 2, 4, 4][format - 0x400] ?? 0;
  const data = bytes.subarray(bomLength);
  const encoding = format === 0x403 ? "utf-16le" : format === 0x404 ? "utf-16be" : "utf-8";
  let original: string;
  let exact = true;
  if (legacy >= 10) {
    const decoded = await textTools.decode(data, legacy);
    if (decoded.text === undefined) throw new Error("Os bytes do arquivo não são válidos nesta codificação.");
    original = decoded.text;
    exact = decoded.exact;
  } else if (legacy) {
    const decoded = await legacyTransform("decode", legacy, data);
    if (!decoded) throw new Error("Os bytes do arquivo não são válidos nesta codificação.");
    original = new TextDecoder("utf-8", { fatal: true }).decode(decoded);
  } else {
    original = format >= 0x405 ? utf32(data, format === 0x405) : new TextDecoder(encoding, { fatal: true, ignoreBOM: true }).decode(data);
  }
  for (let index = 0; index < original.length; ++index) {
    const code = original.charCodeAt(index);
    if (code < 32 && code !== 9 && code !== 10 && code !== 12 && code !== 13) throw new Error("O arquivo contém dados binários.");
  }
  const lines = original.match(/\r\n|\r|\n/g) ?? [];
  const mixed = new Set(lines).size > 1;
  const eol = lines[0] ?? "\n";
  const text = original.replace(/\r\n?/g, "\n");
  return {
    text,
    mixed,
    legacy,
    /** Falso quando a codificação não devolve os mesmos bytes; o editor abre só para leitura. */
    exact,
    async save(edited: string) {
      if (edited === text) return new Blob([bytes], { type: "text/plain" });
      if (mixed) throw new Error("Este arquivo mistura tipos de quebra de linha.");
      const value = edited.replaceAll("\n", eol);
      if (!exact) throw new Error("Esta codificação não preserva os bytes do arquivo. Salve em UTF-8.");
      if (legacy) {
        const encoded = legacy >= 10 ? await textTools.encode(value, legacy) : await legacyTransform("encode", legacy, new TextEncoder().encode(value));
        if (!encoded) throw new Error("Esta codificação não representa todos os caracteres do texto.");
        return new Blob([encoded as Uint8Array<ArrayBuffer>], { type: "text/plain" });
      }
      const bom = bytes.slice(0, bomLength);
      const flags = format >= 0x403;
      let output: Uint8Array<ArrayBuffer>;
      if (flags) {
        const wide = format >= 0x405;
        const width = wide ? 4 : 2;
        const little = format === 0x403 || format === 0x405;
        const buffer = new ArrayBuffer(value.length * width);
        const view = new DataView(buffer);
        let offset = 0;
        if (wide) {
          for (const char of value) { view.setUint32(offset, char.codePointAt(0)!, little); offset += width; }
        } else {
          for (let i = 0; i < value.length; ++i) { view.setUint16(offset, value.charCodeAt(i), little); offset += width; }
        }
        output = new Uint8Array(buffer, 0, offset);
      } else {
        output = new TextEncoder().encode(value);
      }
      return new Blob([bom, output], { type: "text/plain" });
    },
  };
}

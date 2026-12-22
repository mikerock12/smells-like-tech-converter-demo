export type ImageMetadata = {
  format: string;
  width?: number;
  height?: number;
  bitDepth?: number;
  floatHdr?: boolean;
  alpha?: boolean;
  grayscale?: boolean;
  animated?: boolean;
  frameCount?: number;
  durationsMs?: number[];
  loops?: number;
  orientation?: number;
  colorSpace?: string;
  exif?: Record<string, string | number>;
  xmp?: string;
  iptc?: string;
  icc?: string;
  gps?: { latitude: number; longitude: number; altitude?: number };
  embeddedPreview?: boolean;
};

const text = (bytes: Uint8Array) => new TextDecoder().decode(bytes).replace(/\0+$/g, "");
const u32 = (view: DataView, offset: number) => view.getUint32(offset, false);

function boxes(bytes: Uint8Array, start = 0) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const result: { type: string; bytes: Uint8Array }[] = [];
  for (let pos = start; pos + 8 <= bytes.length;) {
    let size = u32(view, pos);
    const type = text(bytes.subarray(pos + 4, pos + 8));
    let from = pos + 8;
    if (size === 1) {
      if (from + 8 > bytes.length || u32(view, from) !== 0) break;
      size = u32(view, from + 4);
      from += 8;
    } else if (size === 0) size = bytes.length - pos;
    const end = pos + size;
    if (end < from || end > bytes.length) break;
    result.push({ type, bytes: bytes.subarray(from, end) });
    pos = end;
  }
  return result;
}

function codestream(bytes: Uint8Array): { bytes: Uint8Array; boxes: ReturnType<typeof boxes> } {
  if (bytes[0] === 255 && bytes[1] === 10) return { bytes, boxes: [] };
  const parts = boxes(bytes);
  for (const part of parts) {
    if (part.type === "jxlc") return { bytes: part.bytes, boxes: parts };
    if (part.type === "jxlp") return { bytes: part.bytes.subarray(4), boxes: parts };
  }
  throw new Error("JPEG XL sem codestream.");
}

function jxl(bytes: Uint8Array): ImageMetadata {
  const { bytes: stream, boxes: container } = codestream(bytes);
  let bit = 16;
  const bits = (count: number) => {
    if (bit + count > stream.length * 8) throw new Error("JPEG XL truncado.");
    let value = 0;
    for (let index = 0; index < count; index++, bit++) value += ((stream[bit >> 3] >> (bit % 8)) & 1) * 2 ** index;
    return value;
  };
  const size = () => {
    const small = bits(1);
    const side = () => small ? (bits(5) + 1) * 8 : 1 + bits([9, 13, 18, 30][bits(2)]);
    const height = side();
    const ratio = bits(3);
    const proportions = [[1, 1], [1, 1], [6, 5], [4, 3], [3, 2], [16, 9], [5, 4], [2, 1]];
    const [n, d] = proportions[ratio];
    return { width: ratio ? Math.floor(height * n / d) : side(), height };
  };
  const dimensions = size();
  const result: ImageMetadata = { format: "JPEG XL", ...dimensions };
  if (bits(1)) return { ...result, bitDepth: 8, alpha: false, grayscale: false, animated: false };
  if (bits(1)) {
    result.orientation = bits(3);
    if (bits(1)) size();
    bits(1);
    result.animated = bits(1) === 1;
  }
  result.floatHdr = bits(1) === 1;
  const kind = bits(2);
  result.bitDepth = kind === 3 ? 1 + bits(6) : [8, 10, 12][kind];
  if (result.floatHdr) {
    result.bitDepth = 32;
    result.colorSpace = "float/HDR";
  }
  for (const box of container) {
    if (box.type === "Exif") Object.assign(result, tiff(box.bytes.subarray(4), "JPEG XL"));
    else if (box.type === "xml ") result.xmp = text(box.bytes).slice(0, 16384);
    else if (box.type === "jbrd" && text(box.bytes).includes("icc")) result.icc = "ICC incorporado";
  }
  return result;
}

function tiff(bytes: Uint8Array, format = "TIFF/DNG"): Partial<ImageMetadata> {
  if (bytes.length < 8) return {};
  const little = bytes[0] === 73 && bytes[1] === 73;
  if (!little && !(bytes[0] === 77 && bytes[1] === 77)) return {};
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const u16 = (offset: number) => view.getUint16(offset, little);
  const u32 = (offset: number) => view.getUint32(offset, little);
  if (u16(2) !== 42) return {};
  const result: Partial<ImageMetadata> = { format };
  const exif: Record<string, string | number> = {};
  const names: Record<number, string> = { 256: "width", 257: "height", 258: "bitsPerSample", 271: "Make", 272: "Model", 274: "orientation", 282: "XResolution", 283: "YResolution", 296: "ResolutionUnit", 305: "Software", 306: "DateTime", 315: "Artist", 50706: "DNGVersion" };
  const readIfd = (offset: number, gps = false, depth = 0) => {
    if (depth > 2 || offset + 2 > bytes.length) return;
    const count = Math.min(u16(offset), 512);
    for (let index = 0; index < count; index++) {
      const entry = offset + 2 + index * 12;
      if (entry + 12 > bytes.length) break;
      const tag = u16(entry), type = u16(entry + 2), items = u32(entry + 4);
      const unit = [0, 1, 1, 2, 4, 4, 8, 1, 1, 2, 4, 4, 4, 8][type] ?? 1;
      const size = unit * items;
      if (!Number.isSafeInteger(size) || size > 16 * 1024 * 1024) continue;
      const data = size <= 4 ? entry + 8 : u32(entry + 8);
      if (data < 0 || data + size > bytes.length) continue;
      if (tag === 34853 && !gps) { readIfd(u32(entry + 8), true, depth + 1); continue; }
      if (gps && [1, 2, 3, 4, 5, 6].includes(tag)) {
        const ref = (position: number) => u16(data + position) / Math.max(1, u16(data + position + 2));
        if (tag === 2 || tag === 4) {
          const values = [ref(0), ref(8), ref(16)];
          result.gps ??= { latitude: 0, longitude: 0 };
          const coordinate = values[0] + values[1] / 60 + values[2] / 3600;
          if (tag === 2) result.gps.latitude = coordinate; else result.gps.longitude = coordinate;
        } else if (tag === 5) result.gps = { ...result.gps ?? { latitude: 0, longitude: 0 }, altitude: ref(0) };
        continue;
      }
      if (gps) continue;
      if (tag === 700) result.xmp = text(bytes.subarray(data, data + size)).slice(0, 16384);
      else if (tag === 33723) result.iptc = text(bytes.subarray(data, data + size)).slice(0, 4096);
      else if (tag === 34675) result.icc = `ICC · ${size} bytes`;
      else if (tag === 254 && (type === 4 ? u32(data) : u16(data)) === 1) result.embeddedPreview = true;
      else if (names[tag]) {
        let value: string | number = "";
        if (type === 2) value = text(bytes.subarray(data, data + size));
        else if (type === 3) value = u16(data);
        else if (type === 4) value = u32(data);
        else if (type === 5) value = u32(data) / Math.max(1, u32(data + 4));
        else if (type === 1 && tag === 50706) value = [...bytes.subarray(data, data + Math.min(4, size))].join(".");
        else if (type === 1 && tag === 258) value = bytes[data];
        if (tag === 274) result.orientation = Number(value);
        else if (tag === 256 || tag === 257) result[tag === 256 ? "width" : "height"] = Number(value);
        else exif[names[tag]] = value;
      }
    }
  };
  readIfd(u32(4));
  if (Object.keys(exif).length) result.exif = exif;
  return result;
}

function isoImage(bytes: Uint8Array, format: string): ImageMetadata {
  const result: ImageMetadata = { format, animated: text(bytes.subarray(8, 12)) === "avis" || boxes(bytes).some((box) => box.type === "moov") };
  const visit = (part: { type: string; bytes: Uint8Array }) => {
    if (part.type === "ispe" && part.bytes.length >= 12) {
      const view = new DataView(part.bytes.buffer, part.bytes.byteOffset, part.bytes.byteLength);
      result.width = u32(view, 4);
      result.height = u32(view, 8);
    } else if (part.type === "pixi" && part.bytes.length >= 4) result.bitDepth = part.bytes[3];
    else if (part.type === "Exif") Object.assign(result, tiff(part.bytes.subarray(4), format));
    else if (part.type === "xml ") result.xmp = text(part.bytes).slice(0, 16384);
    else if (part.type === "colr") result.icc = "Perfil de color informado no contêiner";
  };
  for (const box of boxes(bytes)) { visit(box); for (const nested of boxes(box.bytes)) visit(nested); }
  return result;
}

function pngChunks(bytes: Uint8Array) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const result: { type: string; bytes: Uint8Array }[] = [];
  for (let pos = 8; pos + 12 <= bytes.length;) {
    const size = u32(view, pos);
    const type = text(bytes.subarray(pos + 4, pos + 8));
    const from = pos + 8;
    const end = from + size + 4;
    if (end > bytes.length) break;
    result.push({ type, bytes: bytes.subarray(from, from + size) });
    pos = end;
  }
  return result;
}

function gif(bytes: Uint8Array): ImageMetadata {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const result: ImageMetadata = { format: "GIF", width: view.getUint16(6, true), height: view.getUint16(8, true), frameCount: 0, durationsMs: [], animated: false };
  let offset = 13 + (bytes[10] & 0x80 ? 3 * (1 << ((bytes[10] & 7) + 1)) : 0);
  let delay = 0;
  const subblocks = (position: number) => {
    while (position < bytes.length && bytes[position]) position += 1 + bytes[position];
    return position + 1;
  };
  while (offset < bytes.length) {
    const marker = bytes[offset++];
    if (marker === 0x3b) break;
    if (marker === 0x21) {
      const label = bytes[offset++];
      if (label === 0xf9 && offset + 6 <= bytes.length) delay = view.getUint16(offset + 2, true) * 10;
      if (label === 0xff && text(bytes.subarray(offset, offset + 11)) === "NETSCAPE2.0" && offset + 14 < bytes.length) result.loops = view.getUint16(offset + 14, true);
      offset = subblocks(offset);
    } else if (marker === 0x2c) {
      if (offset + 9 > bytes.length) break;
      result.frameCount = (result.frameCount ?? 0) + 1;
      result.durationsMs!.push(delay);
      delay = 0;
      const packed = bytes[offset + 8];
      offset += 9 + (packed & 0x80 ? 3 * (1 << ((packed & 7) + 1)) : 0) + 1;
      offset = subblocks(offset);
    } else break;
  }
  result.animated = (result.frameCount ?? 0) > 1;
  return result;
}

export function readImageMetadata(bytes: Uint8Array, format: number, name = ""): ImageMetadata {
  if (format === 0x304) return gif(bytes);
  if (format === 0x305) return jxl(bytes);
  if (format === 0x306 || format === 0x307) return isoImage(bytes, format === 0x306 ? "AVIF" : "HEIC/HEIF");
  if (format === 0x308) return tiff(bytes, /\.(dng|cr2|cr3|nef|arw|raf|orf|rw2|pef)$/i.test(name) ? "RAW · prévia embutida" : "TIFF") as ImageMetadata;
  if (format === 0x30c && bytes.length >= 26) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    return { format: "PSD · imagem composta", height: view.getUint32(14, false), width: view.getUint32(18, false), bitDepth: view.getUint16(22, false), embeddedPreview: true };
  }
  if (format === 0x30b) return { format: "SVG · sanitizado" };
  if (format === 0x302 && bytes.length >= 33) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const result: ImageMetadata = { format: "PNG", width: u32(view, 16), height: u32(view, 20), bitDepth: bytes[24], grayscale: [0, 4].includes(bytes[25]), alpha: [4, 6].includes(bytes[25]) };
    for (const box of pngChunks(bytes)) {
      if (box.type === "eXIf") Object.assign(result, tiff(box.bytes, "PNG"));
      else if (box.type === "iCCP") result.icc = "ICC incorporado";
      else if (box.type === "iTXt" && text(box.bytes).includes("XML:com.adobe.xmp")) result.xmp = text(box.bytes).slice(0, 16384);
      else if (box.type === "acTL" && box.bytes.length === 8) {
        const view = new DataView(box.bytes.buffer, box.bytes.byteOffset, 8);
        result.frameCount = u32(view, 0);
        result.loops = u32(view, 4);
        result.animated = result.frameCount > 1;
        result.durationsMs = [];
      } else if (box.type === "fcTL" && box.bytes.length === 26) {
        const numerator = (box.bytes[20] << 8) | box.bytes[21];
        const denominator = ((box.bytes[22] << 8) | box.bytes[23]) || 100;
        (result.durationsMs ??= []).push(Math.round(numerator * 1000 / denominator));
      }
    }
    return result;
  }
  return { format: `0x${format.toString(16)}` };
}

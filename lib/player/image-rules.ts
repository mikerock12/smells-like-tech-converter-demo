import type { ImageMetadata } from "./image-metadata";

export function needsTechnicalBridge(format: number, name: string, metadata: ImageMetadata) {
  return format === 0x30c || /^(?:dng|cr2|cr3|nef|arw|raf|orf|rw2|pef|exr|hdr|dds)$/i.test(name.split(".").at(-1) ?? "") ||
    (format === 0x305 && ((metadata.bitDepth ?? 8) > 8 || metadata.floatHdr || metadata.animated)) || metadata.animated === true;
}

export const IMAGE_TILE_SIZE = 512;
export const IMAGE_TILE_CACHE_LIMIT = 16;
export type ImageTileRequest = { x: number; y: number; width: number; height: number; key: string };

export function planImageTiles(width: number, height: number, centerX: number, centerY: number, radius = 1): ImageTileRequest[] {
  const centerTileX = Math.floor(centerX / IMAGE_TILE_SIZE);
  const centerTileY = Math.floor(centerY / IMAGE_TILE_SIZE);
  const tiles: ImageTileRequest[] = [];
  for (let y = centerTileY - radius; y <= centerTileY + radius; y++) {
    for (let x = centerTileX - radius; x <= centerTileX + radius; x++) {
      if (x < 0 || y < 0 || x * IMAGE_TILE_SIZE >= width || y * IMAGE_TILE_SIZE >= height) continue;
      tiles.push({ x, y, width: Math.min(IMAGE_TILE_SIZE, width - x * IMAGE_TILE_SIZE), height: Math.min(IMAGE_TILE_SIZE, height - y * IMAGE_TILE_SIZE), key: `${x}:${y}` });
    }
  }
  return tiles;
}

/** LRU de 16 tiles RGBA (16 MiB a 512²); gerações antigas fecham o bitmap ao chegar. */
export class ImageTileCache {
  private readonly values = new Map<string, ImageBitmap>();

  async get(source: Blob, request: ImageTileRequest, generation: number, current: () => number) {
    const key = `${source.size}:${request.key}`;
    const cached = this.values.get(key);
    if (cached) {
      this.values.delete(key);
      this.values.set(key, cached);
      return { request, bitmap: cached };
    }
    let bitmap: ImageBitmap;
    try {
      bitmap = await createImageBitmap(source, request.x * IMAGE_TILE_SIZE, request.y * IMAGE_TILE_SIZE,
        request.width, request.height, { resizeWidth: IMAGE_TILE_SIZE, resizeHeight: IMAGE_TILE_SIZE });
    } catch {
      const full = await createImageBitmap(source);
      const canvas = new OffscreenCanvas(IMAGE_TILE_SIZE, IMAGE_TILE_SIZE);
      canvas.getContext("2d")?.drawImage(full, request.x * IMAGE_TILE_SIZE, request.y * IMAGE_TILE_SIZE,
        request.width, request.height, 0, 0, IMAGE_TILE_SIZE, IMAGE_TILE_SIZE);
      full.close();
      bitmap = canvas.transferToImageBitmap();
    }
    if (current() !== generation) { bitmap.close(); throw new DOMException("Troca de imagem", "AbortError"); }
    this.values.set(key, bitmap);
    while (this.values.size > IMAGE_TILE_CACHE_LIMIT) {
      const [key, oldest] = this.values.entries().next().value!;
      this.values.delete(key);
      oldest.close();
    }
    return { request, bitmap };
  }

  close() {
    for (const bitmap of this.values.values()) bitmap.close();
    this.values.clear();
  }
}

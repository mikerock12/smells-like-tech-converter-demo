/**
 * Registro e implementação dos 10 ModuleAdapters da camada Web do SLT Cloud Sync.
 * Cada módulo declara ID estável, schemaVersion, capacidades suportadas no navegador,
 * coleta de dependências, serialização portátil, hidratação e migração não-destrutiva.
 */

import {
  REGISTERED_MODULES,
  canonicalizeJson,
  checkCapabilities,
  generateUuid,
  nowUtcRfc3339,
  sha256Hex,
  utf8Decode,
  utf8Encode,
  type ProjectAssetRef,
  type ProjectManifest,
} from "../../packages/cloud-sync-contracts/index.mjs";

export interface SerializedModuleProject {
  manifest: ProjectManifest;
  stateBytes: Uint8Array;
  assetsBytes: Record<string, Uint8Array>; // sha256 -> bytes
}

export interface ModuleAdapter {
  readonly moduleId: string;
  readonly schemaVersion: number;
  readonly displayName: string;
  readonly supportedCapabilities: readonly string[];
  serialize(params: {
    projectId?: string;
    title: string;
    state: Record<string, unknown>;
    /**
     * `knownSha256` + `size` permitem entrar com uma mídia que já está no armazenamento local sem lê-la
     * de novo (`bytes` vazio): o conteúdo não muda, só a referência.
     */
    assets?: Array<{ role: string; mime: string; bytes: Uint8Array; required?: boolean; originalName?: string; assetId?: string; knownSha256?: string; size?: number }>;
    parents?: string[];
    authorDeviceId: string;
    requiredCapabilities?: string[];
    optionalCapabilities?: string[];
  }): Promise<SerializedModuleProject>;
  hydrate(manifest: ProjectManifest, stateBytes: Uint8Array, assetsBytes: Record<string, Uint8Array>): {
    state: Record<string, unknown>;
    assets: Array<ProjectAssetRef & { bytesData?: Uint8Array }>;
    compatibility: ReturnType<typeof checkCapabilities>;
  };
}

function createStandardAdapter(
  moduleId: keyof typeof REGISTERED_MODULES,
  displayName: string,
  supportedCapabilities: readonly string[],
): ModuleAdapter {
  const reg = REGISTERED_MODULES[moduleId];
  return {
    moduleId,
    schemaVersion: reg.schemaVersion,
    displayName,
    supportedCapabilities,
    async serialize({
      projectId = generateUuid(),
      title,
      state,
      assets = [],
      parents = [],
      authorDeviceId,
      requiredCapabilities = [supportedCapabilities[0]],
      optionalCapabilities = supportedCapabilities.slice(1),
    }) {
      // Remove caminhos absolutos de sistema por segurança
      const cleanState = sanitizePortableState(state);
      const stateBytes = utf8Encode(canonicalizeJson(cleanState));
      const stateSha256 = await sha256Hex(stateBytes);

      const assetRefs: ProjectAssetRef[] = [];
      const assetsBytes: Record<string, Uint8Array> = {};
      for (const a of assets) {
        const known = a.knownSha256 && /^[a-f0-9]{64}$/.test(a.knownSha256) && a.bytes.length === 0 ? a.knownSha256 : null;
        const sha256 = known ?? await sha256Hex(a.bytes);
        if (!known) assetsBytes[sha256] = a.bytes;
        assetRefs.push({
          assetId: a.assetId ?? generateUuid(),
          sha256,
          bytes: known ? (a.size ?? 0) : a.bytes.length,
          mime: a.mime,
          role: a.role,
          required: a.required ?? true,
          ...(a.originalName ? { originalName: a.originalName.replace(/^.*[\\/]/, "") } : {}),
        });
      }

      const manifest: ProjectManifest = {
        format: "slt.project",
        schemaVersion: 1,
        projectId,
        moduleId,
        moduleSchemaVersion: reg.schemaVersion,
        title: title.slice(0, 256),
        createdAt: nowUtcRfc3339(),
        revisionId: generateUuid(),
        parents,
        authorDeviceId,
        stateObject: { sha256: stateSha256, bytes: stateBytes.length },
        assets: assetRefs,
        requiredCapabilities,
        optionalCapabilities,
        extensions: {},
      };

      return { manifest, stateBytes, assetsBytes };
    },
    hydrate(manifest, stateBytes, assetsBytes) {
      const compatibility = checkCapabilities(manifest, supportedCapabilities);
      const state = JSON.parse(utf8Decode(stateBytes)) as Record<string, unknown>;
      const assets = manifest.assets.map((ref) => ({
        ...ref,
        bytesData: assetsBytes[ref.sha256],
      }));
      return { state, assets, compatibility };
    },
  };
}

/**
 * Remove propriedades que pareçam caminhos locais absolutos ou credenciais antes de persistir no manifesto.
 */
function sanitizePortableState(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sanitizePortableState);
  if (value && typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if (/(localPath|absolutePath|filePath|accessToken|refreshToken|licenseKey|password|secret)/i.test(k)) {
        continue;
      }
      out[k] = sanitizePortableState(v);
    }
    return out;
  }
  return value;
}

export const WEB_MODULE_ADAPTERS: Readonly<Record<string, ModuleAdapter>> = Object.freeze({
  "music-studio": createStandardAdapter(
    "music-studio",
    "Estúdio Musical",
    REGISTERED_MODULES["music-studio"].capabilities,
  ),
  "image-editor": createStandardAdapter(
    "image-editor",
    "Estúdio de Imagem",
    REGISTERED_MODULES["image-editor"].capabilities,
  ),
  "video-studio": createStandardAdapter(
    "video-studio",
    "Estúdio de Vídeo",
    REGISTERED_MODULES["video-studio"].capabilities,
  ),
  "stickers": createStandardAdapter(
    "stickers",
    "Figurinhas",
    // Web suporta edição e sincronização de packs/frames/áudios; envio direto ao WhatsApp é capacidade Android-only
    ["stickers.pack.v1", "stickers.animated.v1", "stickers.audio.v1"],
  ),
  "audio-restorer": createStandardAdapter(
    "audio-restorer",
    "Restaurador de Áudio",
    REGISTERED_MODULES["audio-restorer"].capabilities,
  ),
  "transcription": createStandardAdapter(
    "transcription",
    "Transcrição",
    REGISTERED_MODULES["transcription"].capabilities,
  ),
  "narration-tts": createStandardAdapter(
    "narration-tts",
    "Narração / TTS",
    REGISTERED_MODULES["narration-tts"].capabilities,
  ),
  "subtitles": createStandardAdapter(
    "subtitles",
    "Legendas",
    REGISTERED_MODULES["subtitles"].capabilities,
  ),
  "pdf-ocr": createStandardAdapter(
    "pdf-ocr",
    "PDF e OCR",
    REGISTERED_MODULES["pdf-ocr"].capabilities,
  ),
  "converter-recipes": createStandardAdapter(
    "converter-recipes",
    "Receitas do Conversor",
    REGISTERED_MODULES["converter-recipes"].capabilities,
  ),
});

export function getWebModuleAdapter(moduleId: string): ModuleAdapter {
  const adapter = WEB_MODULE_ADAPTERS[moduleId];
  if (!adapter) {
    throw new Error(`Módulo não registrado no SLT Cloud Sync: ${moduleId}`);
  }
  return adapter;
}

/**
 * Descobre projetos locais existentes do Estúdio Musical no OPFS (`musica/<id>/projeto.json`)
 * para o assistente de migração (dry-run e importação não-destrutiva).
 */
export async function discoverExistingOpfsMusicProjects(): Promise<Array<{
  migrationId: string;
  legacyId: string;
  title: string;
  mediaCount: number;
  estimatedBytes: number;
}>> {
  const discovered: Array<{ migrationId: string; legacyId: string; title: string; mediaCount: number; estimatedBytes: number }> = [];
  try {
    if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return discovered;
    const root = await navigator.storage.getDirectory();
    const musicaDir = await root.getDirectoryHandle("musica");
    for await (const [name, handle] of (musicaDir as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
      if (handle.kind !== "directory") continue;
      try {
        const projDir = handle as FileSystemDirectoryHandle;
        const projFile = await (await projDir.getFileHandle("projeto.json")).getFile();
        const parsed = JSON.parse(await projFile.text()) as { id?: string; titulo?: string; title?: string; midias?: unknown[]; media?: unknown[] };
        let estimatedBytes = projFile.size;
        let mediaCount = 0;
        try {
          const midiasDir = await projDir.getDirectoryHandle("midias");
          for await (const [, mHandle] of (midiasDir as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
            if (mHandle.kind === "file") {
              estimatedBytes += (await (mHandle as FileSystemFileHandle).getFile()).size;
              mediaCount++;
            }
          }
        } catch { /* sem mídias */ }
        discovered.push({
          migrationId: `opfs-music:${name}`,
          legacyId: parsed.id ?? name,
          title: parsed.titulo ?? parsed.title ?? name,
          mediaCount,
          estimatedBytes,
        });
      } catch {
        // pasta inválida ignorada
      }
    }
  } catch {
    // OPFS sem pasta musica ainda
  }
  return discovered;
}

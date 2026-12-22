/**
 * Persistência local em OPFS para projetos do Estúdio de Vídeo (`estudio/<id>/`)
 * e do Estúdio de Imagem (`imagem/<documentId>/`), interoperável com Android e Windows
 * via SLT Cloud Sync.
 */

import { atualizarProjeto, arquivosDoProjeto, trocarArquivos } from "../../packages/converter-core/estudio-criacao.mjs";
import { VERSAO_DO_PROJETO, type Projeto } from "../../packages/converter-core/estudio.mjs";
import { conferirDocumento, migrar, type Documento } from "../../packages/converter-core/imagem-documento.mjs";
import { sha256Hex } from "../../packages/cloud-sync-contracts/index.mjs";
import { avisarProjetoSalvo } from "./ao-salvar.ts";

export function isSafeRelPath(relPath: string): boolean {
  if (!relPath || relPath.startsWith("/") || relPath.startsWith("\\") || relPath.includes(":") || relPath.includes("\\")) {
    return false;
  }
  return relPath.split("/").every((seg) => seg.length > 0 && seg !== "." && seg !== ".." && ![...seg].some((ch) => ch.charCodeAt(0) < 32));
}

export function guessMimeFromName(name: string): string {
  const ext = name.split(".").at(-1)?.toLowerCase() ?? "";
  switch (ext) {
    case "wav": return "audio/wav";
    case "mp3": return "audio/mpeg";
    case "m4a":
    case "aac": return "audio/mp4";
    case "ogg":
    case "oga":
    case "opus": return "audio/ogg";
    case "flac": return "audio/flac";
    case "mp4": return "video/mp4";
    case "mov": return "video/quicktime";
    case "mkv": return "video/x-matroska";
    case "webm": return "video/webm";
    case "png": return "image/png";
    case "jpg":
    case "jpeg": return "image/jpeg";
    case "webp": return "image/webp";
    case "gif": return "image/gif";
    case "jxl": return "image/jxl";
    case "json": return "application/json";
    default: return "application/octet-stream";
  }
}

async function writeOpfsFile(dir: FileSystemDirectoryHandle, relPath: string, data: BufferSource): Promise<void> {
  const parts = relPath.split("/").filter(Boolean);
  let cur = dir;
  for (let i = 0; i < parts.length - 1; i++) {
    cur = await cur.getDirectoryHandle(parts[i], { create: true });
  }
  const fh = await cur.getFileHandle(parts[parts.length - 1], { create: true });
  const ws = await fh.createWritable();
  await ws.write(data);
  await ws.close();
}

async function readOpfsFile(dir: FileSystemDirectoryHandle, relPath: string): Promise<File> {
  const parts = relPath.split("/").filter(Boolean);
  let cur = dir;
  for (let i = 0; i < parts.length - 1; i++) {
    cur = await cur.getDirectoryHandle(parts[i]);
  }
  return (await cur.getFileHandle(parts[parts.length - 1])).getFile();
}

export async function saveVideoProjectToOpfs(
  projectId: string,
  projeto: Projeto,
  arquivos: ReadonlyMap<string, File>,
  title?: string,
): Promise<boolean> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return false;
  if (!isSafeRelPath(projectId) || projectId.includes("/")) return false;
  const upgraded = atualizarProjeto(projeto);
  const refs = arquivosDoProjeto(upgraded);
  const hasContent =
    upgraded.clipes.length > 0 ||
    (upgraded.camadas?.length ?? 0) > 0 ||
    upgraded.textos.length > 0 ||
    upgraded.audios.length > 0;
  if (!hasContent) return false;

  const nomes = new Map<string, string>();
  const root = await navigator.storage.getDirectory();
  const estudioDir = await root.getDirectoryHandle("estudio", { create: true });
  const projDir = await estudioDir.getDirectoryHandle(projectId, { create: true });

  // A mídia só é regravada quando a origem mudou: salvar um ajuste não toca nos vídeos, e o
  // SLT Cloud (a cada alteração) envia só o projeto.
  let origemAnterior: Record<string, string> = {};
  try {
    const raw = await (await (await projDir.getFileHandle("midias-origem.json")).getFile()).text();
    const parsed = JSON.parse(raw) as unknown;
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) origemAnterior = parsed as Record<string, string>;
  } catch { /* primeira gravação */ }
  const origem: Record<string, string> = {};
  for (const [i, ref] of refs.entries()) {
    const file = arquivos.get(ref);
    if (!file) return false;
    const ext = file.name.split(".").at(-1)?.toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 10) || "bin";
    const relPath = `midias/${String(i).padStart(3, "0")}.${ext}`;
    nomes.set(ref, relPath);
    const assinatura = `${file.name}:${file.size}:${file.lastModified}`;
    origem[relPath] = assinatura;
    if (origemAnterior[relPath] === assinatura && (await tamanhoNoOpfs(projDir, relPath)) === file.size) continue;
    const bytes = new Uint8Array(await file.arrayBuffer());
    await writeOpfsFile(projDir, relPath, bytes);
  }

  const portable = trocarArquivos({ ...upgraded, versao: VERSAO_DO_PROJETO }, (ref: string) => nomes.get(ref) ?? ref);
  const resolvedTitle = title?.trim() || `Estúdio de Vídeo · ${upgraded.destino} (${upgraded.saida})`;
  const enc = new TextEncoder();
  await writeOpfsFile(projDir, "meta.json", enc.encode(JSON.stringify({ projectId, title: resolvedTitle })));
  await writeOpfsFile(projDir, "projeto.json", enc.encode(JSON.stringify(portable)));
  await writeOpfsFile(projDir, "midias-origem.json", enc.encode(JSON.stringify(origem)));
  avisarProjetoSalvo();
  return true;
}

async function tamanhoNoOpfs(dir: FileSystemDirectoryHandle, relPath: string): Promise<number | null> {
  try {
    return (await readOpfsFile(dir, relPath)).size;
  } catch {
    return null;
  }
}

export async function loadVideoProjectFromOpfs(
  projectId: string,
): Promise<{ projeto: Projeto; arquivos: Map<string, File>; title: string } | null> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return null;
  if (!isSafeRelPath(projectId) || projectId.includes("/")) return null;
  try {
    const root = await navigator.storage.getDirectory();
    const estudioDir = await root.getDirectoryHandle("estudio");
    const projDir = await estudioDir.getDirectoryHandle(projectId);
    const projFile = await readOpfsFile(projDir, "projeto.json");
    const raw = JSON.parse(await projFile.text()) as Projeto;
    const upgraded = atualizarProjeto(raw);
    const arquivos = new Map<string, File>();
    for (const ref of arquivosDoProjeto(upgraded)) {
      if (!isSafeRelPath(ref)) return null;
      const mf = await readOpfsFile(projDir, ref);
      const name = ref.split("/").at(-1) || "midia.bin";
      arquivos.set(ref, new File([await mf.arrayBuffer()], name, { type: guessMimeFromName(name) }));
    }
    let title = `Estúdio de Vídeo · ${upgraded.destino} (${upgraded.saida})`;
    try {
      const meta = JSON.parse(await (await readOpfsFile(projDir, "meta.json")).text()) as { title?: string };
      if (meta.title?.trim()) title = meta.title.trim();
    } catch { /* opcional */ }
    return { projeto: upgraded, arquivos, title };
  } catch {
    return null;
  }
}

export async function saveImageProjectToOpfs(
  doc: Documento,
  fontes: ReadonlyMap<string, Blob>,
): Promise<boolean> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return false;
  if (!doc.documentId || !isSafeRelPath(doc.documentId) || doc.documentId.includes("/")) return false;
  conferirDocumento(doc);
  const root = await navigator.storage.getDirectory();
  const imgRoot = await root.getDirectoryHandle("imagem", { create: true });
  const docDir = await imgRoot.getDirectoryHandle(doc.documentId, { create: true });
  const assetsDir = await docDir.getDirectoryHandle("assets", { create: true });

  const referenced = new Set(doc.layers.map((c) => c.asset).filter((a): a is string => Boolean(a && /^[a-f0-9]{64}$/.test(a))));
  for (const id of referenced) {
    const blob = fontes.get(id);
    if (!blob) return false;
    let exists = false;
    try {
      await assetsDir.getFileHandle(id);
      exists = true;
    } catch { /* ainda não gravado */ }
    if (!exists) {
      const bytes = new Uint8Array(await blob.arrayBuffer());
      const fh = await assetsDir.getFileHandle(id, { create: true });
      const ws = await fh.createWritable();
      await ws.write(bytes);
      await ws.close();
    }
  }
  const enc = new TextEncoder();
  await writeOpfsFile(docDir, "manifest.json", enc.encode(JSON.stringify(doc)));
  avisarProjetoSalvo();
  return true;
}

export async function loadImageProjectFromOpfs(
  documentId: string,
): Promise<{ doc: Documento; fontes: Map<string, Blob> } | null> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return null;
  if (!isSafeRelPath(documentId) || documentId.includes("/")) return null;
  try {
    const root = await navigator.storage.getDirectory();
    const imgRoot = await root.getDirectoryHandle("imagem");
    const docDir = await imgRoot.getDirectoryHandle(documentId);
    const mf = await readOpfsFile(docDir, "manifest.json");
    const doc = migrar(JSON.parse(await mf.text()));
    conferirDocumento(doc);
    const fontes = new Map<string, Blob>();
    for (const layer of doc.layers) {
      if (!layer.asset || fontes.has(layer.asset)) continue;
      const af = await readOpfsFile(docDir, `assets/${layer.asset}`);
      const bytes = new Uint8Array(await af.arrayBuffer());
      if ((await sha256Hex(bytes)) !== layer.asset) throw new Error("Uma imagem do projeto está corrompida.");
      fontes.set(layer.asset, new Blob([bytes]));
    }
    return { doc, fontes };
  } catch {
    return null;
  }
}

export async function listImageProjectsInOpfs(): Promise<Array<{ id: string; title: string }>> {
  const out: Array<{ id: string; title: string }> = [];
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return out;
  try {
    const root = await navigator.storage.getDirectory();
    const imgRoot = await root.getDirectoryHandle("imagem");
    for await (const [name, handle] of (imgRoot as unknown as AsyncIterable<[string, FileSystemHandle]>)) {
      if (handle.kind !== "directory") continue;
      try {
        const mf = await readOpfsFile(handle as FileSystemDirectoryHandle, "manifest.json");
        const parsed = JSON.parse(await mf.text()) as { documentId?: string; title?: string };
        out.push({ id: parsed.documentId || name, title: parsed.title || "Projeto de imagem" });
      } catch { /* ignora pasta inválida */ }
    }
  } catch { /* pasta imagem ainda não existe */ }
  return out;
}

/** Apaga a cópia deste navegador de um projeto do Estúdio de Imagem (OPFS `imagem/<id>/`). */
export async function deleteImageProjectFromOpfs(documentId: string): Promise<void> {
  if (!isSafeRelPath(documentId) || documentId.includes("/")) return;
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) return;
  try {
    const root = await navigator.storage.getDirectory();
    const imgRoot = await root.getDirectoryHandle("imagem");
    await imgRoot.removeEntry(documentId, { recursive: true });
  } catch {
    // já não existe
  }
}

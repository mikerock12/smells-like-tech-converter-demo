/**
 * Protocolo de consistência, merge determinístico, controle de conflitos,
 * cálculo de lixeira (90 dias UTC) e reachability/mark-and-sweep para GC seguro.
 */

import { compareHlc, mergeHlc } from "./canonical.mjs";
import {
  ERROR_CODES,
  LIFECYCLE_STATES,
  TRASH_RETENTION_MS,
  validateSettingRecord,
} from "./schemas.mjs";

/**
 * Avalia um commit de revisão de projeto contra o head atual do coordenador.
 * Regra obrigatória:
 * - Jamais ressuscitar projeto PURGED ou PURGE_PENDING.
 * - Se baseRevision === currentHead -> fast-forward.
 * - Se baseRevision !== currentHead -> preserva ambos os heads como conflito (sem LWW silencioso).
 * - Se merge commit referencia ambos os parents conflitantes -> resolve conflito.
 */
export function evaluateProjectCommit({
  projectState,
  revisionId,
  parents,
  baseRevisionId,
}) {
  if (projectState) {
    if (projectState.lifecycle === LIFECYCLE_STATES.PURGED ||
        projectState.lifecycle === LIFECYCLE_STATES.PURGE_PENDING) {
      return {
        accepted: false,
        code: ERROR_CODES.ENTITY_PURGED,
        conflict: false,
        conflictHeads: [],
      };
    }
    if (projectState.lifecycle === LIFECYCLE_STATES.TRASHED) {
      return {
        accepted: false,
        code: ERROR_CODES.CONFLICT_REVISION,
        conflict: true,
        conflictHeads: projectState.headRevisionId ? [projectState.headRevisionId] : [],
      };
    }
  }

  const currentHead = projectState?.headRevisionId ?? null;
  const existingConflicts = new Set(projectState?.conflictHeads ?? []);

  // Projeto novo
  if (!currentHead) {
    if (baseRevisionId !== null && baseRevisionId !== undefined) {
      return {
        accepted: false,
        code: ERROR_CODES.CONFLICT_REVISION,
        conflict: true,
        conflictHeads: [],
      };
    }
    return {
      accepted: true,
      fastForward: true,
      conflict: false,
      newHead: revisionId,
      conflictHeads: [],
    };
  }

  // Merge explícito cobrindo head atual e todos os conflitos pendentes
  if (Array.isArray(parents) && parents.length >= 2) {
    const parentSet = new Set(parents);
    const coversHead = parentSet.has(currentHead);
    const remainingConflicts = [...existingConflicts].filter((h) => !parentSet.has(h));
    if (coversHead) {
      return {
        accepted: true,
        fastForward: false,
        merged: true,
        conflict: remainingConflicts.length > 0,
        newHead: revisionId,
        conflictHeads: remainingConflicts,
      };
    }
  }

  // Fast-forward limpo
  if (baseRevisionId === currentHead && existingConflicts.size === 0) {
    return {
      accepted: true,
      fastForward: true,
      conflict: false,
      newHead: revisionId,
      conflictHeads: [],
    };
  }

  // Edição concorrente: preservar ambos os heads, nunca sobrescrever silenciosamente
  existingConflicts.add(revisionId);
  return {
    accepted: true,
    fastForward: false,
    conflict: true,
    newHead: currentHead,
    conflictHeads: [...existingConflicts].sort(),
  };
}

/**
 * Normaliza o rótulo de sufixo por plataforma (`android`, `desktop`, `web`).
 */
export function normalizePlatformSuffix(platform) {
  const p = String(platform ?? "").trim().toLowerCase();
  if (p === "android") return "android";
  if (p === "windows" || p === "desktop" || p === "pc") return "desktop";
  if (p === "web" || p === "pwa" || p === "browser") return "web";
  return "copia";
}

/**
 * Define se um módulo aparece na plataforma atual.
 * Figurinhas são exclusivas do Android (WhatsApp no Android); todos os demais
 * projetos sempre aparecem em todos os apps.
 */
export function isModuleVisibleOnPlatform(moduleId, platform) {
  if (moduleId === "stickers") {
    return String(platform ?? "").trim().toLowerCase() === "android";
  }
  return true;
}

/**
 * Gera um título livre de colisão adicionando sufixo da plataforma (`nome-android`,
 * `nome-desktop`, `nome-web` e, se já existir, `-2`, `-3`...). Nunca duplica o sufixo.
 */
export function buildPlatformSuffixTitle(baseTitle, platform, existingTitles = []) {
  const suffix = normalizePlatformSuffix(platform);
  const raw = String(baseTitle ?? "").trim() || "Projeto";
  const taken = new Set(
    [...existingTitles]
      .map((t) => String(t ?? "").trim().toLowerCase())
      .filter(Boolean),
  );

  // Remove sufixo igual repetido no final (ex.: "Wolf-android" ou "Wolf-android-2") para evitar "Wolf-android-android"
  const escaped = suffix.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const stripped = raw.replace(new RegExp(`-${escaped}(?:-\\d+)?$`, "i"), "").trim() || raw;

  const first = `${stripped}-${suffix}`;
  if (!taken.has(first.toLowerCase())) return first;

  let n = 2;
  while (taken.has(`${first}-${n}`.toLowerCase())) {
    n += 1;
  }
  return `${first}-${n}`;
}

/**
 * Separa um título com sufixo de plataforma (`Wolf-android-3`) em base (`Wolf`),
 * plataforma (`android`) e índice (`3`; sem número = 1). Sem sufixo: platform null.
 */
export function splitPlatformSuffixTitle(title) {
  const raw = String(title ?? "").trim();
  const m = /^(.*?)-(android|desktop|web|copia)(?:-(\d+))?$/i.exec(raw);
  if (!m || !m[1].trim()) return { base: raw, platform: null, index: 0 };
  return { base: m[1].trim(), platform: m[2].toLowerCase(), index: m[3] ? Number.parseInt(m[3], 10) : 1 };
}

/**
 * Semente da cópia por plataforma: cada projeto tem no máximo UMA cópia por plataforma
 * (`<id>` + `android` → sempre o mesmo projectId), atualizada a cada nova divergência,
 * em vez de criar `-android-2`, `-android-3`... O projectId é derivado do SHA-256 da semente:
 * `fork-<24 hex>` (ou `sticker-fork_<16 hex>` para figurinhas).
 */
export function forkProjectSeed(projectId, platform) {
  return `slt-fork:v1:${String(projectId ?? "")}:${normalizePlatformSuffix(platform)}`;
}

export function forkProjectIdFromSeedHash(moduleId, seedSha256Hex) {
  const h = String(seedSha256Hex ?? "").toLowerCase();
  return moduleId === "stickers" ? `sticker-fork_${h.slice(0, 16)}` : `fork-${h.slice(0, 24)}`;
}

/**
 * Texto de busca normalizado: sem acentos, minúsculo e com espaços únicos.
 * @param {string} text
 */
export function normalizeSearchText(text) {
  return String(text ?? "")
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
}

/**
 * Pesquisa de projetos: cada palavra digitada precisa aparecer no título (sem diferenciar acentos e
 * maiúsculas). Pesquisa vazia mostra todos.
 * @param {string} title
 * @param {string} query
 */
export function matchesProjectSearch(title, query) {
  const terms = normalizeSearchText(query).split(" ").filter(Boolean);
  if (terms.length === 0) return true;
  const hay = normalizeSearchText(title);
  return terms.every((t) => hay.includes(t));
}

/**
 * Plano de limpeza das cópias repetidas criadas por versões anteriores (1.0.45 / 0.9.38).
 * `items`: projetos ATIVOS `{ projectId, moduleId, title, contentKey }`, onde `contentKey`
 * identifica o conteúdo sem considerar id/título (estado normalizado + mídias).
 *
 * Regras (determinísticas, iguais em Android, Windows e Web):
 * - agrupa por módulo + título-base (sem sufixo de plataforma, sem diferenciar maiúsculas);
 * - ordem: original sem sufixo, depois cópias sem número, depois `-2`, `-3`..., empate por título e id;
 * - a primeira ocorrência de cada conteúdo fica; uma CÓPIA com sufixo cujo conteúdo já apareceu vai
 *   para a Lixeira (90 dias, recuperável). Projetos sem sufixo nunca são tocados.
 */
export function planDuplicateCleanup(items) {
  const groups = new Map();
  for (const it of items ?? []) {
    if (!it || !it.projectId || !it.contentKey) continue;
    const parts = splitPlatformSuffixTitle(it.title);
    const key = `${it.moduleId}\u0000${parts.base.toLowerCase()}`;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push({ ...it, parts });
  }
  const keep = [];
  const trash = [];
  for (const list of groups.values()) {
    list.sort((a, b) => {
      const ra = a.parts.platform ? 1 : 0;
      const rb = b.parts.platform ? 1 : 0;
      if (ra !== rb) return ra - rb;
      if (a.parts.index !== b.parts.index) return a.parts.index - b.parts.index;
      const ta = String(a.title ?? "").toLowerCase();
      const tb = String(b.title ?? "").toLowerCase();
      if (ta !== tb) return ta < tb ? -1 : 1;
      return a.projectId < b.projectId ? -1 : a.projectId > b.projectId ? 1 : 0;
    });
    const seen = new Set();
    for (const it of list) {
      if (it.parts.platform && seen.has(it.contentKey)) {
        trash.push(it.projectId);
      } else {
        seen.add(it.contentKey);
        keep.push(it.projectId);
      }
    }
  }
  keep.sort();
  trash.sort();
  return { keep, trash };
}

/**
 * Regra única do SLT Cloud (desde 0.9.40 / 1.0.47): cada projeto é UM só em todos os aparelhos e a
 * última alteração vale. Compara o instante da edição recebida com o do head (ou da exclusão).
 * Empate favorece a edição recebida (mesmo instante = mesma edição, nada se perde).
 * @returns {"incoming" | "current"}
 */
export function decideLastWriterWins(incomingEditedAtMs, currentEditedAtMs) {
  const a = Number.isFinite(Number(incomingEditedAtMs)) ? Number(incomingEditedAtMs) : 0;
  const b = Number.isFinite(Number(currentEditedAtMs)) ? Number(currentEditedAtMs) : 0;
  return a >= b ? "incoming" : "current";
}

/**
 * Junta as cópias por plataforma (`Wolf-android`, `Wolf-desktop`, `Wolf-web-2`...) ao projeto `Wolf`.
 * `items`: projetos ATIVOS `{ projectId, moduleId, title, editedAtMs, contentKey }`.
 *
 * Regras (iguais em Android, Windows e Web):
 * - agrupa por módulo + título-base (sem sufixo, sem diferenciar maiúsculas); grupos sem cópia ficam;
 * - grupo com mais de um original sem sufixo é ambíguo (projetos diferentes com o mesmo nome): fica;
 * - o projeto que fica é o original; sem original, a cópia editada por último (renomeada para o título-base);
 * - a alteração mais recente do grupo vale: se não for a do projeto que fica e o conteúdo for outro,
 *   vira a nova versão dele (`promote`);
 * - todas as cópias restantes vão para a Lixeira (90 dias, recuperável).
 * Empates de data: original primeiro, depois o menor projectId.
 */
export function planForkMerge(items) {
  const groups = new Map();
  for (const it of items ?? []) {
    if (!it || !it.projectId) continue;
    const parts = splitPlatformSuffixTitle(it.title);
    const key = `${it.moduleId}\u0000${parts.base.toLowerCase()}`;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push({ ...it, parts, edited: Number(it.editedAtMs) || 0 });
  }
  const promote = [];
  const trash = [];
  const keys = [...groups.keys()].sort();
  for (const key of keys) {
    const list = groups.get(key);
    const copies = list.filter((x) => x.parts.platform);
    const originals = list.filter((x) => !x.parts.platform);
    if (copies.length === 0 || originals.length > 1) continue;
    const byRecency = [...list].sort((a, b) => {
      if (a.edited !== b.edited) return b.edited - a.edited;
      const ra = a.parts.platform ? 1 : 0;
      const rb = b.parts.platform ? 1 : 0;
      if (ra !== rb) return ra - rb;
      return a.projectId < b.projectId ? -1 : a.projectId > b.projectId ? 1 : 0;
    });
    const canonical = originals[0] ?? byRecency[0];
    const newest = byRecency[0];
    const baseTitle = canonical.parts.platform ? canonical.parts.base : String(canonical.title ?? "").trim();
    const retitle = Boolean(canonical.parts.platform);
    const contentDiffers = newest.projectId !== canonical.projectId &&
      (!newest.contentKey || !canonical.contentKey || newest.contentKey !== canonical.contentKey);
    if (contentDiffers || retitle) {
      promote.push({
        fromProjectId: contentDiffers ? newest.projectId : canonical.projectId,
        intoProjectId: canonical.projectId,
        title: baseTitle,
      });
    }
    for (const it of list) {
      if (it.projectId !== canonical.projectId) trash.push(it.projectId);
    }
  }
  trash.sort();
  return { promote, trash };
}

/**
 * Merge comutativo e associativo de configurações por chave/escopo usando HLC + tombstones.
 */
export function mergeSettings(localRecords, remoteRecords, { nowMs = Date.now(), deviceId = "coordinator" } = {}) {
  const byKey = new Map();
  let maxHlc = null;

  const insert = (rec, source) => {
    const check = validateSettingRecord(rec);
    if (!check.valid) return;
    const compositeKey = `${rec.scope}:${rec.moduleId ?? ""}:${rec.projectId ?? ""}:${rec.key}`;
    maxHlc = maxHlc ? mergeHlc(maxHlc, rec.hlc, nowMs, deviceId) : rec.hlc;
    const existing = byKey.get(compositeKey);
    if (!existing) {
      byKey.set(compositeKey, { record: rec, source, conflict: false });
      return;
    }
    const cmp = compareHlc(rec.hlc, existing.record.hlc);
    if (cmp > 0) {
      byKey.set(compositeKey, { record: rec, source, conflict: false });
    } else if (cmp === 0 && JSON.stringify(rec.value) !== JSON.stringify(existing.record.value)) {
      // Desempate estável por JSON canônico se HLC idêntico (não deveria ocorrer com deviceId único)
      const winner = rec.tombstone ? rec : existing.record;
      byKey.set(compositeKey, { record: winner, source, conflict: true });
    }
  };

  for (const r of localRecords ?? []) insert(r, "local");
  for (const r of remoteRecords ?? []) insert(r, "remote");

  const merged = [];
  const conflicts = [];
  for (const entry of byKey.values()) {
    merged.push(entry.record);
    if (entry.conflict) conflicts.push(entry.record.key);
  }
  merged.sort((a, b) => a.key.localeCompare(b.key));
  return { merged, conflicts, hlc: maxHlc };
}

/**
 * Calcula `purgeAfter` a partir do instante autoritativo do servidor UTC.
 * Retenção fixa de 90 dias (90 * 24h).
 */
export function computeTrashPurgeAfter(deletedAtServerMs) {
  if (!Number.isFinite(deletedAtServerMs) || deletedAtServerMs <= 0) {
    throw new TypeError("deletedAtServerMs deve ser um timestamp UTC válido.");
  }
  return deletedAtServerMs + TRASH_RETENTION_MS;
}

/**
 * Verifica se um item na lixeira já venceu no relógio autoritativo do servidor.
 * Em 89d 23h59m59.999s -> false; exatamente em 90d 00h00m00.000s (>=) -> true.
 */
export function isTrashExpired(purgeAfterMs, serverNowMs) {
  return serverNowMs >= purgeAfterMs;
}

export function canRestoreTrashItem(entry, serverNowMs) {
  if (!entry) return false;
  if (entry.lifecycle !== LIFECYCLE_STATES.TRASHED) return false;
  return !isTrashExpired(entry.purgeAfterMs, serverNowMs);
}

/**
 * Calcula alcançabilidade (mark-and-sweep) de todos os blobs e objetos técnicos de uma conta.
 * Nenhum blob referenciado por:
 * - heads ativos ou branches conflitantes
 * - revisões retidas no histórico (30d ou fixadas por pin)
 * - itens TRASHED (ainda não purgados)
 * - reservas de upload ativas (não expiradas)
 * - pins de exportação ativos (não expirados)
 * pode ser marcado para coleta física.
 */
export function computeReachableBlobs({
  projects = [],
  revisionsById = new Map(),
  pinnedRevisionIds = new Set(),
  activeReservations = [],
  activeExportPins = [],
  allBlobs = [],
  serverNowMs = Date.now(),
  versionRetentionMs = 30 * 24 * 60 * 60 * 1000,
}) {
  const reachableHashes = new Set();
  const reachableRevisionIds = new Set();
  const refCounts = new Map();

  const markBlob = (sha256) => {
    if (!sha256) return;
    reachableHashes.add(sha256);
    refCounts.set(sha256, (refCounts.get(sha256) ?? 0) + 1);
  };

  const markRevision = (revId) => {
    if (!revId || reachableRevisionIds.has(revId)) return;
    const rev = revisionsById instanceof Map ? revisionsById.get(revId) : revisionsById[revId];
    if (!rev) return;
    reachableRevisionIds.add(revId);
    if (rev.stateObject?.sha256) markBlob(rev.stateObject.sha256);
    for (const asset of rev.assets ?? []) {
      markBlob(asset.sha256);
      for (const ch of asset.chunks ?? []) {
        markBlob(ch.sha256);
      }
    }
  };

  // 1. Projetos ativos e itens na lixeira (ainda não PURGE_PENDING/PURGED)
  for (const project of projects) {
    if (project.lifecycle === LIFECYCLE_STATES.PURGED ||
        project.lifecycle === LIFECYCLE_STATES.PURGE_PENDING) {
      continue;
    }
    if (project.headRevisionId) markRevision(project.headRevisionId);
    for (const cHead of project.conflictHeads ?? []) markRevision(cHead);

    // Revisões retidas (fixadas ou dentro da janela de histórico)
    for (const revId of project.revisionIds ?? []) {
      const rev = revisionsById instanceof Map ? revisionsById.get(revId) : revisionsById[revId];
      if (!rev) continue;
      const revTime = Date.parse(rev.createdAt);
      const withinHistory = Number.isFinite(revTime) && (serverNowMs - revTime) < versionRetentionMs;
      if (pinnedRevisionIds.has(revId) || withinHistory) {
        markRevision(revId);
      }
    }
  }

  // 2. Reservas de upload ainda ativas
  for (const res of activeReservations) {
    if (res.status !== "expired" && res.expiresAtMs > serverNowMs) {
      markBlob(res.sha256);
    }
  }

  // 3. Pins de exportação ativos (impede GC durante export de backup consistente)
  for (const pin of activeExportPins) {
    if (pin.expiresAtMs > serverNowMs) {
      for (const revId of pin.revisionIds ?? []) markRevision(revId);
      for (const hash of pin.blobHashes ?? []) markBlob(hash);
    }
  }

  // 4. Candidatos a exclusão física (unreachable e não marcados com proteção)
  const gcCandidates = [];
  for (const blob of allBlobs) {
    if (!reachableHashes.has(blob.sha256)) {
      gcCandidates.push(blob);
    }
  }

  return {
    reachableHashes,
    reachableRevisionIds,
    refCounts,
    gcCandidates,
  };
}

/**
 * Calcula bytes únicos liberáveis ao esvaziar ou purgar um subconjunto de itens da lixeira,
 * sem contar duas vezes blobs compartilhados com projetos ativos ou outros itens da lixeira.
 */
export function computeReclaimableBytes({
  targetProjectIds,
  projects,
  revisionsById,
  blobSizesByHash,
}) {
  const targetSet = new Set(targetProjectIds);
  const keepHashes = new Set();
  const targetHashes = new Set();

  const collect = (project, set) => {
    const ids = new Set([
      ...(project.headRevisionId ? [project.headRevisionId] : []),
      ...(project.conflictHeads ?? []),
      ...(project.revisionIds ?? []),
    ]);
    for (const revId of ids) {
      const rev = revisionsById instanceof Map ? revisionsById.get(revId) : revisionsById[revId];
      if (!rev) continue;
      if (rev.stateObject?.sha256) set.add(rev.stateObject.sha256);
      for (const a of rev.assets ?? []) {
        set.add(a.sha256);
        for (const ch of a.chunks ?? []) set.add(ch.sha256);
      }
    }
  };

  for (const p of projects) {
    if (p.lifecycle === LIFECYCLE_STATES.PURGED) continue;
    if (targetSet.has(p.projectId)) collect(p, targetHashes);
    else collect(p, keepHashes);
  }

  let reclaimable = 0;
  for (const hash of targetHashes) {
    if (!keepHashes.has(hash)) {
      const sz = blobSizesByHash instanceof Map ? blobSizesByHash.get(hash) : blobSizesByHash[hash];
      reclaimable += sz ?? 0;
    }
  }
  return reclaimable;
}

import { limite as limiteDoPlano } from "@/packages/converter-core/precos.mjs";
import type { Contador } from "@/packages/converter-core/catalogo.mjs";

/**
 * Contadores diários do plano grátis (camada 1 da auditoria QUO-01).
 *
 * O processamento é local e o grátis funciona offline, então a cota mora no aparelho. O
 * que mudou em 28/11/2026, sem quebrar o offline:
 *
 * - o contador fica no localStorage **e** no IndexedDB, e vale o maior dos dois: limpar só
 *   um deles não zera nada;
 * - cada valor leva uma conferência com o sal deste navegador, para a edição manual do
 *   localStorage não passar despercebida (não é segurança de verdade: é atrito);
 * - o dia é o de Brasília e nunca volta: o maior instante já visto vale como "agora",
 *   então atrasar o relógio não devolve a cota;
 * - cada uso também vai, sem bloquear nada, para /api/cota/orcamento (camada 2 em modo de
 *   observação), que conta por aparelho e rede no servidor.
 */

const PREFIXO = "slt.uso.";
const ULTIMO_INSTANTE = "slt.uso.ultimo-instante";
const SAL = "slt.uso.sal";
const DISPOSITIVO = "slt.uso.dispositivo";
const DOIS_DIAS = 172_800_000;
let ultimaConsulta = -Infinity;
let horaDoServidor: { instante: number; inicio: number } | undefined;

export function agoraQueNaoVolta(): number {
  const agora = horaDoServidor
    ? horaDoServidor.instante + performance.now() - horaDoServidor.inicio
    : Date.now();
  try {
    const visto = Number(localStorage.getItem(ULTIMO_INSTANTE) ?? 0) || 0;
    if (!horaDoServidor && visto > agora + DOIS_DIAS && typeof window !== "undefined" && performance.now() - ultimaConsulta > 60_000) {
      ultimaConsulta = performance.now();
      void fetch("/api/cota/orcamento", { cache: "no-store" }).then(lerHoraDoServidor).catch(() => undefined);
    }
    const confiavel = horaDoServidor && visto > agora + DOIS_DIAS ? agora : Math.max(agora, visto);
    if (confiavel !== visto) localStorage.setItem(ULTIMO_INSTANTE, String(confiavel));
    return confiavel;
  } catch {
    return agora;
  }
}

/** "2026-11-28", no fuso de Brasília. */
export function diaDeBrasilia(instante = agoraQueNaoVolta()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "America/Sao_Paulo", year: "numeric", month: "2-digit", day: "2-digit" }).format(instante);
}

function chaveDeHoje(contador: Contador): string {
  return `${PREFIXO}${contador}.${diaDeBrasilia()}`;
}

function sal(): string {
  try {
    let valor = localStorage.getItem(SAL);
    if (!valor) {
      valor = Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => b.toString(16).padStart(2, "0")).join("");
      localStorage.setItem(SAL, valor);
    }
    return valor;
  } catch {
    return "sem-armazenamento";
  }
}

/** FNV-1a de 32 bits sobre chave, valor e sal. */
function conferencia(chave: string, valor: number): string {
  let h = 0x811c9dc5;
  for (const c of `${chave}|${valor}|${sal()}`) {
    h ^= c.charCodeAt(0);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h.toString(36);
}

/** Valor guardado no IndexedDB, espelhado na memória ao abrir a página. */
const espelho = new Map<string, number>();
let banco: Promise<IDBDatabase | null> | null = null;

export function abrirBanco(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === "undefined") return Promise.resolve(null);
  banco ??= new Promise((resolve) => {
    try {
      const pedido = indexedDB.open("slt-cotas", 1);
      pedido.onupgradeneeded = () => pedido.result.createObjectStore("uso");
      pedido.onsuccess = () => {
        const db = pedido.result;
        const leitura = db.transaction("uso").objectStore("uso").openCursor();
        leitura.onsuccess = () => {
          const cursor = leitura.result;
          if (!cursor) return resolve(db);
          if (typeof cursor.value === "number") {
            const chave = String(cursor.key);
            espelho.set(chave, Math.max(espelho.get(chave) ?? 0, cursor.value));
          }
          cursor.continue();
        };
        leitura.onerror = () => resolve(db);
      };
      pedido.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
  return banco;
}
if (typeof window !== "undefined") void abrirBanco();

export function lerLocal(chave: string): number {
  try {
    const bruto = localStorage.getItem(chave);
    if (!bruto) return 0;
    const [numero, marca] = bruto.split(":");
    const valor = Number(numero) || 0;
    // Valor mexido à mão (sem a conferência certa) não vale menos que o espelho; e um
    // valor antigo sem marca, de antes desta versão, continua contando.
    if (marca !== undefined && marca !== conferencia(chave, valor) && espelho.has(chave)) {
      const recuperado = espelho.get(chave)!;
      gravar(chave, recuperado);
      return recuperado;
    }
    if (marca !== undefined && marca !== conferencia(chave, valor)) return Math.max(valor, espelho.get(chave) ?? 0, 1_000_000);
    return valor;
  } catch {
    return 0;
  }
}

export function usoDeHoje(contador: Contador): number {
  const chave = chaveDeHoje(contador);
  return Math.max(lerLocal(chave), espelho.get(chave) ?? 0);
}

export function gravar(chave: string, valor: number): void {
  try {
    localStorage.setItem(chave, `${valor}:${conferencia(chave, valor)}`);
  } catch {
    // Sem localStorage: fica o IndexedDB.
  }
  espelho.set(chave, valor);
  void abrirBanco().then((db) => {
    try {
      db?.transaction("uso", "readwrite").objectStore("uso").put(valor, chave);
    } catch {
      // Sem IndexedDB: fica o localStorage.
    }
  });
}

function dispositivo(): string {
  try {
    let id = localStorage.getItem(DISPOSITIVO);
    if (!id) {
      id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, "0")).join("");
      localStorage.setItem(DISPOSITIVO, id);
    }
    return id;
  } catch {
    return "";
  }
}

/** Camada 2 em observação (M1): o servidor conta, sem bloquear nada. Falha de rede é silêncio. */
export function observarNoServidor(contador: Contador | "musica", quantidade: number): void {
  if (typeof fetch === "undefined" || typeof window === "undefined") return;
  void fetch("/api/cota/orcamento", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ recurso: contador, quantidade, dispositivo: dispositivo() }),
    keepalive: true,
  }).then(lerHoraDoServidor).catch(() => undefined);
}

function lerHoraDoServidor(resposta: Response): void {
  if (!resposta.ok) return;
  const instante = Date.parse(resposta.headers.get("Date") ?? "");
  if (Number.isFinite(instante)) horaDoServidor = { instante, inicio: performance.now() };
}

export function registrarUso(contador: Contador, quantidade = 1): void {
  if (!(quantidade > 0)) return;
  const chave = chaveDeHoje(contador);
  gravar(chave, usoDeHoje(contador) + quantidade);
  observarNoServidor(contador, quantidade);
  try {
    // Contadores de dias passados não servem para nada.
    for (let indice = localStorage.length - 1; indice >= 0; indice -= 1) {
      const outra = localStorage.key(indice);
      if (outra?.startsWith(`${PREFIXO}${contador}.`) && outra !== chave) localStorage.removeItem(outra);
    }
  } catch {
    // Sem armazenamento, sem limpeza.
  }
}

/**
 * Quanto ainda cabe hoje num contador diário, ou null quando não há limite.
 */
export function restanteHoje(plano: "gratis" | "pro", contador: Contador): number | null {
  const teto = limiteDoPlano(plano, contador);
  if (teto === null) return null;
  return Math.max(0, teto - usoDeHoje(contador));
}

/**
 * A porta única da cota (QUO-01, camada 1): confere e soma de uma vez. "limite" quando não
 * cabe; o grátis nunca é bloqueado por falta de rede.
 */
export function consumirCota(plano: "gratis" | "pro", contador: Contador, quantidade: number): "ok" | "limite" {
  const restante = restanteHoje(plano, contador);
  if (restante !== null && quantidade > restante) return "limite";
  if (plano !== "pro") registrarUso(contador, quantidade);
  return "ok";
}

export function chavesDeUso(prefixo: string): string[] {
  const chaves = new Set([...espelho.keys()].filter((chave) => chave.startsWith(prefixo)));
  try {
    for (let i = 0; i < localStorage.length; i += 1) {
      const chave = localStorage.key(i);
      if (chave?.startsWith(prefixo) && lerLocal(chave) > 0) chaves.add(chave);
    }
  } catch {
    // O espelho do IndexedDB já está disponível.
  }
  return [...chaves];
}

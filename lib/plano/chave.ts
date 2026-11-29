import { agoraQueNaoVolta } from "./contadores";
import { CHAVE_PUBLICA_DAS_LICENCAS } from "@/packages/licenca/chave-publica.mjs";
import {
  PREFIXO_DA_REVOGACAO,
  PREFIXO_DA_ATIVACAO,
  importarPublica,
  listaDeRevogacaoValida,
  verificarDocumento,
  verificarLicenca,
  type CargaDaLicenca,
} from "@/packages/licenca/index.mjs";
import { planoDoSite } from "@/packages/converter-core/precos.mjs";

/**
 * A chave de acesso guardada neste navegador.
 *
 * Fica no localStorage, e só nele: o site não tem conta, sessão nem cookie. A chave se
 * prova sozinha pela assinatura, conferida com a chave pública embutida no site. A
 * variável NEXT_PUBLIC_LICENCA_CHAVE_PUBLICA, quando definida no build, substitui a
 * embutida — é o caminho para trocar de par sem mexer no código.
 */

const ARMAZENAMENTO = "slt.chave";

export const CHAVE_PUBLICA = process.env.NEXT_PUBLIC_LICENCA_CHAVE_PUBLICA || CHAVE_PUBLICA_DAS_LICENCAS;

export type EstadoDaChave =
  | { situacao: "sem-chave" }
  | { situacao: "invalida"; motivo: "formato" | "assinatura" | "sem-chave-publica" | "revogada" | "limite-aparelhos" | "ativacao-online" }
  | { situacao: "valida"; carga: CargaDaLicenca; plano: "gratis" | "pro"; vencida: boolean };

export function podeInstalarAmpliador(estado: EstadoDaChave): boolean {
  return estado.situacao === "valida" && estado.plano === "pro" && !estado.vencida && estado.carga.plano !== "gratis";
}

let publica: Promise<CryptoKey | null> | null = null;

function chavePublica(): Promise<CryptoKey | null> {
  publica ??= CHAVE_PUBLICA ? importarPublica(CHAVE_PUBLICA).catch(() => null) : Promise.resolve(null);
  return publica;
}

export function lerChaveGuardada(): string | null {
  try {
    return localStorage.getItem(ARMAZENAMENTO);
  } catch {
    return null;
  }
}

export function guardarChave(chave: string | null): void {
  try {
    if (chave) localStorage.setItem(ARMAZENAMENTO, chave.trim());
    else {
      localStorage.removeItem(ARMAZENAMENTO);
      localStorage.removeItem(COMPROVANTE);
    }
  } catch {
    // Navegação privada ou armazenamento bloqueado: a chave vale só nesta visita.
  }
}

/** Confere uma chave qualquer, sem guardar. */
export async function avaliarChave(chave: string | null): Promise<EstadoDaChave> {
  if (!chave || !chave.trim()) return { situacao: "sem-chave" };

  const verificadora = await chavePublica();
  if (!verificadora) return { situacao: "invalida", motivo: "sem-chave-publica" };

  const resultado = await verificarLicenca(chave, verificadora);
  if (!resultado.ok) return { situacao: "invalida", motivo: resultado.motivo };
  if ((await idsRevogados(verificadora)).has(resultado.carga.id)) return { situacao: "invalida", motivo: "revogada" };

  const plano = planoDoSite(resultado.carga);
  const vencida = resultado.carga.expira !== null && Date.parse(resultado.carga.expira) <= agoraQueNaoVolta();
  return { situacao: "valida", carga: resultado.carga, plano: vencida ? "gratis" : plano, vencida };
}

const REVOGADAS = "slt.revogadas";
const UM_DIA = 24 * 60 * 60 * 1000;

/**
 * As chaves revogadas por estorno ou contestação (auditoria PAY-01). A lista vem assinada
 * do servidor e fica guardada aqui; com rede, é renovada uma vez por dia. Sem rede, vale
 * a última lista baixada: a chave continua funcionando offline, como prometido, e uma
 * revogação só pesa na próxima vez que o navegador conseguir baixar a lista.
 */
async function idsRevogados(verificadora: CryptoKey): Promise<Set<string>> {
  if (typeof window === "undefined") return new Set();
  let guardada: { texto: string; baixadaEm: number } | null = null;
  try {
    guardada = JSON.parse(localStorage.getItem(REVOGADAS) ?? "null");
  } catch {
    guardada = null;
  }
  if (!guardada || Date.now() - guardada.baixadaEm > UM_DIA) {
    try {
      const resposta = await fetch("/api/licenca/revogadas", { cache: "no-store", signal: AbortSignal.timeout(4000) });
      if (resposta.ok) {
        guardada = { texto: await resposta.text(), baixadaEm: Date.now() };
        try { localStorage.setItem(REVOGADAS, JSON.stringify(guardada)); } catch { /* sem armazenamento */ }
      }
    } catch {
      // Offline: segue com a lista guardada.
    }
  }
  if (!guardada) return new Set();
  const carga = await verificarDocumento(PREFIXO_DA_REVOGACAO, guardada.texto, verificadora);
  return listaDeRevogacaoValida(carga) ? new Set(carga.ids) : new Set();
}

const APARELHO = "slt.licenca.aparelho";
const COMPROVANTE = "slt.licenca.ativacao";
const FOLGA = 7 * UM_DIA;

export async function ativarNesteNavegador(chave: string | null): Promise<EstadoDaChave> {
  const estado = await avaliarChave(chave);
  if (!chave || estado.situacao !== "valida" || estado.plano !== "pro" || estado.vencida) return estado;

  const idDaLicenca = estado.carga.id;
  const verificador = await chavePublica();
  if (!verificador) return estado;
  let dispositivo = crypto.randomUUID().replaceAll("-", "");
  let comprovante: string | null = null;
  try {
    dispositivo = localStorage.getItem(APARELHO) ?? dispositivo;
    localStorage.setItem(APARELHO, dispositivo);
    comprovante = localStorage.getItem(COMPROVANTE);
  } catch {
    // A ativação pode valer nesta visita sem armazenamento persistente.
  }

  async function instanteDaAtivacao(token: string | null): Promise<number> {
    if (!token) return 0;
    const carga = await verificarDocumento(PREFIXO_DA_ATIVACAO, token, verificador!) as Record<string, unknown> | null;
    return carga?.v === 1 && carga.id === idDaLicenca && carga.dispositivo === dispositivo && typeof carga.emitida === "string"
      ? Date.parse(carga.emitida) : 0;
  }

  const agora = agoraQueNaoVolta();
  const emitida = await instanteDaAtivacao(comprovante);
  if (emitida && agora < emitida + UM_DIA) return estado;
  try {
    const resposta = await fetch("/api/licenca/ativar", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ chave, dispositivo, plataforma: "site" }),
      signal: AbortSignal.timeout(4000),
    });
    if (resposta.status === 409) return { situacao: "invalida", motivo: "limite-aparelhos" };
    if (resposta.status === 403) return { situacao: "invalida", motivo: "revogada" };
    if (resposta.ok) {
      const { ativacao } = await resposta.json() as { ativacao?: string };
      if (ativacao && await instanteDaAtivacao(ativacao)) {
        try { localStorage.setItem(COMPROVANTE, ativacao); } catch { /* sem armazenamento */ }
        return estado;
      }
    }
  } catch {
    // Sem resposta, vale a última ativação assinada dentro da folga.
  }
  return emitida && agora < emitida + FOLGA ? estado : { situacao: "invalida", motivo: "ativacao-online" };
}

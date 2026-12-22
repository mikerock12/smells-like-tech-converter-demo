/**
 * Cliente da ponte local do plugin para o SLT Player (§14 / P12.3).
 *
 * Consome as capacidades do Player anunciadas em `/v1/ola` e permite
 * abrir arquivos autorizados pelo usuário (ficha opaca), consultar status
 * e acionar handoff sem nunca trafegar caminhos arbitrários ou executar shell.
 */

import {
  CABECALHO,
  CABECALHO_DE_PAREAMENTO,
  ENDERECO_DO_PLUGIN,
  PROTOCOLO_ESPERADO,
  TEMPO_DE_BUSCA_MS,
  type Apresentacao,
  type Trabalho,
} from "../plugin/protocolo.ts";

export interface PlayerBridgeCapabilities {
  disponivel: boolean;
  versaoContrato: number;
  comandos: string[];
  formatos: string[];
  tamanhoMaximoBytes: number;
}

export type PlayerBridgeStatus =
  | { estado: "ausente"; motivo: string }
  | { estado: "desatualizado"; protocoloRecebido: number; motivo: string }
  | { estado: "recusado"; codigo?: string; motivo: string }
  | { estado: "pronto"; apresentacao: Apresentacao; capacidades: PlayerBridgeCapabilities };

export interface PlayerBridgeOptions {
  baseUrl?: string;
  fetchImpl?: typeof fetch;
  getSessionToken?: () => string | null;
  timeoutMs?: number;
}

export interface AuthorizedBridgeAsset {
  escolha: string;
  nome: string;
  bytes: number;
}

function defaultSessionToken(): string | null {
  try {
    return typeof localStorage !== "undefined" ? localStorage.getItem("slt.plugin.sessao") : null;
  } catch {
    return null;
  }
}

export class PlayerBridgeClient {
  private readonly baseUrl: string;
  private readonly fetchImpl: typeof fetch;
  private readonly getToken: () => string | null;
  private readonly timeoutMs: number;

  constructor(options: PlayerBridgeOptions = {}) {
    this.baseUrl = (options.baseUrl ?? ENDERECO_DO_PLUGIN).replace(/\/$/, "");
    this.fetchImpl = options.fetchImpl ?? ((input, init) => fetch(input, init));
    this.getToken = options.getSessionToken ?? defaultSessionToken;
    this.timeoutMs = options.timeoutMs ?? TEMPO_DE_BUSCA_MS;
  }

  private buildHeaders(extra?: Record<string, string>): Record<string, string> {
    const headers: Record<string, string> = {
      [CABECALHO]: "1",
      ...extra,
    };
    const token = this.getToken();
    if (token) headers[CABECALHO_DE_PAREAMENTO] = token;
    return headers;
  }

  private async request(path: string, init: RequestInit, timeout = this.timeoutMs): Promise<Response> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeout);
    try {
      return await this.fetchImpl(`${this.baseUrl}${path}`, {
        ...init,
        headers: this.buildHeaders(init.headers as Record<string, string> | undefined),
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timer);
    }
  }

  /** Consulta o status da ponte e verifica se ela anuncia as capacidades do SLT Player. */
  async consultarStatus(): Promise<PlayerBridgeStatus> {
    try {
      const response = await this.request("/v1/ola", { method: "GET" });
      if (response.status === 401 || response.status === 403) {
        const body = await response.json().catch(() => ({})) as { codigo?: string; mensagem?: string };
        return {
          estado: "recusado",
          codigo: body.codigo,
          motivo: body.mensagem ?? "A ponte recusou esta sessão ou exige pareamento.",
        };
      }
      if (!response.ok) {
        return { estado: "ausente", motivo: `A ponte respondeu com status HTTP ${response.status}.` };
      }

      const data = await response.json() as Apresentacao & {
        pareamentoNecessario?: boolean;
        player?: PlayerBridgeCapabilities;
      };
      if (data.papel !== "plugin") {
        return { estado: "ausente", motivo: "O serviço nesta porta não é o plugin do Converter." };
      }
      if (data.protocolo !== PROTOCOLO_ESPERADO) {
        return {
          estado: "desatualizado",
          protocoloRecebido: data.protocolo,
          motivo: `Protocolo ${data.protocolo} incompatível com o esperado (${PROTOCOLO_ESPERADO}).`,
        };
      }
      if (data.pareamentoNecessario) {
        return {
          estado: "recusado",
          codigo: "pareamento_necessario",
          motivo: "Vincule este navegador com o código de pareamento do plugin.",
        };
      }
      if (!data.player || !data.player.disponivel) {
        return {
          estado: "desatualizado",
          protocoloRecebido: data.protocolo,
          motivo: "Atualize o plugin para habilitar as capacidades do SLT Player.",
        };
      }
      return { estado: "pronto", apresentacao: data, capacidades: data.player };
    } catch {
      return {
        estado: "ausente",
        motivo: "Plugin local indisponível. O Player continua funcionando no navegador.",
      };
    }
  }

  /** Abre o seletor autorizado na ponte (retorna ficha opaca, ou null se o usuário cancelar). */
  async escolherArquivoAutorizado(): Promise<AuthorizedBridgeAsset | null> {
    const response = await this.request("/v1/escolher", { method: "POST" }, 60_000);
    if (response.status === 204) return null;
    if (response.status === 401 || response.status === 403) {
      throw new Error("Acesso recusado pela ponte local.");
    }
    if (!response.ok) {
      throw new Error(`Não foi possível selecionar o arquivo pela ponte (${response.status}).`);
    }
    const chosen = await response.json() as { escolha?: string; nome?: string; bytes?: number };
    if (!chosen.escolha || !chosen.nome) {
      throw new Error("A ponte não devolveu uma ficha de autorização válida.");
    }
    return { escolha: chosen.escolha, nome: chosen.nome, bytes: chosen.bytes ?? 0 };
  }

  /** Baixa um arquivo previamente autorizado pela ficha opaca da ponte (até 64 MiB). */
  async abrirArquivoAutorizado(escolha: string, nome: string): Promise<File> {
    if (!escolha || escolha.length > 128) throw new Error("Ficha de autorização inválida.");
    const response = await this.request(
      `/v1/player/autorizado/${encodeURIComponent(escolha)}`,
      { method: "GET" },
      15_000,
    );
    if (response.status === 401 || response.status === 403) {
      throw new Error("Permissão recusada para abrir este arquivo.");
    }
    if (response.status === 413) {
      throw new Error("O arquivo excede o limite seguro de leitura pela ponte (64 MiB).");
    }
    if (!response.ok) {
      throw new Error(`Não foi possível ler o arquivo autorizado (${response.status}).`);
    }
    const blob = await response.blob();
    return new File([blob], nome, { type: blob.type || "application/octet-stream" });
  }

  /** Encaminha um arquivo já aberto no Player para conversão ou transcrição na ponte. */
  async encaminharParaPonte(
    arquivo: File,
    opcoes: Record<string, unknown>,
    nomeDeSaida?: string,
  ): Promise<Trabalho> {
    const form = new FormData();
    form.append("arquivo", arquivo, arquivo.name);
    form.append("opcoes", JSON.stringify(opcoes));
    if (nomeDeSaida) form.append("nomeDeSaida", nomeDeSaida);

    const response = await this.request("/v1/trabalhos", { method: "POST", body: form }, 30_000);
    if (response.status === 401 || response.status === 403) {
      throw new Error("A ponte recusou o encaminhamento.");
    }
    if (!response.ok) {
      throw new Error(`Falha ao encaminhar para a ponte (${response.status}).`);
    }
    return (await response.json()) as Trabalho;
  }
}

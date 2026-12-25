import {
  CABECALHO,
  CABECALHO_DE_PAREAMENTO,
  ENDERECO_DO_PLUGIN,
  PROTOCOLO_ESPERADO,
  TEMPO_DE_BUSCA_MS,
  type Apresentacao,
  type ArquivoEscolhido,
  type EstadoDoPlugin,
  type Trabalho,
} from "./protocolo.ts";

/**
 * Conversa do site com o plugin.
 *
 * A regra que governa este arquivo: **quem não tem o plugin não pode perceber que ele
 * existe**. A busca falha em silêncio, rápido, e o site segue funcionando com o
 * conversor do navegador. Nada de erro no console, nada de aviso vermelho.
 */
const CHAVE_DO_PLUGIN = "slt.plugin.sessao";
const SEM_RESPOSTA = "O plugin parou de responder. Confira o ícone dele perto do relógio do Windows e tente de novo.";
/** Quanto tempo o site aguarda o plugin voltar: ao enviar um arquivo e ao acompanhar um trabalho. */
const ESPERA_NO_ENVIO_MS = 20_000;
const ESPERA_NO_ANDAMENTO_MS = 120_000;
const pausa = (ms: number) => new Promise<void>((resolva) => setTimeout(resolva, ms));

/** Recusa do próprio plugin (ele respondeu), ao contrário de uma falha de conexão. */
class RecusaDoPlugin extends Error {
  readonly status: number;

  constructor(mensagem: string, status: number) {
    super(mensagem);
    this.status = status;
  }
}
let sessaoVolatil: string | null = null;

function sessaoDoPlugin(): string | null {
  try { return localStorage.getItem(CHAVE_DO_PLUGIN) ?? sessaoVolatil; }
  catch { return sessaoVolatil; }
}

export class PluginClient {
  private readonly base: string;

  constructor(base: string = ENDERECO_DO_PLUGIN) {
    this.base = base;
  }

  /**
   * Procura o plugin nesta máquina.
   *
   * Sem plugin instalado, a conexão é recusada de imediato e cai no catch — por isso o
   * tempo limite é curto: ninguém deve esperar por algo que provavelmente não está lá.
   */
  async procurar(): Promise<EstadoDoPlugin> {
    try {
      const resposta = await this.buscar("/v1/ola", { method: "GET" }, TEMPO_DE_BUSCA_MS);
      if (!resposta.ok) return { situacao: "ausente" };

      const apresentacao = (await resposta.json()) as Apresentacao & { pareamentoNecessario?: boolean };
      if (apresentacao.papel !== "plugin") return { situacao: "ausente" };
      if (apresentacao.protocolo !== PROTOCOLO_ESPERADO) {
        return { situacao: "desatualizado", protocolo: apresentacao.protocolo };
      }

      if (apresentacao.pareamentoNecessario) return { situacao: "parear" };
      return { situacao: "ligado", apresentacao };
    } catch {
      return { situacao: "ausente" };
    }
  }

  async parear(codigo: string): Promise<void> {
    const resposta = await this.buscar("/v1/parear", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ codigo: codigo.trim().toUpperCase() }),
    });
    if (!resposta.ok) throw await this.erro(resposta);
    const { sessao } = await resposta.json() as { sessao: string };
    sessaoVolatil = sessao;
    try { localStorage.setItem(CHAVE_DO_PLUGIN, sessao); } catch { /* vale nesta visita */ }
  }

  /** Abre a caixa de seleção do Windows. Devolve null quando a pessoa desiste. */
  async escolherArquivo(): Promise<ArquivoEscolhido | null> {
    const resposta = await this.buscar("/v1/escolher", { method: "POST" });
    if (resposta.status === 204) return null;
    if (!resposta.ok) throw await this.erro(resposta);
    return (await resposta.json()) as ArquivoEscolhido;
  }

  /**
   * Converte um arquivo que já está no disco da máquina.
   *
   * É o caminho rápido: o arquivo não passa pelo navegador, então um vídeo de dez
   * gigabytes entra na fila instantaneamente.
   */
  async converterCaminho(
    caminho: string,
    opcoes: Record<string, unknown>,
    nomeDeSaida?: string,
    escolha?: string,
  ): Promise<Trabalho> {
    // O plugin novo só aceita arquivos escolhidos no seletor dele; a ficha identifica a
    // escolha. O caminho segue junto para o plugin anterior à ficha.
    const resposta = await this.buscar("/v1/trabalhos/caminho", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ caminho, escolha, opcoes, nomeDeSaida }),
    });

    if (!resposta.ok) throw await this.erro(resposta);
    return (await resposta.json()) as Trabalho;
  }

  /** Converte um arquivo que o usuário arrastou para a página. */
  async converterArquivo(
    arquivo: File,
    opcoes: Record<string, unknown>,
    nomeDeSaida?: string,
  ): Promise<Trabalho> {
    const corpo = new FormData();
    corpo.append("arquivo", arquivo, arquivo.name);
    corpo.append("opcoes", JSON.stringify(opcoes));
    if (nomeDeSaida) corpo.append("nomeDeSaida", nomeDeSaida);
    return this.enviar(corpo);
  }

  /** Se a conexão cair no meio do envio, espera o plugin voltar e envia mais uma vez. */
  private async enviar(corpo: FormData): Promise<Trabalho> {
    const enviarUmaVez = () => this.buscar("/v1/trabalhos", { method: "POST", body: corpo });
    let resposta: Response;
    try {
      resposta = await enviarUmaVez();
    } catch {
      const limite = Date.now() + ESPERA_NO_ENVIO_MS;
      while ((await this.procurar()).situacao !== "ligado") {
        if (Date.now() > limite) throw new Error(SEM_RESPOSTA);
        await pausa(1_000);
      }
      resposta = await enviarUmaVez().catch(() => { throw new Error(SEM_RESPOSTA); });
    }
    if (!resposta.ok) throw await this.erro(resposta);
    return (await resposta.json()) as Trabalho;
  }

  /**
   * Vários arquivos num trabalho só (o estúdio): o primeiro é a entrada, os outros vão como
   * extras, na mesma ordem — o projeto os cita como "#0", "#1"…
   */
  async converterArquivos(
    arquivos: readonly File[],
    opcoes: Record<string, unknown>,
    nomeDeSaida?: string,
  ): Promise<Trabalho> {
    const corpo = new FormData();
    for (const arquivo of arquivos) corpo.append("arquivo", arquivo, arquivo.name);
    corpo.append("opcoes", JSON.stringify(opcoes));
    if (nomeDeSaida) corpo.append("nomeDeSaida", nomeDeSaida);
    return this.enviar(corpo);
  }

  async consultar(id: string): Promise<Trabalho> {
    const resposta = await this.buscar(`/v1/trabalhos/${id}`, { method: "GET" }, 20_000);
    if (!resposta.ok) throw await this.erro(resposta);
    return (await resposta.json()) as Trabalho;
  }

  async cancelar(id: string): Promise<void> {
    await this.buscar(`/v1/trabalhos/${id}/cancelar`, { method: "POST" });
  }

  async abrirPasta(): Promise<void> {
    await this.buscar("/v1/abrir-pasta", { method: "POST" });
  }

  /** Endereço para baixar um arquivo produzido. */
  enderecoDoArquivo(id: string, indice: number, chave?: string): string {
    const base = `${this.base}/v1/trabalhos/${id}/arquivo/${indice}`;
    // Link <a download> não manda Origin: o plugin 0.9.26+ exige a chave do trabalho.
    return chave ? `${base}?chave=${encodeURIComponent(chave)}` : base;
  }

  /**
   * Acompanha um trabalho até o fim.
   *
   * Usa fluxo de eventos quando dá, porque é assim que a barra do site anda junto com a
   * do FFmpeg. Se o navegador não colaborar, cai para consulta periódica — mais pobre,
   * mas continua funcionando.
   *
   * Uma queda curta da conexão não encerra o acompanhamento. Se o plugin não voltar, ou se ele
   * reiniciou e não conhece mais o trabalho, quem chamou recebe um trabalho encerrado com erro:
   * nunca fica esperando para sempre.
   */
  acompanhar(id: string, aoMudar: (trabalho: Trabalho) => void): () => void {
    let encerrado = false;
    if (sessaoDoPlugin()) {
      void this.consultarAteOFim(id, aoMudar, () => encerrado);
      return () => { encerrado = true; };
    }

    const fonte = new EventSource(`${this.base}/v1/trabalhos/${id}/eventos`);

    fonte.onmessage = (evento) => {
      try {
        const trabalho = JSON.parse(evento.data) as Trabalho;
        aoMudar(trabalho);
        if (trabalho.encerrado) {
          encerrado = true;
          fonte.close();
        }
      } catch {
        // Linha malformada: ignora e espera a próxima.
      }
    };

    fonte.onerror = () => {
      if (encerrado) return;
      fonte.close();
      void this.consultarAteOFim(id, aoMudar, () => encerrado);
    };

    return () => {
      encerrado = true;
      fonte.close();
    };
  }

  private async consultarAteOFim(
    id: string,
    aoMudar: (trabalho: Trabalho) => void,
    desistiu: () => boolean,
  ): Promise<void> {
    let ultimo: Trabalho = { id, operacao: "", nome: "", estado: "", etapa: "", encerrado: false, bytesDeEntrada: 0, bytesDeSaida: 0, arquivos: [] };
    let ultimaResposta = Date.now();
    while (!desistiu()) {
      await pausa(1_000);
      let trabalho: Trabalho;
      try {
        trabalho = await this.consultar(id);
        ultimaResposta = Date.now();
      } catch (erro) {
        const recusa = erro instanceof RecusaDoPlugin ? erro : null;
        if (!recusa && Date.now() - ultimaResposta < ESPERA_NO_ANDAMENTO_MS) continue;
        trabalho = { ...ultimo, encerrado: true, erro: !recusa ? SEM_RESPOSTA : recusa.status === 404 ? "O plugin foi reiniciado e perdeu esta conversão. Converta o arquivo de novo." : recusa.message };
      }
      if (desistiu()) return;
      ultimo = trabalho;
      aoMudar(trabalho);
      if (trabalho.encerrado) return;
    }
  }

  async playerCapabilities(): Promise<Record<string, unknown>> {
    const resposta = await this.buscar("/v1/player/capabilities", { method: "GET" });
    if (!resposta.ok) throw await this.erro(resposta);
    return await resposta.json() as Record<string, unknown>;
  }

  async playerProtocol(pedido: Record<string, unknown>): Promise<Record<string, unknown>> {
    const resposta = await this.buscar("/v1/player/protocol", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(pedido),
    });
    if (!resposta.ok) throw await this.erro(resposta);
    return await resposta.json() as Record<string, unknown>;
  }

  async playerRemote(url: string): Promise<File> {
    const resposta = await this.buscar("/v1/player/remoto", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ url }),
    });
    if (!resposta.ok) throw await this.erro(resposta);
    const disposition = resposta.headers.get("content-disposition") ?? "";
    const name = /filename\*?=(?:UTF-8''|")?([^";]+)/i.exec(disposition)?.[1];
    return new File([await resposta.blob()], name ? decodeURIComponent(name.replace(/"/g, "")) : "remoto");
  }

  async playerImage(file: File, signal?: AbortSignal): Promise<Blob> {
    const resposta = await this.buscar(`/v1/player/imagem?nome=${encodeURIComponent(file.name)}`, {
      method: "POST", headers: { "Content-Type": "application/octet-stream" }, body: file, signal,
    });
    if (!resposta.ok) throw await this.erro(resposta);
    if (!resposta.headers.get("content-type")?.includes("application/zip")) throw new Error("A ponte devolveu uma prévia inválida.");
    return await resposta.blob();
  }

  async playerImageCopy(file: File, removeMetadata: boolean): Promise<File> {
    const resposta = await this.buscar(`/v1/player/imagem/copia?removerMetadados=${removeMetadata ? "1" : "0"}&nome=${encodeURIComponent(file.name)}`, {
      method: "POST", headers: { "Content-Type": "application/octet-stream" }, body: file,
    });
    if (!resposta.ok) throw await this.erro(resposta);
    return new File([await resposta.blob()], file.name, { type: file.type });
  }

  async modelosMusicais(perfil?: "legacy" | "maximum" | "rock-precision-v1" | "dueto" | "guitarra", acao?: "baixar" | "excluir", signal?: AbortSignal) {
    const caminho = perfil && acao ? `/v1/musica/modelos/${perfil}/${acao}` : "/v1/musica/modelos";
    const resposta = await this.buscar(caminho, { method: acao ? "POST" : "GET", signal });
    if (!resposta.ok) throw await this.erro(resposta);
    return await resposta.json() as { legacy: boolean; maximum: boolean; rock?: boolean; dueto?: boolean; guitarra?: boolean; duetoExcluivel?: boolean; guitarraExcluivel?: boolean };
  }

  private buscar(caminho: string, inicial: RequestInit, tempoLimiteMs?: number): Promise<Response> {
    const cabecalhos = new Headers(inicial.headers);
    cabecalhos.set(CABECALHO, "1");
    const sessao = sessaoDoPlugin();
    if (sessao) cabecalhos.set(CABECALHO_DE_PAREAMENTO, sessao);

    return fetch(`${this.base}${caminho}`, {
      ...inicial,
      headers: cabecalhos,
      mode: "cors",
      // Sem cookies: o plugin não tem sessão nem precisa saber quem é o usuário.
      credentials: "omit",
      cache: "no-store",
      signal: tempoLimiteMs ? AbortSignal.timeout(tempoLimiteMs) : inicial.signal,
    });
  }

  private async erro(resposta: Response): Promise<Error> {
    try {
      const corpo = (await resposta.json()) as { mensagem?: string };
      return new RecusaDoPlugin(corpo.mensagem ?? "O plugin recusou o pedido.", resposta.status);
    } catch {
      return new RecusaDoPlugin(`O plugin respondeu ${resposta.status}.`, resposta.status);
    }
  }
}

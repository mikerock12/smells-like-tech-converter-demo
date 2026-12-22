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
} from "./protocolo";

/**
 * Conversa do site com o plugin.
 *
 * A regra que governa este arquivo: **quem não tem o plugin não pode perceber que ele
 * existe**. A busca falha em silêncio, rápido, e o site segue funcionando com o
 * conversor do navegador. Nada de erro no console, nada de aviso vermelho.
 */
const CHAVE_DO_PLUGIN = "slt.plugin.sessao";
let sessaoVolatil: string | null = null;

function sessaoDoPlugin(): string | null {
  try { return localStorage.getItem(CHAVE_DO_PLUGIN) ?? sessaoVolatil; }
  catch { return sessaoVolatil; }
}

export class PluginClient {
  constructor(private readonly base: string = ENDERECO_DO_PLUGIN) {}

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

    const resposta = await this.buscar("/v1/trabalhos", { method: "POST", body: corpo });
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

    const resposta = await this.buscar("/v1/trabalhos", { method: "POST", body: corpo });
    if (!resposta.ok) throw await this.erro(resposta);
    return (await resposta.json()) as Trabalho;
  }

  async consultar(id: string): Promise<Trabalho> {
    const resposta = await this.buscar(`/v1/trabalhos/${id}`, { method: "GET" });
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
    while (!desistiu()) {
      await new Promise((resolva) => setTimeout(resolva, 1_000));
      try {
        const trabalho = await this.consultar(id);
        aoMudar(trabalho);
        if (trabalho.encerrado) return;
      } catch {
        return;
      }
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
      return new Error(corpo.mensagem ?? "O plugin recusou o pedido.");
    } catch {
      return new Error(`O plugin respondeu ${resposta.status}.`);
    }
  }
}

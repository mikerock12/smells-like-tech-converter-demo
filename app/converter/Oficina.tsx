"use client";

import { useTexto, Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore, type ChangeEvent, type DragEvent } from "react";

import { lugarNaSaida } from "@/packages/converter-core/volume-igual.mjs";

import { kindOf, getFormat } from "@/packages/converter-core/index.mjs";
import type { FormatId } from "@/packages/converter-core/index.mjs";
import {
  aceitaOsFormatos,
  extensoesAceitas,
  ferramenta as buscarFerramenta,
  ferramentasPara,
  type Ferramenta,
  type TipoDeMidia,
} from "@/packages/converter-core/catalogo.mjs";


import { opcoesPadrao, type Opcoes } from "@/lib/converter/ferramentas";
import { linhaDoLimiteGratis } from "@/packages/converter-core/paginas.mjs";
import { conferirLimites, minutosDaTranscricao } from "@/lib/converter/limites";
import { daEscolhaDePasta, daPastaSolta, entradasSoltas, type DaPasta } from "@/lib/converter/pastas";
import { Oficina as FilaLocal, identificar, type Job } from "@/lib/converter/queue";
import {
  consumirTrabalhoRecuperavel,
  lerArquivosEstagiados,
  limparArquivosEstagiados,
  obterTrabalhoRecuperavelPorId,
} from "@/lib/recuperacao";
import { anotarUso } from "@/lib/conta/uso";
import { receberCompartilhados } from "@/lib/pwa/compartilhados";
import { canReturnPlayerSubtitle, returnPlayerSubtitle, takePlayerTransfer } from "@/lib/player/handoff";
import { asrFingerprint, cachedSubtitle } from "@/lib/player/asr-cache";
import { registrarUso, restanteHoje } from "@/lib/plano/contadores";
import { usePlano } from "@/lib/plano/usePlano";
import { usePlugin } from "@/lib/plugin/usePlugin";
import { opcoesDoPlugin } from "@/lib/plugin/trabalhos";
import type { Trabalho } from "@/lib/plugin/protocolo";

import ConviteDoApp from "./ConviteDoApp";
import Fila, { type TrabalhoDoPlugin } from "./Fila";
import GrupoDeArquivos, { type Grupo, type Item } from "./GrupoDeArquivos";
import PluginPanel from "./PluginPanel";
import StatusOffline from "../StatusOffline";
import KokoroPanel from "./KokoroPanel";
import { AVISO_DE_MEMORIA } from "./avisos";

const NO_JOBS: Job[] = [];
const SEM_OPCOES: Readonly<Opcoes> = Object.freeze({});
const ACEITOS = extensoesAceitas().join(",");
const semAssinatura = () => () => {};
const aceitaPasta = () => "webkitdirectory" in HTMLInputElement.prototype;

/**
 * A oficina.
 *
 * Solte qualquer arquivo: imagem, áudio, vídeo, PDF, legenda. Ele cai num cartão do
 * seu tipo, o cartão pergunta o que fazer, e a conversão acontece aqui — no navegador
 * ou, quando é pesada, pelo plugin na sua máquina. Nunca num servidor.
 */
export default function Oficina({
  ferramentaInicial = null,
  formatoInicial = null,
  opcoesIniciais = SEM_OPCOES,
  titulo = null,
  privacidade = null,
}: {
  ferramentaInicial?: string | null;
  formatoInicial?: FormatId | null;
  /** Ajustes que a página de busca já deixa escolhidos ("normalizar": ligado). */
  opcoesIniciais?: Readonly<Opcoes>;
  /** H1 da página de busca, igual ao que a pessoa digitou. */
  titulo?: string | null;
  /** A linha de privacidade que abre a página de busca, com o teste para conferir. */
  privacidade?: string | null;
}) {
  // Na página de uma ferramenta só de áudio (o restaurador), os limites de vídeo/PDF e a narração
  // Kokoro não têm a ver com o que a pessoa veio fazer.
  const soAudio = ferramentaInicial === "audio.restaurar" || ferramentaInicial === "audio.normalizar";
  const mesmoVolume = ferramentaInicial === "audio.normalizar";
  const [grupos, setGrupos] = useState<Grupo[]>([]);
  const [texto, setTexto] = useState("");
  const [dragging, setDragging] = useState(false);
  const [aviso, setAviso] = useState<string | null>(null);
  const [trabalhosDoPlugin, setTrabalhosDoPlugin] = useState<TrabalhoDoPlugin[]>([]);
  const inputRef = useRef<HTMLInputElement>(null);
  const pastaRef = useRef<HTMLInputElement>(null);
  const [lendoPasta, setLendoPasta] = useState(false);
  // Celulares sem seletor de pasta ficam só com "Escolher arquivos".
  const comPasta = useSyncExternalStore(semAssinatura, aceitaPasta, () => false);
  const acompanhamentos = useRef(new Map<string, () => void>());

  const { plano, pro } = usePlano();
  const { cliente, estado, ligado, apresentacao } = usePlugin();
  const router = useRouter();

  const fila = useMemo(() => new FilaLocal(), []);
  const jobs = useSyncExternalStore(fila.subscribe, fila.getSnapshot, () => NO_JOBS);

  useEffect(() => {
    const mapa = acompanhamentos.current;
    return () => {
      fila.dispose();
      for (const parar of mapa.values()) parar();
    };
  }, [fila]);

  const inicial = ferramentaInicial ? buscarFerramenta(ferramentaInicial) : null;

  // ==================== entrada de arquivos ====================

  const adicionarItens = useCallback(
    (novos: { item: Item; tipo: TipoDeMidia }[]) => {
      if (novos.length === 0) return;
      setGrupos((atuais) => {
        const proximos = [...atuais];
        for (const { item, tipo } of novos) {
          const indice = proximos.findIndex((grupo) => grupo.tipo === tipo);
          if (indice >= 0) {
            const grupo = proximos[indice];
            const itens = [...grupo.itens, item];
            // Um formato novo no cartão pode tirar a ferramenta escolhida do alcance
            // (um PNG entrando junto de GIFs no "GIF → vídeo").
            const atual = buscarFerramenta(grupo.ferramenta);
            const formatos = itens.map((existente) => existente.formato ?? null);
            if (atual && !aceitaOsFormatos(atual, formatos)) {
              const outra = escolherFerramenta(tipo, null, formatos);
              proximos[indice] = { ...grupo, itens, ferramenta: outra.id, opcoes: opcoesPadrao(outra.id, null), aviso: null, bloqueio: null };
            } else {
              proximos[indice] = { ...grupo, itens, aviso: null, bloqueio: null };
            }
            continue;
          }
          const ferramenta = escolherFerramenta(tipo, inicial, [item.formato ?? null]);
          proximos.push({
            id: crypto.randomUUID(),
            tipo,
            itens: [item],
            ferramenta: ferramenta.id,
            opcoes:
              inicial?.id === ferramenta.id
                ? { ...opcoesPadrao(ferramenta.id, formatoInicial), ...opcoesIniciais }
                : opcoesPadrao(ferramenta.id, null),
            peloPlugin: false,
            aviso: null,
            bloqueio: null,
            convertendo: false,
          });
        }
        return proximos;
      });
    },
    [inicial, formatoInicial, opcoesIniciais],
  );

  const addFiles = useCallback(
    async (files: FileList | File[] | null) => {
      if (!files || files.length === 0) return;
      setAviso(null);

      const novos: { item: Item; tipo: TipoDeMidia }[] = [];
      const recusados: string[] = [];

      for (const file of Array.from(files)) {
        const formato = await identificar(file);
        const tipo = formato ? kindOf(formato) : null;
        if (!formato || !tipo || ferramentasPara(tipo, [formato]).length === 0) {
          recusados.push(file.name);
          continue;
        }
        novos.push({ item: { id: crypto.randomUUID(), nome: file.name, bytes: file.size, arquivo: file, formato }, tipo });
      }

      adicionarItens(novos);
      if (recusados.length > 0) {
        setAviso(
          `${recusados.length === 1 ? `“${recusados[0]}” não é` : `${recusados.length} arquivos não são`} de um tipo que a oficina converte. Aceitamos imagem, áudio, vídeo, PDF e legenda.`,
        );
      }
    },
    [adicionarItens],
  );

  /** Uma pasta inteira, com as subpastas: entra só o que a oficina converte, sem reclamar do resto. */
  const addPasta = useCallback(
    async (ler: () => DaPasta[] | Promise<DaPasta[]>) => {
      setAviso(null);
      setLendoPasta(true);
      try {
        const novos: { item: Item; tipo: TipoDeMidia }[] = [];
        for (const { arquivo, pasta, dentro } of await ler()) {
          const formato = await identificar(arquivo);
          const tipo = formato ? kindOf(formato) : null;
          if (!formato || !tipo || ferramentasPara(tipo, [formato]).length === 0) continue;
          // Na página de uma ferramenta, a capa do disco e a lista .txt não viram outros cartões.
          if (inicial && !inicial.entradas.includes(tipo)) continue;
          novos.push({ item: { id: crypto.randomUUID(), nome: arquivo.name, bytes: arquivo.size, arquivo, formato, origem: { pasta, dentro } }, tipo });
        }
        adicionarItens(novos);
        if (!novos.length) setAviso(mesmoVolume ? "Nenhuma música foi encontrada nesta pasta." : "Nenhum arquivo aceito foi encontrado nesta pasta.");
      } catch {
        setAviso("O navegador não conseguiu ler esta pasta. Escolha os arquivos em vez dela.");
      } finally {
        setLendoPasta(false);
      }
    },
    [adicionarItens, inicial, mesmoVolume],
  );

  // Arquivos compartilhados com o app (Android: Compartilhar → Converter) entram como se
  // tivessem sido soltos aqui. Eles vêm do Cache Storage do aparelho, não da rede.
  useEffect(() => {
    const fromPlayer = takePlayerTransfer("converter");
    if (fromPlayer) void addFiles([fromPlayer.file]).then(() => {
      const parameters = fromPlayer.parameters;
      if (parameters?.ferramenta !== "video.cortar") return;
      const ferramenta = buscarFerramenta(parameters.ferramenta);
      if (!ferramenta) return;
      setGrupos((atuais) => atuais.map((grupo) => grupo.itens.some((item) => item.arquivo === fromPlayer.file) ? {
        ...grupo, ferramenta: ferramenta.id,
        opcoes: { ...opcoesPadrao(ferramenta.id, null), inicio: Number(parameters.inicio), fim: Number(parameters.fim) },
      } : grupo));
    });
    void receberCompartilhados().then((recebidos) => {
      if (!recebidos) return;
      if (recebidos.falhou) {
        setAviso("O arquivo compartilhado não chegou até a oficina. Abra o app pela tela inicial e compartilhe de novo.");
        return;
      }
      void addFiles(recebidos.arquivos);
    });
  }, [addFiles]);

  // Retomada automática de uma conversão interrompida ou pausada (`?retomar=<id>`).
  useEffect(() => {
    if (typeof window === "undefined") return;
    const params = new URLSearchParams(window.location.search);
    const retomarId = params.get("retomar");
    if (!retomarId) return;

    params.delete("retomar");
    const novaUrl = `${window.location.pathname}${params.toString() ? `?${params.toString()}` : ""}${window.location.hash}`;
    window.history.replaceState(null, "", novaUrl);

    const registro = obterTrabalhoRecuperavelPorId(retomarId);
    consumirTrabalhoRecuperavel(retomarId);
    if (!registro || registro.kind !== "conversion" || !registro.payload?.ferramenta) return;

    const ferramentaId = registro.payload.ferramenta;
    const opcoes = (registro.payload.opcoes ?? {}) as Opcoes;
    const staged = registro.payload.stagedFiles ?? [];

    void (async () => {
      if (staged.length > 0) {
        const arquivos = await lerArquivosEstagiados(retomarId, staged);
        await limparArquivosEstagiados(retomarId);
        if (arquivos.length > 0) {
          await fila.add(ferramentaId, arquivos, opcoes);
          return;
        }
      }
      setAviso(
        `Processo recuperado (“${registro.title}”): o navegador não manteve o arquivo original após fechar a aba. Escolha-o novamente abaixo para continuar.`,
      );
    })();
  }, [fila]);

  const onDrop = useCallback(
    (event: DragEvent<HTMLDivElement>) => {
      event.preventDefault();
      setDragging(false);
      const { avulsos, pastas } = entradasSoltas(event.dataTransfer);
      if (!pastas.length) { void addFiles(event.dataTransfer.files); return; }
      void addFiles(avulsos).then(async () => {
        for (const pasta of pastas) await addPasta(() => daPastaSolta(pasta));
      });
    },
    [addFiles, addPasta],
  );

  const onSelect = useCallback(
    (event: ChangeEvent<HTMLInputElement>) => {
      void addFiles(event.target.files);
      event.target.value = "";
    },
    [addFiles],
  );

  const onSelectPasta = useCallback(
    (event: ChangeEvent<HTMLInputElement>) => {
      const arquivos = Array.from(event.target.files ?? []);
      event.target.value = "";
      if (arquivos.length) void addPasta(() => daEscolhaDePasta(arquivos));
    },
    [addPasta],
  );

  const doDisco = useCallback(
    (escolhido: { caminho: string; escolha?: string; nome: string; bytes: number }) => {
      const extensao = escolhido.nome.split(".").pop()?.toLowerCase() ?? "";
      const formato = (getFormat(extensao) ? extensao : ({ jpeg: "jpg", m4v: "mp4", tif: "tiff", heif: "heic", oga: "ogg", opus: "ogg", wave: "wav", markdown: "md", htm: "html" } as Record<string, string>)[extensao]) as FormatId | undefined;
      const tipo = formato ? kindOf(formato) : null;
      if (!formato || !tipo || ferramentasPara(tipo, [formato]).length === 0) {
        setAviso(`“${escolhido.nome}” não é de um tipo que a oficina converte.`);
        return;
      }
      adicionarItens([{ item: { id: crypto.randomUUID(), nome: escolhido.nome, bytes: escolhido.bytes, caminho: escolhido.caminho, escolha: escolhido.escolha, formato: formato ?? null }, tipo }]);
    },
    [adicionarItens],
  );

  const narrar = useCallback(() => {
    const conteudo = texto.trim();
    if (!conteudo) return;
    const arquivo = new File([conteudo], "narracao.txt", { type: "text/plain" });
    adicionarItens([{ item: { id: crypto.randomUUID(), nome: `texto (${conteudo.length} caracteres).txt`, bytes: arquivo.size, arquivo, formato: "txt" }, tipo: "texto" }]);
    setTexto("");
  }, [adicionarItens, texto]);

  // ==================== grupos ====================

  const mudarGrupo = useCallback((id: string, mudanca: Partial<Grupo>) => {
    setGrupos((atuais) =>
      atuais.map((grupo) => {
        if (grupo.id !== id) return grupo;
        const proximo = { ...grupo, ...mudanca };
        if (mudanca.ferramenta && mudanca.ferramenta !== grupo.ferramenta) {
          proximo.opcoes = opcoesPadrao(mudanca.ferramenta, null);
        }
        // Mudou a escolha: o limite que travou pode não valer mais.
        if (mudanca.ferramenta !== undefined || mudanca.opcoes !== undefined || mudanca.peloPlugin !== undefined) {
          proximo.bloqueio = null;
        }
        return proximo;
      }),
    );
  }, []);

  const removerItem = useCallback((grupoId: string, itemId: string) => {
    setGrupos((atuais) =>
      atuais
        .map((grupo) => (grupo.id === grupoId ? { ...grupo, itens: grupo.itens.filter((item) => item.id !== itemId), bloqueio: null } : grupo))
        .filter((grupo) => grupo.itens.length > 0),
    );
  }, []);

  const moverItem = useCallback((grupoId: string, itemId: string, direcao: -1 | 1) => {
    setGrupos((atuais) =>
      atuais.map((grupo) => {
        if (grupo.id !== grupoId) return grupo;
        const itens = [...grupo.itens];
        const de = itens.findIndex((item) => item.id === itemId);
        const para = de + direcao;
        if (de < 0 || para < 0 || para >= itens.length) return grupo;
        [itens[de], itens[para]] = [itens[para], itens[de]];
        return { ...grupo, itens };
      }),
    );
  }, []);

  const fecharGrupo = useCallback((id: string) => setGrupos((atuais) => atuais.filter((grupo) => grupo.id !== id)), []);

  // ==================== conversão ====================

  const acompanhar = useCallback(
    (id: string, trabalho: Trabalho) => {
      const parar = cliente.acompanhar(trabalho.id, (atualizado) => {
        setTrabalhosDoPlugin((atuais) => atuais.map((item) => (item.id === id ? { ...item, trabalho: atualizado } : item)));
        if (atualizado.encerrado) acompanhamentos.current.delete(id);
      });
      acompanhamentos.current.set(id, parar);
    },
    [cliente],
  );

  const converter = useCallback(
    async (grupo: Grupo) => {
      const ferramenta = buscarFerramenta(grupo.ferramenta);
      if (!ferramenta) return;
      mudarGrupo(grupo.id, { convertendo: true, aviso: null, bloqueio: null });

      try {
        let caracteres = grupo.tipo === "texto" ? grupo.itens.reduce((soma, item) => soma + item.bytes, 0) : 0;
        // Narração de PDF, DOCX ou imagem pelo plugin: a cota conta o texto extraído aqui,
        // não o tamanho do arquivo (QUO-02). Pelo navegador, quem conta é o próprio motor.
        if (!pro && ferramenta.limite === "narracao" && grupo.tipo !== "texto") {
          const { lerTexto } = await import("@/lib/converter/pagina/narracao");
          caracteres = 0;
          for (const item of grupo.itens) {
            if (!item.arquivo) { caracteres += item.bytes; continue; }
            const texto = await lerTexto({ jobId: "cota", ferramenta: ferramenta.id, opcoes: {}, progresso: () => {}, cancelado: () => false,
              entradas: [{ nome: item.nome, formato: item.formato ?? undefined, arquivo: item.arquivo }] } as Parameters<typeof lerTexto>[0]);
            caracteres += texto.trim().length;
          }
        }
        const bloqueio = await conferirLimites(plano, ferramenta, grupo.itens, { caracteres });
        if (bloqueio) {
          mudarGrupo(grupo.id, { convertendo: false, bloqueio });
          return;
        }

        const doDisco = grupo.itens.some((item) => item.caminho);
        const viaPlugin = !ferramenta.navegador || doDisco || (grupo.peloPlugin && ferramenta.plugin !== null && ligado);

        const pastaDe = (item: Item) => (item.origem?.pasta ? lugarNaSaida(item.origem.pasta, item.origem.dentro, ferramenta.id === "audio.normalizar") : undefined);
        if (!viaPlugin) {
          const comArquivo = grupo.itens.filter((item) => item.arquivo);
          const arquivos = comArquivo.map((item) => item.arquivo!);
          const restanteDaNarracao = !pro && ferramenta.limite === "narracao" ? restanteHoje(plano, "narracao") : null;
          await fila.add(ferramenta.id, arquivos, restanteDaNarracao === null ? grupo.opcoes : { ...grupo.opcoes, restanteDaNarracao }, comArquivo.map(pastaDe));
          if (!pro && ferramenta.limite === "ocr") registrarUso("ocr", arquivos.length);
          if (!pro && ferramenta.limite === "separacao") registrarUso("separacao", arquivos.length);
        } else {
          if (!ligado || !apresentacao) {
            mudarGrupo(grupo.id, { convertendo: false, aviso: "O plugin não está ligado neste computador." });
            return;
          }
          const operacao = apresentacao.operacoes.find((item) => item.id === ferramenta.plugin);
          if (ferramenta.id === "voz.narrar" && !apresentacao.maquina.idsDasVozes?.includes(String(grupo.opcoes.voz ?? "pf_dora"))) {
            mudarGrupo(grupo.id, { convertendo: false, aviso: "Atualize o plugin para 0.4.0 ou mais novo, com Kokoro-82M. Para arquivos escolhidos no navegador, você também pode narrar localmente sem plugin." });
            return;
          }
          if (!operacao?.disponivel) {
            mudarGrupo(grupo.id, {
              convertendo: false,
              aviso: `O plugin desta máquina não consegue “${ferramenta.titulo}” agora${operacao?.impedimento ? `: ${operacao.impedimento}` : ""}.`,
            });
            return;
          }

          const opcoes = opcoesDoPlugin(ferramenta, grupo.opcoes);
          for (const item of grupo.itens) {
            const id = crypto.randomUUID();
            const playerSource = ferramenta.id === "voz.transcrever" && canReturnPlayerSubtitle(item.arquivo) ? item.arquivo : undefined;
            // Legenda para o Player: a mesma mídia, modelo e idioma já transcritos voltam do cache deste navegador.
            const asrKey = playerSource ? await asrFingerprint(playerSource, String(opcoes.Model), String(opcoes.Language)).catch(() => undefined) : undefined;
            const cached = asrKey ? await cachedSubtitle(asrKey).catch(() => undefined) : undefined;
            if (playerSource && cached &&
                returnPlayerSubtitle(new File([cached], `${item.nome.replace(/\.[^.]+$/, "")}.srt`, { type: "application/x-subrip" }), playerSource)) {
              router.push("/player");
              return;
            }
            setTrabalhosDoPlugin((atuais) => [...atuais, { id, titulo: ferramenta.titulo, nome: item.nome, pasta: pastaDe(item), bytes: item.bytes, trabalho: null, erro: null, playerSource, asrKey }]);
            try {
              const nomeDeSaida = item.nome.replace(/\.[^.]+$/, "");
              const criado = item.caminho
                ? await cliente.converterCaminho(item.caminho, opcoes, nomeDeSaida, item.escolha)
                : await cliente.converterArquivo(item.arquivo!, opcoes, nomeDeSaida);
              setTrabalhosDoPlugin((atuais) => atuais.map((registro) => (registro.id === id ? { ...registro, trabalho: criado } : registro)));
              acompanhar(id, criado);
            } catch (erro) {
              setTrabalhosDoPlugin((atuais) =>
                atuais.map((registro) => (registro.id === id ? { ...registro, erro: erro instanceof Error ? erro.message : "O plugin recusou a conversão." } : registro)),
              );
            }
          }
          if (!pro) {
            if (ferramenta.limite === "transcricao") registrarUso("transcricao", await minutosDaTranscricao(grupo.itens));
            else if (ferramenta.limite === "separacao") registrarUso("separacao", grupo.itens.length);
            else if (ferramenta.limite === "narracao") registrarUso("narracao", caracteres);
            else if (ferramenta.limite === "ocr") registrarUso("ocr", grupo.itens.length);
            else registrarUso("pesado", grupo.itens.length);
          }
        }

        anotarUso(ferramenta.id, grupo.itens.length, grupo.itens.reduce((soma, item) => soma + item.bytes, 0));
        fecharGrupo(grupo.id);
      } catch (erro) {
        mudarGrupo(grupo.id, { convertendo: false, aviso: erro instanceof Error ? erro.message : "Não foi possível começar." });
      }
    },
    [acompanhar, apresentacao, cliente, fecharGrupo, fila, ligado, mudarGrupo, plano, pro, router],
  );

  const cancelarNoPlugin = useCallback(
    (id: string) => {
      const registro = trabalhosDoPlugin.find((item) => item.id === id);
      if (registro?.trabalho) void cliente.cancelar(registro.trabalho.id);
    },
    [cliente, trabalhosDoPlugin],
  );

  const removerDoPlugin = useCallback((id: string) => {
    acompanhamentos.current.get(id)?.();
    acompanhamentos.current.delete(id);
    setTrabalhosDoPlugin((atuais) => atuais.filter((item) => item.id !== id));
  }, []);

  const aceitaTexto = !inicial || inicial.entradas.includes("texto");
  const dica = inicial
    ? `${inicial.titulo} — ${inicial.entradas.map((tipo) => ({ image: "imagem", audio: "áudio", video: "vídeo", pdf: "PDF", legenda: "legenda", texto: "texto", documento: "documento" })[tipo]).join(", ")}`
    : "IMAGEM · ÁUDIO · VÍDEO · PDF · LEGENDA — vários de uma vez, misturados";

  return (
    <main className="converter">
      <header className="converter__header">
        <div className="converter__topo">
          <p className="converter__eyebrow">{(inicial ? <Texto mensagem={inicial.titulo} /> : <Texto mensagem={"A oficina"} />)}</p>
          <span className={`plano-selo plano-selo--${plano}`}>{(pro ? <Texto mensagem={"Pro"} /> : <Texto mensagem={"plano grátis"} />)}</span>
        </div>
        <h1><TituloDaOficina titulo={titulo} inicial={inicial} formato={formatoInicial} /></h1>
        {privacidade ? (
          <p className="converter__privacidade">
            <span aria-hidden="true">●</span> <Texto mensagem={privacidade} />
          </p>
        ) : (
          <p className="converter__lead"><Texto mensagem={"Solte o arquivo, escolha o que fazer, baixe. Tudo acontece dentro do seu navegador, no seu computador. Sem upload, sem cadastro, sem marca d'água. "} /><strong><Texto mensagem={"Depois da preparação, pode desligar a internet e continuar convertendo."} /></strong>{" "}<AtributosTraduzidos atributos={["aria-label"]}><a href="#nota-offline" aria-label="Condições do uso sem internet">*</a></AtributosTraduzidos>
          </p>
        )}
        {inicial?.id === "voz.transcrever" && (
          <p className="converter__beneficio">
            <strong><Texto mensagem={"Transcreva com qualidade máxima, sem mandar o áudio para servidor."} /></strong>{" "}
            <span className="selo-tecnico"><Texto mensagem={"motor Whisper · modelo Large disponível"} /></span>
          </p>
        )}
        <StatusOffline />
      </header>

      <div
        className={`dropzone${dragging ? " dropzone--active" : ""}`}
        onDragOver={(event) => {
          event.preventDefault();
          setDragging(true);
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={onDrop}
      >
        <p className="dropzone__title"><Texto mensagem={"Arraste seus arquivos aqui"} /></p>
        <p className="dropzone__hint">{dica}</p>
        {inicial?.id === "audio.separar-faixas" && !ligado && <p className="notice notice--warning dropzone__aviso" role="note"><Texto mensagem={AVISO_DE_MEMORIA} /></p>}
        <div className="dropzone__botoes">
          {comPasta && mesmoVolume && <button type="button" className="button button--primary" disabled={lendoPasta} onClick={() => pastaRef.current?.click()}><Texto mensagem={lendoPasta ? "Lendo a pasta…" : "Escolher a pasta das músicas"} /></button>}
          <button type="button" className={`button${comPasta && mesmoVolume ? "" : " button--primary"}`} onClick={() => inputRef.current?.click()}><Texto mensagem={"Escolher arquivos"} /></button>
          {comPasta && !mesmoVolume && <button type="button" className="button" disabled={lendoPasta} onClick={() => pastaRef.current?.click()}><Texto mensagem={lendoPasta ? "Lendo a pasta…" : "Escolher uma pasta"} /></button>}
        </div>
        {/* React não conhece o atributo webkitdirectory: ele entra pela referência. */}
        <input ref={(elemento) => { pastaRef.current = elemento; elemento?.setAttribute("webkitdirectory", ""); }} type="file" multiple hidden onChange={onSelectPasta} data-pasta="" />
        <AtributosTraduzidos atributos={["aria-label"]}><input ref={inputRef} type="file" accept={ligado ? undefined : ACEITOS} multiple hidden onChange={onSelect} aria-label="Escolher arquivos para converter" /></AtributosTraduzidos>
      </div>

      {!pro && (
        <p className="converter__limites"><Texto mensagem={"Grátis: "} />{linhaDoLimiteGratis(inicial)}<Texto mensagem={" · sem marca d'água."} />{" "}
          <a className="converter__link" href="/precos?origem=oficina">
            {(soAudio ? <Texto mensagem={"Ver os planos"} /> : <Texto mensagem={"O Pro tira o teto"} />)}
          </a>
          .
        </p>
      )}

      <ConviteDoApp />

      {aviso && <p className="notice notice--warning"><Texto mensagem={aviso} /></p>}

      <div className={grupos.length && (jobs.length || trabalhosDoPlugin.length) ? "oficina-paineis oficina-paineis--com-fila" : "oficina-paineis"}>
      <div className="oficina-paineis__grupos">{grupos.map((grupo) => (
        <GrupoDeArquivos
          key={grupo.id}
          grupo={grupo}
          plano={plano}
          pluginLigado={ligado}
          operacoesDoPlugin={apresentacao?.operacoes ?? []}
          apresentacaoDoPlugin={apresentacao ?? null}
          onChange={(mudanca) => mudarGrupo(grupo.id, mudanca)}
          onRemoveItem={(itemId) => removerItem(grupo.id, itemId)}
          onMoveItem={(itemId, direcao) => moverItem(grupo.id, itemId, direcao)}
          onConverter={() => void converter(grupo)}
          onFechar={() => fecharGrupo(grupo.id)}
        />
      ))}</div>

      <Fila
        jobs={jobs}
        trabalhosDoPlugin={trabalhosDoPlugin}
        cliente={cliente}
        onCancel={(id) => fila.cancel(id)}
        onRemove={(id) => fila.remove(id)}
        onRetry={(id) => fila.retry(id)}
        onClear={() => {
          fila.clearFinished();
          setTrabalhosDoPlugin((atuais) => atuais.filter((item) => item.trabalho && !item.trabalho.encerrado && !item.erro));
        }}
        onCancelPlugin={cancelarNoPlugin}
        onRemovePlugin={removerDoPlugin}
      />
      </div>

      {aceitaTexto && (
        <section className="panel panel--texto" aria-labelledby="narrar-titulo">
          <h2 id="narrar-titulo" className="panel__title"><Texto mensagem={"Texto → narração"} /></h2>
          <p className="panel__descricao"><Texto mensagem={"Cole um texto e ele vira um áudio em português, com Kokoro-82M no seu aparelho. Nada do que você escrever sai deste computador."} /></p>
          <textarea
            className="texto-para-narrar"
            value={texto}
            onChange={(evento) => setTexto(evento.target.value)}
            rows={4}
            placeholder="Cole aqui o texto para narrar…"
            aria-label="Texto para narrar"
          />
          <div className="panel__actions">
            <button type="button" className="button button--primary" onClick={narrar} disabled={!texto.trim()}><Texto mensagem={"Preparar narração"} /></button>
            <small className="panel__nota">{texto.length.toLocaleString("pt-BR")}<Texto mensagem={" caracteres"} /></small>
          </div>
        </section>
      )}

      {!soAudio && <KokoroPanel />}
      <PluginPanel cliente={cliente} estado={estado} onArquivoDoDisco={doDisco} />

      <footer className="converter__footer">
        <p><Texto mensagem={"Nenhum arquivo é enviado para servidor. Abra as ferramentas de desenvolvedor na aba Rede e confira: durante a conversão seus arquivos ficam no aparelho. O preparo inicial baixa somente motores e modelos públicos."} /></p>
        <p><Texto mensagem={"Vídeo de gigabytes, transcrição ou PDF para Word? Isso roda pelo"} />{" "}
          <a className="converter__link" href="/plugin"><Texto mensagem={"plugin para Windows"} /></a><Texto mensagem={", também na sua máquina."} /></p>
      </footer>
    </main>
  );
}

function escolherFerramenta(tipo: TipoDeMidia, inicial: Ferramenta | null, formatos: readonly (FormatId | null)[] = []): Ferramenta {
  if (inicial && inicial.entradas.includes(tipo) && aceitaOsFormatos(inicial, formatos)) return inicial;
  const candidatas = ferramentasPara(tipo, formatos);
  // Sem ferramenta especial para o formato, a primeira do navegador é a genérica do tipo.
  return candidatas.find((item) => item.navegador && !item.formatosDeEntrada) ?? candidatas.find((item) => item.navegador) ?? candidatas[0];
}

function TituloDaOficina({ titulo, inicial, formato }: {
  titulo?: string | null; inicial?: Ferramenta | null; formato: FormatId | null;
}) {
  const t = useTexto();
  if (titulo != null) {
    const par = /^Converter (JPEG XL|[A-Z0-9.+-]+) para (JPEG XL|Markdown|Word|[A-Z0-9.+-]+) sem enviar arquivo$/.exec(titulo);
    if (par) return t("Converter {0} para {1} sem enviar arquivo", par[1], par[2]);
    const sufixo = " sem enviar arquivo";
    if (titulo.endsWith(sufixo)) return t("{0} sem enviar arquivo", t(titulo.slice(0, -sufixo.length)));
    return t(titulo);
  }
  if (!inicial) return t("Converta e edite qualquer arquivo sem enviar nada para lugar nenhum");
  return formato
    ? t("{0}: sai em {1}, sem enviar nada", t(inicial.titulo), getFormat(formato)?.label ?? formato.toUpperCase())
    : t("{0}, sem enviar nada para lugar nenhum", t(inicial.titulo));
}

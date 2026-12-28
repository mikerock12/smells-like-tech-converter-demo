"use client";

import { Andamento as AndamentoNoIdioma, Texto as TextoDaInterface, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import OsTresEstudios from "./OsTresEstudios";
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ChangeEvent, type DragEvent } from "react";

import {
  AJUSTES,
  TRANSICOES,
  type Transicao,
  FONTES,
  NOTA_DOS_PRESETS,
  PRESETS,
  SAIDAS,
  avisos,
  cabeNoNavegador,
  duracaoDoClipe,
  duracaoLegivel,
  duracaoTotal,
  novoProjeto,
  presetPorId,
  problemas,
  saidaPorId,
  type AudioExtra,
  type Clipe,
  type IdDaSaida,
  type Preset,
  type Projeto,
  type Texto,
} from "@/packages/converter-core/estudio.mjs";
import { conferirEstudio, type BloqueioDoEstudio } from "@/packages/converter-core/estudio-plano.mjs";
import { camadasNoTempo, VERSAO_DO_PROJETO } from "@/packages/converter-core/estudio.mjs";
import { REPETICOES } from "@/packages/converter-core/repeticoes.mjs";
import { Acompanhamento } from "@/lib/segundo-plano";
import { mudarBaseDaAnimacao } from "@/packages/converter-core/estudio-animacao.mjs";
import { dividirClipe } from "@/packages/converter-core/estudio-criacao.mjs";
import { TRANSFORMACAO_PADRAO, type Transformacao } from "@/packages/converter-core/camadas.mjs";
import { alinharCamada, caixaDaCamada, TOLERANCIA, type Caixa, type Guia, type Medidas } from "@/packages/converter-core/guias.mjs";
import { mostrarGuias, useGuiasNaTela } from "@/lib/estudio/guias-na-tela";
import { useMedidas } from "@/lib/estudio/medidas";
import { limite as limiteDoPlano } from "@/packages/converter-core/precos.mjs";

import { ExportacaoCancelada, exportarNoNavegador, type Exportado } from "@/lib/estudio/exportar";
import { textosDaLegenda } from "@/packages/converter-core/estudio-legendas.mjs";
import { temEfeitos } from "@/packages/converter-core/estudio-efeitos.mjs";
import { pedidoParaOPlugin } from "@/lib/estudio/plugin";
import { aprenderVelocidade, pesoDaComposicao, SEGUNDOS_POR_QUADRO, QUALIDADES, qualidadePorId, quadrosRecortados, tempoEstimado, tempoLegivel, aplicarQualidade, VELOCIDADE_PADRAO, type Qualidade, type Velocidade } from "@/packages/converter-core/estudio-qualidade.mjs";
import { salvarProjeto } from "@/lib/estudio/projetos";
import { loadVideoProjectFromOpfs, saveVideoProjectToOpfs } from "@/lib/cloud-sync/opfs-studios";
import { PreviaDoEstudio } from "@/lib/estudio/previa";
import { duracaoDaMidia } from "@/lib/converter/limites";
import { registrarUso, restanteHoje, usoDeHoje } from "@/lib/plano/contadores";
import { usePlano } from "@/lib/plano/usePlano";
import { usePlugin } from "@/lib/plugin/usePlugin";
import { rangeWithinMedia, takePlayerTransfer, type PlayerTransfer } from "@/lib/player/handoff";
import { DublarClipe, useDublagemDeClipe } from "./DublagemDoClipe";
import Paywall from "../converter/Paywall";
import ControlesDeCamada from "./ControlesDeCamada";
import LinhaDoTempo from "./LinhaDoTempo";
import ProjetosDoEstudio from "./ProjetosDoEstudio";
import ResultadoFinal, { type ResultadoDoEstudio } from "./ResultadoFinal";
import NarracaoDoEstudio from "./NarracaoDoEstudio";
import BibliotecaOpenverse from "./BibliotecaOpenverse";
import PainelDeCamadas from "./PainelDeCamadas";
import { CampoDeTempo, Deslizante } from "./Deslizante";

type Etapa = "destino" | "saida" | "editor";
type Aba = "clipes" | "camadas" | "textos" | "audio" | "exportar";
type Info = { nome: string; duracao: number | null };
type Andamento = { etapa: string; fracao: number; restante: number | null; cancelar: () => void };
/** O que arrastar na prévia move: `comecar` guarda o estado do toque e devolve quem anda com ele. */
type Alvo = { comecar: () => (dx: number, dy: number) => void; zoom?: (fator: number) => void };

const CORES = ["#FFFFFF", "#000000", "#FFD54A", "#FF7A18", "#E53935", "#43A047", "#1E88E5", "#8E24AA"];
const IMAGEM = /\.(jpe?g|png|webp|avif|bmp|gif|heic|heif)$/i;

let proximoId = 1;
const novoId = (prefixo: string) => `${prefixo}${Date.now().toString(36)}${(proximoId++).toString(36)}`;

/**
 * O estúdio no navegador. Primeiro o destino (rede e formato), depois o que exportar, e então
 * o editor: clipes em sequência, textos, música e a exportação. Os arquivos ficam só nesta
 * página; projetos leves exportam aqui mesmo e os pesados (ou a transcrição) vão ao plugin.
 * As regras são as de packages/converter-core/estudio.mjs, as mesmas dos apps.
 */
export default function Estudio() {
  const [etapa, setEtapa] = useState<Etapa>("destino");
  const [projeto, setProjeto] = useState<Projeto | null>(null);
  const [arquivos, setArquivos] = useState<ReadonlyMap<string, File>>(() => new Map());
  const [infos, setInfos] = useState<Record<string, Info>>({});
  const [instante, setInstante] = useState(0);
  const [tocando, setTocando] = useState(false);
  const [aba, setAba] = useState<Aba>("clipes");
  const [aberto, setAberto] = useState<string | null>(null);
  const [andamento, setAndamento] = useState<Andamento | null>(null);
  // Porcentagem e tempo também no título da aba e nas notificações, ao trocar de aba ou app.
  const acompanhamento = useRef<Acompanhamento | null>(null);
  useEffect(() => {
    if (!andamento) { acompanhamento.current?.terminar(); acompanhamento.current = null; return; }
    acompanhamento.current ??= new Acompanhamento(`Estúdio de Vídeo: ${andamento.etapa}`);
    acompanhamento.current.atualizar(andamento.etapa, andamento.fracao, andamento.restante);
  }, [andamento]);
  const [resultado, setResultado] = useState<ResultadoDoEstudio | null>(null);
  const [entradaDoPlayer, setEntradaDoPlayer] = useState<PlayerTransfer>();
  useEffect(() => {
    let ativo = true;
    queueMicrotask(() => { if (ativo) setEntradaDoPlayer(takePlayerTransfer("video-studio")); });
    return () => { ativo = false; };
  }, []);
  const [verResultado, setVerResultado] = useState(false);
  const [confirmarSaida, setConfirmarSaida] = useState(false);
  const [menuSalvar, setMenuSalvar] = useState(false);
  const [salvandoProjeto, setSalvandoProjeto] = useState(false);
  const [erro, setErro] = useState<string | null>(null);
  const [bloqueio, setBloqueio] = useState<BloqueioDoEstudio | null>(null);
  const [personalizado, setPersonalizado] = useState({ largura: "1080", altura: "1080" });
  const [qualidade, setQualidade] = useState<Qualidade["id"]>("alta");
  const [velocidade, setVelocidade] = useState<Velocidade>(lerVelocidade);
  // Link do site clicado com projeto aberto: a pergunta "salvar ou sair sem salvar" vem antes.
  const [saidaPara, setSaidaPara] = useState<string | null>(null);
  const saindo = useRef(false);

  const total = projeto ? duracaoTotal(projeto) : 0;
  const medidas = useMedidas(arquivos);

  // Desfazer e refazer: cada mudança guarda o projeto anterior. Mudanças seguidas a menos de
  // 600 ms (arrastar um controle ou a camada na prévia) viram um passo só.
  const atual = useRef(projeto);
  useLayoutEffect(() => { atual.current = projeto; }, [projeto]);
  const cloudProjectId = useRef<string>("");
  const historico = useRef<{ antes: Projeto[]; depois: Projeto[]; ultima: number }>({ antes: [], depois: [], ultima: 0 });
  const [passos, setPassos] = useState({ desfazer: 0, refazer: 0 });
  const [sujo, setSujo] = useState(false);
  const zerarHistorico = () => { historico.current = { antes: [], depois: [], ultima: 0 }; setPassos({ desfazer: 0, refazer: 0 }); setSujo(false); };

  // ==================== assistente ====================

  const escolherDestino = (preset: Preset, largura?: number, altura?: number) => {
    if (projeto) {
      const novo = novoProjeto(preset.id, projeto.saida, largura && altura ? { largura, altura } : null);
      setProjeto({ ...projeto, destino: novo.destino, largura: novo.largura, altura: novo.altura, fps: novo.fps });
      setEtapa("editor");
    } else {
      setProjeto(novoProjeto(preset.id, "video", largura && altura ? { largura, altura } : null));
      setEtapa("saida");
    }
  };

  const escolherSaida = (saida: IdDaSaida) => {
    setProjeto((p) => (p ? { ...p, saida } : p));
    setEtapa("editor");
  };

  // ==================== edição ====================

  const mudar = useCallback((mudanca: (p: Projeto) => Projeto) => {
    const p = atual.current;
    if (!p) return;
    const novo = mudanca(p);
    if (novo === p) return;
    const h = historico.current, agora = performance.now();
    if (agora - h.ultima > 600) { h.antes.push(p); if (h.antes.length > 100) h.antes.shift(); }
    h.ultima = agora;
    h.depois = [];
    atual.current = novo;
    setProjeto(novo);
    setPassos({ desfazer: h.antes.length, refazer: 0 });
    setSujo(true);
    setResultado(null);
    setVerResultado(false);
  }, []);

  const voltarPasso = useCallback((para: "desfazer" | "refazer") => {
    const h = historico.current, p = atual.current;
    const de = para === "desfazer" ? h.antes : h.depois, ate = para === "desfazer" ? h.depois : h.antes;
    const outro = de.pop();
    if (!p || !outro) return;
    ate.push(p);
    h.ultima = 0;
    atual.current = outro;
    setProjeto(outro);
    setPassos({ desfazer: h.antes.length, refazer: h.depois.length });
    setSujo(true);
    setResultado(null);
  }, []);

  // Ctrl+Z / Ctrl+Shift+Z / Ctrl+Y, menos dentro de um campo de texto (lá vale o desfazer do campo).
  useEffect(() => {
    const tecla = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey) return;
      const alvo = e.target as HTMLElement | null;
      if (alvo && (alvo.isContentEditable || alvo.tagName === "TEXTAREA" || (alvo.tagName === "INPUT" && !["range", "checkbox", "radio", "button", "color"].includes((alvo as HTMLInputElement).type)))) return;
      const k = e.key.toLowerCase();
      if (k === "z" && !e.shiftKey) { e.preventDefault(); voltarPasso("desfazer"); }
      else if ((k === "z" && e.shiftKey) || k === "y") { e.preventDefault(); voltarPasso("refazer"); }
    };
    window.addEventListener("keydown", tecla);
    return () => window.removeEventListener("keydown", tecla);
  }, [voltarPasso]);

  // Sair da página com projeto aberto sempre pergunta, como nos apps: um link do site abre a
  // escolha "salvar e sair / sair sem salvar / continuar"; fechar a aba usa o aviso do navegador.
  const temConteudo = Boolean(projeto && (projeto.clipes.length || projeto.camadas?.length || projeto.textos.length || projeto.audios.length));
  useEffect(() => {
    if (!temConteudo) return;
    const avisar = (e: BeforeUnloadEvent) => { if (saindo.current) return; e.preventDefault(); e.returnValue = ""; };
    const clicar = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
      const link = (e.target as Element | null)?.closest?.("a[href]") as HTMLAnchorElement | null;
      if (!link || link.target === "_blank" || link.hasAttribute("download")) return;
      const destino = new URL(link.href, location.href);
      if (destino.origin !== location.origin || destino.pathname === location.pathname) return;
      e.preventDefault();
      setSaidaPara(destino.href);
      setConfirmarSaida(true);
    };
    window.addEventListener("beforeunload", avisar);
    document.addEventListener("click", clicar, true);
    return () => { window.removeEventListener("beforeunload", avisar); document.removeEventListener("click", clicar, true); };
  }, [temConteudo]);
  const sairDaPagina = () => { if (!saidaPara) return; saindo.current = true; location.assign(saidaPara); };

  const adicionarArquivos = async (lista: readonly File[], entrada?: PlayerTransfer) => {
    const midias = lista.filter((arquivo) => arquivo === entrada?.file && (entrada.kind === "video" || entrada.kind === "image") ||
      arquivo.type.startsWith("video/") || arquivo.type.startsWith("image/") || IMAGEM.test(arquivo.name));
    if (midias.length === 0) {
      setErro("Escolha vídeos ou fotos. Músicas entram pela aba Áudio.");
      return;
    }
    const novosArquivos = new Map<string, File>();
    const novasInfos: Record<string, Info> = {};
    const clipes: Clipe[] = [];
    for (const arquivo of midias) {
      const chave = novoId("a");
      novosArquivos.set(chave, arquivo);
      const entregue = arquivo === entrada?.file ? entrada : undefined;
      const foto = entregue?.kind ? entregue.kind === "image" : arquivo.type.startsWith("image/") || IMAGEM.test(arquivo.name);
      const duracao = foto ? null : await duracaoDaMidia(arquivo);
      novasInfos[chave] = { nome: arquivo.name, duracao };
      const intervalo = rangeWithinMedia(entregue?.range, duracao ?? 10);
      clipes.push(foto
        ? { id: novoId("c"), arquivo: chave, tipo: "imagem", duracao: 3, ajuste: "caber-desfocado" }
        : { id: novoId("c"), arquivo: chave, tipo: "video", inicio: (intervalo?.from ?? 0) / 1_000_000,
          fim: intervalo ? intervalo.to / 1_000_000 : duracao ?? 10, ajuste: "caber-desfocado", volume: 1 });
    }
    setArquivos((atuais) => new Map([...atuais, ...novosArquivos]));
    setInfos((atuais) => ({ ...atuais, ...novasInfos }));
    mudar((p) => ({ ...p, clipes: [...p.clipes, ...clipes] }));
  };

  const adicionarMusica = async (arquivo: File, entrada = 0, inteira = false, confirmada?: { duracao: number; openverse: NonNullable<AudioExtra["openverse"]> }) => {
    const chave = novoId("a");
    const duracao = confirmada?.duracao ?? (await duracaoDaMidia(arquivo)) ?? 30;
    setArquivos((atuais) => new Map(atuais).set(chave, arquivo));
    setInfos((atuais) => ({ ...atuais, [chave]: { nome: arquivo.name, duracao } }));
    const id = novoId("m");
    mudar((p) => ({
      ...p,
      audios: [...p.audios, { id, arquivo: chave, entrada, inicio: 0,
        fim: inteira ? duracao : Math.min(duracao, duracaoTotal(p) ? Math.max(0.001, duracaoTotal(p) - entrada) : duracao),
        volume: inteira ? 1 : 0.8, fadeEntrada: 0, fadeSaida: inteira ? 0 : Math.min(1, duracao),
        ...(confirmada ? { openverse: confirmada.openverse } : {}),
      }],
    }));
    setAberto(id);
  };

  const adicionarCamada = (arquivo: File) => {
    if (!projeto || !total) { setErro("Adicione uma imagem ou vídeo na aba Clipes antes."); return; }
    if ((projeto.camadas?.length ?? 0) >= 12) { setErro("Use até 12 camadas adicionais."); return; }
    const tipo = arquivo.type === "image/gif" || /\.gif$/i.test(arquivo.name) ? "gif" : arquivo.type.startsWith("video/") ? "video" : "imagem";
    const chave = novoId("a"), id = novoId("camada");
    setArquivos(atuais => new Map(atuais).set(chave, arquivo));
    mudar(p => ({ ...p, versao: VERSAO_DO_PROJETO, camadas: [...(p.camadas ?? []), {
      id, arquivo: chave, tipo, inicio: Math.min(instante, Math.max(0, total - .1)), fim: total,
      ordem: (p.camadas?.length ?? 0) + 1, transformacao: { escala: .5 },
    }] }));
    setAberto(id);
  };

  const mudarClipe = (id: string, m: (c: Clipe) => Clipe) => mudar((p) => ({ ...p, clipes: p.clipes.map((c) => (c.id === id ? m(c) : c)) }));
  const mudarTexto = (id: string, m: (t: Texto) => Texto) => mudar((p) => ({ ...p, textos: p.textos.map((t) => (t.id === id ? m(t) : t)) }));
  const mudarAudio = (id: string, m: (a: AudioExtra) => AudioExtra) => mudar((p) => ({ ...p, audios: p.audios.map((a) => (a.id === id ? m(a) : a)) }));

  const editarTrechoDeAudio = (audio: AudioExtra, dividir: boolean) => {
    const entrada = audio.entrada ?? 0;
    const fim = entrada + audio.fim - audio.inicio;
    const novo = novoId("m");
    if (dividir) {
      const corte = audio.inicio + instante - entrada;
      if (corte - audio.inicio < 0.05 || audio.fim - corte < 0.05) return;
      mudar((p) => ({ ...p, audios: p.audios.flatMap((a) => a.id === audio.id
        ? [{ ...a, fim: corte, fadeSaida: 0 }, { ...a, id: novo, inicio: corte, entrada: instante, fadeEntrada: 0 }]
        : [a]) }));
    } else {
      if (fim >= total) return;
      mudar((p) => ({ ...p, audios: [...p.audios, { ...audio, id: novo, entrada: fim, fim: Math.min(audio.fim, audio.inicio + total - fim) }] }));
    }
    setAberto(novo);
  };
  const moverClipe = (id: string, passo: number) =>
    mudar((p) => {
      const lista = [...p.clipes];
      const de = lista.findIndex((c) => c.id === id);
      const para = Math.max(0, Math.min(lista.length - 1, de + passo));
      if (de < 0 || de === para) return p;
      lista.splice(para, 0, lista.splice(de, 1)[0]);
      return { ...p, clipes: lista };
    });

  const adicionarTexto = () => {
    const id = novoId("t");
    const inicio = Math.min(instante, Math.max(0, total - 0.5));
    mudar((p) => ({
      ...p,
      textos: [...p.textos, { id, texto: "Seu texto aqui", inicio, fim: Math.min(total || 3, inicio + 3), x: 0.5, y: 0.15, tamanho: 0.06, cor: "#FFFFFF", contorno: "#000000", caixa: null, fonte: "anton" }],
    }));
    setAberto(id);
  };

  const abrirSalvo = async (p: Projeto, midias: ReadonlyMap<string,File>) => {
    const novasInfos: Record<string,Info> = {};
    for(const [ref,f] of midias) novasInfos[ref]={nome:f.name,duracao:IMAGEM.test(f.name)?null:await duracaoDaMidia(f).catch(()=>null)};
    setTocando(false);setProjeto(p);setArquivos(midias);setInfos(novasInfos);setInstante(0);setResultado(null);setErro(null);setEtapa("editor");zerarHistorico();
  };

  // Abre projeto sincronizado via SLT Cloud (?projeto=<id>) quando presente na URL
  useEffect(() => {
    if (typeof window === "undefined") return;
    const pid = new URLSearchParams(window.location.search).get("projeto");
    if (!pid) return;
    let cancelado = false;
    void loadVideoProjectFromOpfs(pid).then(async (loaded) => {
      if (cancelado || !loaded) return;
      cloudProjectId.current = pid;
      await abrirSalvo(loaded.projeto, loaded.arquivos);
    });
    return () => { cancelado = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Persiste rascunho no OPFS para backup e sincronização automática pelo SLT Cloud
  useEffect(() => {
    if (!projeto) return;
    const temConteudo = projeto.clipes.length > 0 || (projeto.camadas?.length ?? 0) > 0 || projeto.textos.length > 0 || projeto.audios.length > 0;
    if (!temConteudo) return;
    if (!cloudProjectId.current) {
      cloudProjectId.current = `video-${crypto.randomUUID()}`;
    }
    const id = cloudProjectId.current;
    const timer = window.setTimeout(() => {
      void saveVideoProjectToOpfs(id, projeto, arquivos).catch(() => false);
    }, 1500);
    return () => window.clearTimeout(timer);
  }, [projeto, arquivos]);
  const projetos = <ProjetosDoEstudio projeto={projeto} arquivos={arquivos} instante={instante} mudar={mudar} abrir={abrirSalvo} ocupado={!!andamento}/>;

  const comecarDeNovo = (forcar = false) => {
    if (!forcar && projeto?.clipes.length && !window.confirm(sujo
      ? "Começar outro projeto? As mudanças deste ainda não foram exportadas nem salvas e serão descartadas (os arquivos originais continuam no seu computador)."
      : "Começar outro projeto? Este será descartado (os arquivos originais continuam no seu computador).")) return;
    zerarHistorico();
    setProjeto(null);
    setArquivos(new Map());
    setInfos({});
    setInstante(0);
    setResultado(null);
    setVerResultado(false);
    setEtapa("destino");
  };

  // O arquivo .sltstudio leva as mídias e reabre no site, no Windows e no Android.
  const salvarProjetoComMidias = async (): Promise<boolean> => {
    if (!projeto) return false;
    setSalvandoProjeto(true);
    setErro(null);
    try {
      const blob = await salvarProjeto(projeto, arquivos);
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `projeto-${new Date().toISOString().replace(/[:.]/g, "-")}.sltstudio`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 60000);
      return true;
    } catch (falha) {
      setErro(falha instanceof Error ? falha.message : "Não foi possível salvar o projeto.");
      return false;
    } finally {
      setSalvandoProjeto(false);
    }
  };

  const salvarESair = async () => {
    if (await salvarProjetoComMidias()) {
      setConfirmarSaida(false);
      comecarDeNovo(true);
      sairDaPagina();
    }
  };

  // ==================== exportar ====================

  const { plano, pro } = usePlano();
  const { rodando: dublando, dublar, cancelar: cancelarDublagem } = useDublagemDeClipe(pro ? "pro" : "gratis", (original, dublado) => {
    const antigas = new Set([...arquivos].filter(([, f]) => f === original).map(([chave]) => chave));
    if (!atual.current?.clipes.some((c) => antigas.has(c.arquivo))) return;
    const chave = novoId("a");
    setArquivos((atuais) => new Map(atuais).set(chave, dublado));
    setInfos((atuais) => ({ ...atuais, [chave]: { nome: dublado.name, duracao: atuais[[...antigas][0]]?.duracao ?? null } }));
    mudar((p) => ({ ...p, clipes: p.clipes.map((c) => (antigas.has(c.arquivo) ? { ...c, arquivo: chave } : c)) }));
  }, setErro, setBloqueio);
  const { cliente, ligado, apresentacao } = usePlugin();
  const [modeloLegendas,setModeloLegendas]=useState("base");
  const gerarLegendas=async()=>{
    if(!projeto || !ligado) return;
    if(projeto.versao>=4&&(apresentacao?.versaoDoEstudio??1)<4) {setErro("Atualize o plugin para usar projetos da Etapa 3 e gerar suas legendas.");return;}
    const original=projeto;
    const trava=conferirEstudio({...projeto,saida:"texto"},pro?"pro":plano,{exportacoesHoje:usoDeHoje("estudio"),transcricaoRestante:restanteHoje(plano,"transcricao")});
    if(trava) {setBloqueio(trava);return;}
    let cancelado=false;let id="";
    setErro(null);setTocando(false);
    const cancelar=()=>{cancelado=true;if(id) void cliente.cancelar(id);};
    setAndamento({etapa:"Gerando legendas",fracao:0,restante:null,cancelar});
    try {
      const pedido=pedidoParaOPlugin({...projeto,saida:"texto"},arquivos,modeloLegendas);
      pedido.opcoes.TranscriptionFormat="srt";
      const trabalho=await cliente.converterArquivos(pedido.arquivos,pedido.opcoes,"legendas");id=trabalho.id;
      if(cancelado) await cliente.cancelar(id);
      const final=await new Promise<typeof trabalho>(resolve=>{const parar=cliente.acompanhar(id,atual=>{
        setAndamento({etapa:"Gerando legendas",fracao:atual.progresso??0,restante:null,cancelar});
        if(atual.encerrado) {parar();resolve(atual);}
      });});
      if(cancelado) throw new ExportacaoCancelada();if(final.erro) throw new Error(final.erro);
      if(!final.arquivos.length || !final.arquivos[0].nome.toLowerCase().endsWith(".srt")) throw new Error("Atualize o plugin para gerar legendas temporizadas.");
      const resposta=await fetch(cliente.enderecoDoArquivo(final.id,final.arquivos[0].indice,final.chaveDoArquivo));
      if(!resposta.ok) throw new Error("Não foi possível ler as legendas do plugin.");
      const textos=textosDaLegenda(await resposta.text(),duracaoTotal(original));
      mudar(p=>p===original?({...p,textos:[...p.textos.filter(t=>!t.id.startsWith("legenda-")),...textos]}):p);
      if(!pro) registrarUso("transcricao",Math.ceil(duracaoTotal(original)/60));
    } catch(e) {if(!(e instanceof ExportacaoCancelada)) setErro(e instanceof Error?e.message:String(e));}
    finally {setAndamento(null);}
  };

  const exportar = async (forcarNavegador = false) => {
    if (!projeto) return;
    setErro(null);
    setBloqueio(null);
    setResultado(null);
    const peloPlugin = !forcarNavegador && ligado && (projeto.saida === "texto" || !cabeNoNavegador(projeto));
    if(peloPlugin&&projeto.versao>=4&&(apresentacao?.versaoDoEstudio??1)<4) {setErro("Atualize o plugin para exportar projetos da Etapa 3.");return;}
    const comEfeitos=[...projeto.clipes,...(projeto.camadas??[]),...projeto.textos].some(m=>temEfeitos(m.transformacao));
    if(peloPlugin&&comEfeitos&&(apresentacao?.versaoDoEstudio??1)<5) {setErro("Atualize o plugin para exportar projetos com efeitos.");return;}
    const travou = conferirEstudio(projeto, pro ? "pro" : plano, { exportacoesHoje: usoDeHoje("estudio"), transcricaoRestante: restanteHoje(plano, "transcricao") });
    if (travou) {
      setBloqueio(travou);
      return;
    }
    let cancelado = false;
    const comeco = performance.now();
    const cancelar = () => {
      cancelado = true;
    };
    const nivel = qualidadePorId(qualidade);
    const estimativa = peloPlugin ? tempoEstimado(projeto, nivel, VELOCIDADE_PADRAO) : tempoEstimado(projeto, nivel, velocidade, true);
    let ultimo = "";
    // Uma atualização por ponto percentual (a exportação avisa a cada quadro).
    const atualizar = (etapaAtual: string, fracao: number) => {
      const porcento = Math.floor(Math.max(0, Math.min(1, fracao)) * 100);
      const chave = `${etapaAtual}|${porcento}`;
      if (chave === ultimo) return;
      ultimo = chave;
      const passados = (performance.now() - comeco) / 1000;
      // Até 3% vale a estimativa; depois, o próprio andamento diz quanto falta.
      setAndamento({ etapa: etapaAtual, fracao, restante: fracao > 0.03 ? (passados * (1 - fracao)) / fracao : Math.max(1, estimativa - passados), cancelar });
    };
    atualizar(peloPlugin ? "Enviando ao plugin" : "Preparando", 0);

    try {
      if (peloPlugin) {
        const pedido = pedidoParaOPlugin(projeto, arquivos, "base", nivel);
        const trabalho = await cliente.converterArquivos(pedido.arquivos, pedido.opcoes, `estudio-${projeto.destino}`);
        const final = await new Promise<typeof trabalho>((resolva) => {
          const parar = cliente.acompanhar(trabalho.id, (atual) => {
            if (cancelado && !atual.encerrado) {
              void cliente.cancelar(trabalho.id);
            }
            atualizar(atual.etapa || "Montando no plugin", atual.progresso ?? 0);
            if (atual.encerrado) {
              parar();
              resolva(atual);
            }
          });
        });
        if (final.erro) throw new Error(final.erro);
        if (cancelado || final.arquivos.length === 0) throw new ExportacaoCancelada();
        if (!pro) registrarUso(projeto.saida === "texto" ? "transcricao" : "estudio", projeto.saida === "texto" ? Math.ceil(total / 60) : 1);
        const arquivo = final.arquivos[0];
        setResultado({ nome: arquivo.nome, url: cliente.enderecoDoArquivo(final.id, arquivo.indice, final.chaveDoArquivo), bytes: arquivo.bytes, doPlugin: true });
        setVerResultado(true);
        setSujo(false);
      } else {
        const pronto: Exportado = await exportarNoNavegador(projeto, arquivos, atualizar, () => cancelado, nivel);
        // Aprende a velocidade deste navegador para as próximas estimativas.
        const feito = aplicarQualidade(projeto, nivel), segundos = (performance.now() - comeco) / 1000;
        const quadros = duracaoTotal(feito) * feito.fps, megapixels = feito.largura * feito.altura / 1e6;
        if ((feito.saida === "video" || feito.saida === "gif") && quadros >= 30 && !quadrosRecortados(feito)) {
          const nova = aprenderVelocidade(velocidade, (segundos / quadros - SEGUNDOS_POR_QUADRO) / (megapixels * pesoDaComposicao(feito) * nivel.custo), null);
          setVelocidade(nova);
          guardarVelocidade(nova);
        }
        if (!pro) registrarUso("estudio");
        const arquivo = new File([pronto.bytes], pronto.nome, { type: pronto.mime });
        const url = URL.createObjectURL(arquivo);
        setResultado({ nome: pronto.nome, url, bytes: arquivo.size, doPlugin: false, arquivo });
        setVerResultado(true);
        setSujo(false);
      }
    } catch (falha) {
      if (!(falha instanceof ExportacaoCancelada)) setErro(falha instanceof Error ? falha.message : String(falha));
    } finally {
      setAndamento(null);
    }
  };

  // ==================== telas ====================

  if (etapa === "destino" || !projeto) {
    return (
      <main className="estudio">
        {projetos}
        {entradaDoPlayer && <p className="estudio__dica" role="status"><TextoDaInterface mensagem="Arquivo do SLT Player" /> · {entradaDoPlayer.file.name}</p>}
        {!pro && <p className="estudio__dica"><TextoDaInterface mensagem={"Grátis: 3 exportações por dia · projetos até 1 min"} /> · <a href="/precos?origem=estudio"><TextoDaInterface mensagem={"Pro sem limite"} /></a></p>}
        <EscolhaDoDestino
          atual={projeto?.destino ?? null}
          voltar={projeto ? () => setEtapa("editor") : null}
          escolher={escolherDestino}
          personalizado={personalizado}
          mudarPersonalizado={setPersonalizado}
        />
      </main>
    );
  }

  if (etapa === "saida") {
    return (
      <main className="estudio">
        <section className="estudio__assistente" aria-labelledby="saida-titulo">
          <button type="button" className="estudio__voltar" onClick={() => setEtapa("destino")}><TextoDaInterface mensagem={"← Voltar"} /></button>
          <h1 id="saida-titulo"><TextoDaInterface mensagem={"O que você quer no fim?"} /></h1>
          <p className="estudio__dica"><TextoDaInterface mensagem={"Dá para trocar depois, na aba Exportar."} /></p>
          <div className="estudio__saidas">
            {SAIDAS.map((saida) => (
              <button key={saida.id} type="button" className={`estudio__cartao${projeto.saida === saida.id ? " estudio__cartao--ativo" : ""}`} onClick={() => escolherSaida(saida.id)}>
                <strong><TextoDaInterface mensagem={saida.titulo} /> · {saida.extensao.toUpperCase()}</strong>
                <span><TextoDaInterface mensagem={saida.descricao} />{(saida.id === "texto" ? <TextoDaInterface mensagem={" Pelo plugin."} /> : "")}</span>
              </button>
            ))}
          </div>
        </section>
      </main>
    );
  }

  // ==================== arrastar na prévia ====================

  const quadro: Medidas = { largura: projeto.largura, altura: projeto.altura, quadroW: projeto.largura, quadroH: projeto.altura };
  const medidasDaCamada = (ref: string): Medidas | null =>
    medidas[ref] ? { ...medidas[ref], quadroW: projeto.largura, quadroH: projeto.altura } : null;
  const referenciasDe = (id: string): Caixa[] => camadasNoTempo(projeto, instante)
    .filter((c) => c.id !== id && c.visivel !== false)
    .flatMap((c) => { const m = medidasDaCamada(c.arquivo); const caixa = m && caixaDaCamada(m, c.transformacao); return caixa ? [caixa] : []; });
  // O arrasto e a roda leem a transformação do projeto mais recente (a que `mudar` recebe), não a
  // desta renderização: vários eventos podem chegar antes de a tela redesenhar.
  const alvoDe = (ler: (p: Projeto) => Partial<Transformacao> | undefined, m: Medidas | null, refs: Caixa[],
    gravar: (p: Projeto, t: Partial<Transformacao>) => Projeto): Alvo => ({
    comecar: () => {
      let inicial: Transformacao | null = null;
      return (dx, dy) => {
        let guias: Guia[] = [];
        mudar((p) => {
          inicial ??= { ...TRANSFORMACAO_PADRAO, ...ler(p) };
          const r = alinharCamada({ ...inicial, x: inicial.x + dx, y: inicial.y + dy }, m, refs);
          guias = r.guias;
          return gravar(p, mudarBaseDaAnimacao(inicial, r.transformacao));
        });
        mostrarGuias(guias, true);
      };
    },
    zoom: (fator) => mudar((p) => {
      const t = { ...TRANSFORMACAO_PADRAO, ...ler(p) };
      return gravar(p, mudarBaseDaAnimacao(t, { ...t, escala: Math.max(0.05, Math.min(6, t.escala * fator)) }));
    }),
  });
  const alvoDoTexto = (id: string): Alvo => ({
    comecar: () => {
      let inicial: { x: number; y: number } | null = null;
      return (dx, dy) => {
        const guias: Guia[] = [];
        mudar((p) => {
          const achado = p.textos.find((t) => t.id === id);
          inicial ??= { x: achado?.x ?? 0.5, y: achado?.y ?? 0.5 };
          let x = Math.max(0, Math.min(1, inicial.x + dx)), y = Math.max(0, Math.min(1, inicial.y + dy));
          if (Math.abs(x - 0.5) <= TOLERANCIA) { x = 0.5; guias.push({ vertical: true, posicao: 0.5, tipo: "centro" }); }
          if (Math.abs(y - 0.5) <= TOLERANCIA) { y = 0.5; guias.push({ vertical: false, posicao: 0.5, tipo: "centro" }); }
          return { ...p, textos: p.textos.map((t) => (t.id === id ? { ...t, x, y } : t)) };
        });
        mostrarGuias(guias, true);
      };
    },
    zoom: (fator) => mudarTexto(id, (t) => ({ ...t, tamanho: Math.max(0.03, Math.min(0.16, t.tamanho * fator)) })),
  });
  const clipeAberto = aba === "clipes" ? projeto.clipes.find((c) => c.id === aberto) : undefined;
  const camadaAberta = aba === "camadas" ? projeto.camadas?.find((c) => c.id === aberto) : undefined;
  const textoAberto = aba === "textos" ? projeto.textos.find((t) => t.id === aberto) : undefined;
  const alvo: Alvo | null = clipeAberto
    ? alvoDe((p) => p.clipes.find((c) => c.id === clipeAberto.id)?.transformacao, quadro, [],
      (p, t) => ({ ...p, clipes: p.clipes.map((c) => (c.id === clipeAberto.id ? { ...c, transformacao: t } : c)) }))
    : camadaAberta
      ? alvoDe((p) => p.camadas?.find((c) => c.id === camadaAberta.id)?.transformacao, medidasDaCamada(camadaAberta.arquivo), referenciasDe(camadaAberta.id),
        (p, t) => ({ ...p, camadas: p.camadas?.map((c) => (c.id === camadaAberta.id ? { ...c, transformacao: t } : c)) }))
      : textoAberto ? alvoDoTexto(textoAberto.id) : null;

  const preset = presetPorId(projeto.destino);
  return (
    <main className="estudio estudio--editor">
      <div className="estudio__topo">
        <div>
          <AtributosTraduzidos atributos={["title"]}><button type="button" className="estudio__titulo" onClick={() => setEtapa("destino")} title="Trocar o destino">
            {(preset && preset.id !== "personalizado" ? <>{preset.rede} · <TextoDaInterface mensagem={preset.nome} /></> : <TextoDaInterface mensagem={"Personalizado"} />)}
            <small>{projeto.largura}×{projeto.altura}<TextoDaInterface mensagem={" · trocar"} /></small>
          </button></AtributosTraduzidos>
        </div>
        <div className="estudio__linha">
          <AtributosTraduzidos atributos={["title"]}><button type="button" className="button" onClick={() => voltarPasso("desfazer")} disabled={!passos.desfazer} title="Desfazer (Ctrl+Z)"><TextoDaInterface mensagem={"↶ Desfazer"} /></button></AtributosTraduzidos>
          <AtributosTraduzidos atributos={["title"]}><button type="button" className="button" onClick={() => voltarPasso("refazer")} disabled={!passos.refazer} title="Refazer (Ctrl+Shift+Z)"><TextoDaInterface mensagem={"↷ Refazer"} /></button></AtributosTraduzidos>
          <div className="estudio__menu">
            <button type="button" className="button" disabled={!temConteudo || salvandoProjeto} onClick={() => setMenuSalvar((v) => !v)}>
              {(salvandoProjeto ? <TextoDaInterface mensagem={"Preparando projeto…"} /> : <TextoDaInterface mensagem={"Salvar ▾"} />)}
            </button>
            {menuSalvar && (
              <div className="estudio__menu-lista" role="menu">
                <button type="button" role="menuitem" onClick={() => { setMenuSalvar(false); void salvarProjetoComMidias(); }}><TextoDaInterface mensagem={"Salvar projeto com mídias"} /></button>
                <button type="button" role="menuitem" onClick={() => { setMenuSalvar(false); setAba("exportar"); }}><TextoDaInterface mensagem={"Exportar "} />{saidaPorId(projeto.saida)?.titulo.toLowerCase() ?? "vídeo"}…</button>
              </div>
            )}
          </div>
          <button type="button" className="button" onClick={() => comecarDeNovo()}><TextoDaInterface mensagem={"Novo projeto"} /></button>
          <AtributosTraduzidos atributos={["title","aria-label"]}><button type="button" className="button" title="Fechar ou salvar o projeto" aria-label="Fechar ou salvar o projeto" onClick={() => { setSaidaPara(null); setConfirmarSaida(true); }}>✕</button></AtributosTraduzidos>
        </div>
      </div>

      {projetos}
      <LinhaDoTempo projeto={projeto} instante={instante} irPara={setInstante} selecionar={(id,tipo)=>{setAberto(id);setAba(tipo);}} moverAudio={(id,entrada)=>mudarAudio(id,(a)=>({...a,entrada}))} />
      <div className="estudio__grade">
        <Previa
          projeto={projeto}
          arquivos={arquivos}
          instante={instante}
          tocando={tocando}
          irPara={setInstante}
          tocar={setTocando}
          aoSoltar={adicionarArquivos}
          alvo={alvo}
        />

        <AtributosTraduzidos atributos={["aria-label"]}><section className="estudio__painel" aria-label="Edição">
          <div className="estudio__abas" role="tablist">
            {([["clipes", "Clipes"], ["camadas", "Camadas"], ["textos", "Textos e emoji"], ["audio", "Áudio"], ["exportar", "Exportar"]] as const).map(([id, rotulo]) => (
              <button key={id} type="button" role="tab" aria-selected={aba === id} className={`estudio__aba${aba === id ? " estudio__aba--ativa" : ""}`} onClick={() => setAba(id)}>
                <TextoDaInterface mensagem={rotulo} />
              </button>
            ))}
          </div>

          {aba === "clipes" && (
            <div className="estudio__lista">
              <EscolherArquivos rotulo="Adicionar vídeos ou fotos" aceita="video/*,image/*" multiplos aoEscolher={adicionarArquivos} />
              {entradaDoPlayer && <button type="button" className="button" onClick={() => {
                setEntradaDoPlayer(undefined);
                void adicionarArquivos([entradaDoPlayer.file], entradaDoPlayer);
              }}><TextoDaInterface mensagem="Adicionar arquivo do SLT Player" /> · {entradaDoPlayer.file.name}</button>}
              {projeto.clipes.length === 0 && <p className="estudio__dica"><TextoDaInterface mensagem={"Os clipes tocam um depois do outro, na ordem da lista. Também dá para arrastar arquivos para a prévia."} /></p>}
              {projeto.clipes.map((clipe, indice) => (
                <CartaoDoClipe
                  key={clipe.id}
                  clipe={clipe}
                  indice={indice}
                  quantidade={projeto.clipes.length}
                  info={infos[clipe.arquivo]}
                  dublagem={clipe.tipo === "video" && <DublarClipe arquivo={arquivos.get(clipe.arquivo)} ocupado={dublando !== null} dublar={(arquivo, opcoes) => void dublar(arquivo, opcoes)} />}
                  aberto={aberto === clipe.id}
                  abrir={() => setAberto(aberto === clipe.id ? null : clipe.id)}
                  mudar={(m) => mudarClipe(clipe.id, m)}
                  mover={(passo) => moverClipe(clipe.id, passo)}
                  dividir={() => { try { mudar(p => dividirClipe(p, clipe.id, instante, novoId("clipe"))); } catch (e) { setErro(e instanceof Error ? e.message : "Não foi possível dividir o clipe."); } }}
                  fps={projeto.fps}
                  quadro={quadro}
                  remover={() => mudar((p) => ({ ...p, clipes: p.clipes.filter((c) => c.id !== clipe.id) }))}
                />
              ))}
            </div>
          )}

          {aba === "textos" && (
            <div className="estudio__lista">
              <button type="button" className="button button--primary estudio__largo" onClick={adicionarTexto} disabled={projeto.clipes.length === 0}><TextoDaInterface mensagem={"Adicionar texto"} /></button>
              {projeto.clipes.length === 0 && <p className="estudio__dica"><TextoDaInterface mensagem={"Adicione um vídeo ou foto antes: o texto aparece por cima deles."} /></p>}
              <p className="estudio__dica"><TextoDaInterface mensagem={"Gere a legenda do áudio final. Após mudar cortes, velocidade ou transições, gere novamente; revise os textos antes de exportar."} /></p>
              <label className="estudio__campo"><TextoDaInterface mensagem={"Modelo para legendar"} /><select value={modeloLegendas} onChange={e=>setModeloLegendas(e.target.value)}>{["tiny","base","small","medium"].map(m=><option key={m} value={m}>{m}</option>)}</select></label>
              <button type="button" className="button" disabled={!ligado || !!andamento || !projeto.clipes.length} onClick={()=>void gerarLegendas()}><TextoDaInterface mensagem={"Gerar legendas automáticas"} /></button>
              {!ligado && <p><TextoDaInterface mensagem={"As legendas automáticas usam o Whisper do plugin para Windows. Conecte o plugin para gerar."} /></p>}
              <label className="estudio__campo"><TextoDaInterface mensagem={"Estilo de todas as legendas"} /><select defaultValue="" onChange={e=>{const estilo=e.target.value;mudar(p=>({...p,textos:p.textos.map(t=>t.id.startsWith("legenda-")?{...t,cor:estilo==="amarela"?"#FFD54A":"#FFFFFF",contorno:"#000000",caixa:estilo==="caixa"?"#000000B3":null}:t)}));}}><option value="" disabled><TextoDaInterface mensagem={"Escolher estilo"} /></option><option value="branca"><TextoDaInterface mensagem={"Branca com contorno"} /></option><option value="amarela"><TextoDaInterface mensagem={"Amarela com contorno"} /></option><option value="caixa"><TextoDaInterface mensagem={"Branca com caixa"} /></option></select></label>
              {projeto.textos.map((texto) => (
                <CartaoDoTexto
                  key={texto.id}
                  texto={texto}
                  total={total}
                  instante={instante}
                  aberto={aberto === texto.id}
                  abrir={() => setAberto(aberto === texto.id ? null : texto.id)}
                  mudar={(m) => mudarTexto(texto.id, m)}
                  quadro={quadro}
                  remover={() => mudar((p) => ({ ...p, textos: p.textos.filter((t) => t.id !== texto.id) }))}
                />
              ))}
            </div>
          )}

          {aba === "camadas" && <PainelDeCamadas instante={instante} projeto={projeto} nomes={arquivos} mudar={mudar} importar={adicionarCamada}
            medidas={medidas} aberta={aberto} abrir={setAberto} />}

          {aba === "audio" && (
            <div className="estudio__lista">
              <NarracaoDoEstudio projeto={projeto} instante={instante} desabilitado={!!andamento||!projeto.clipes.length} adicionar={(f,entrada)=>adicionarMusica(f,entrada,true)} />
              <BibliotecaOpenverse podeAdicionar={!andamento} pararEstudio={() => setTocando(false)}
                adicionar={(arquivo, duracao, openverse) => void adicionarMusica(arquivo, Math.max(0, Math.min(instante, total - 1 / projeto.fps)), false, { duracao, openverse })} />
              <EscolherArquivos rotulo="Adicionar música ou áudio" aceita="audio/*,video/*" aoEscolher={(lista) => lista[0] && void adicionarMusica(lista[0])} />
              {projeto.audios.length === 0 && <p className="estudio__dica"><TextoDaInterface mensagem={"A música toca por cima do som dos vídeos. Escolha o trecho, onde ela entra, o volume e o fade."} /></p>}
              {projeto.audios.some((audio) => audio.openverse) && <button type="button" className="button button--ghost" onClick={() => {
                const faixas = [...new Map(projeto.audios.flatMap((a) => a.openverse ? [[a.openverse.id, a.openverse] as const] : [])).values()];
                const blob = new Blob([JSON.stringify({ faixas, fonte: "Openverse", endosso: false }, null, 2)], { type: "application/json" });
                const url = URL.createObjectURL(blob);
                const link = document.createElement("a");
                link.href = url;
                link.download = "creditos-openverse.json";
                link.click();
                setTimeout(() => URL.revokeObjectURL(url), 1000);
              }}><TextoDaInterface mensagem={"Baixar créditos do Openverse"} /></button>}
              {projeto.audios.map((audio) => (
                <CartaoDoAudio
                  key={audio.id}
                  audio={audio}
                  info={infos[audio.arquivo]}
                  total={total}
                  aberto={aberto === audio.id}
                  abrir={() => setAberto(aberto === audio.id ? null : audio.id)}
                  mudar={(m) => mudarAudio(audio.id, m)}
                  instante={instante}
                  editarTrecho={(dividir) => editarTrechoDeAudio(audio, dividir)}
                  remover={() => mudar((p) => ({ ...p, audios: p.audios.filter((a) => a.id !== audio.id) }))}
                />
              ))}
            </div>
          )}

          {aba === "exportar" && (
            <PainelDeExportar
              projeto={projeto}
              instante={instante}
              ligado={ligado}
              mudar={mudar}
              exportar={exportar}
              ocupado={andamento !== null}
              pro={pro}
              qualidade={qualidade}
              escolherQualidade={setQualidade}
              velocidade={velocidade}
            />
          )}

          {dublando && (
            <div className="estudio__resultado" role="status">
              <strong><TextoDaInterface mensagem={"Dublando em segundo plano: pode continuar editando."} /></strong>
              <span><AndamentoNoIdioma mensagem={dublando.andamento.etapa} /> · <AndamentoNoIdioma mensagem={dublando.andamento.texto} /></span>
              <progress max={1} value={dublando.andamento.fracao} />
              <button type="button" className="button" onClick={cancelarDublagem}><TextoDaInterface mensagem={"Cancelar a dublagem"} /></button>
            </div>
          )}
          {bloqueio && <Paywall bloqueio={bloqueio} />}
          {erro && <p className="estudio__erro" role="alert"><TextoDaInterface mensagem={erro} /></p>}
          {resultado && !verResultado && (
            <div className="estudio__resultado">
              <strong><TextoDaInterface mensagem={"Pronto"} /></strong>
              <span>{resultado.nome} · {(resultado.bytes / 1_048_576).toFixed(1).replace(".", ",")}<TextoDaInterface mensagem={" MB"} /></span>
              <div className="estudio__linha">
                <button type="button" className="button button--primary" onClick={() => setVerResultado(true)}><TextoDaInterface mensagem={"Ver o resultado de novo"} /></button>
                <a className="button" href={resultado.url} download={resultado.nome}><TextoDaInterface mensagem={"Baixar"} /></a>
                {resultado.doPlugin && <button type="button" className="button" onClick={() => void cliente.abrirPasta()}><TextoDaInterface mensagem={"Abrir a pasta"} /></button>}
              </div>
            </div>
          )}
        </section></AtributosTraduzidos>
      </div>

      {andamento && <DialogoDeAndamento andamento={andamento} />}
      {resultado && verResultado && (
        <ResultadoFinal
          resultado={resultado}
          preset={preset}
          abrirPasta={resultado.doPlugin ? () => void cliente.abrirPasta() : undefined}
          fechar={() => setVerResultado(false)}
        />
      )}
      {confirmarSaida && (
        <AtributosTraduzidos atributos={["aria-label"]}><div className="estudio__andamento" role="dialog" aria-modal="true" aria-label="Fechar ou salvar o projeto">
          <div>
            <h3><TextoDaInterface mensagem={"O que fazer com o projeto?"} /></h3>
            <span>{(saidaPara ? <TextoDaInterface mensagem={"Salve uma cópia portátil, com as mídias, antes de sair desta página. Sem salvar, o projeto atual é descartado."} /> : <TextoDaInterface mensagem={"Salve uma cópia portátil antes de sair, descarte o projeto atual ou comece outro sem salvar."} />)}</span>
            <button type="button" className="button button--primary" disabled={salvandoProjeto || !temConteudo} onClick={() => void salvarESair()}>
              {(salvandoProjeto ? <TextoDaInterface mensagem={"Preparando projeto…"} /> : <TextoDaInterface mensagem={"Salvar projeto e sair"} />)}
            </button>
            <button type="button" className="button" onClick={() => { setConfirmarSaida(false); comecarDeNovo(true); sairDaPagina(); }}><TextoDaInterface mensagem={"Sair sem salvar"} /></button>
            {!saidaPara && <button type="button" className="button" onClick={() => { setConfirmarSaida(false); comecarDeNovo(true); }}><TextoDaInterface mensagem={"Começar um novo sem salvar"} /></button>}
            <button type="button" className="button" onClick={() => { setConfirmarSaida(false); setSaidaPara(null); }}>{(saidaPara ? <TextoDaInterface mensagem={"Continuar editando"} /> : <TextoDaInterface mensagem={"Cancelar"} />)}</button>
          </div>
        </div></AtributosTraduzidos>
      )}
    </main>
  );
}

// ==================== assistente ====================

function EscolhaDoDestino({
  atual,
  voltar,
  escolher,
  personalizado,
  mudarPersonalizado,
}: {
  atual: string | null;
  voltar: (() => void) | null;
  escolher: (preset: Preset, largura?: number, altura?: number) => void;
  personalizado: { largura: string; altura: string };
  mudarPersonalizado: (valor: { largura: string; altura: string }) => void;
}) {
  const grupos = useMemo(() => {
    const mapa = new Map<string, Preset[]>();
    for (const preset of PRESETS) if (preset.id !== "personalizado") mapa.set(preset.rede, [...(mapa.get(preset.rede) ?? []), preset]);
    return [...mapa.entries()];
  }, []);
  const largura = Number(personalizado.largura);
  const altura = Number(personalizado.altura);
  const valido = largura >= 16 && largura <= 4096 && altura >= 16 && altura <= 4096;
  return (
    <section className="estudio__assistente" aria-labelledby="destino-titulo">
      {voltar && <button type="button" className="estudio__voltar" onClick={voltar}><TextoDaInterface mensagem={"← Voltar ao editor"} /></button>}
      {!voltar && <OsTresEstudios atual="video" />}
      <span className="estudio__selo"><TextoDaInterface mensagem={"Estúdio de Vídeo"} /></span>
      <h1 id="destino-titulo"><TextoDaInterface mensagem={"Para onde é?"} /></h1>
      <p className="estudio__dica"><TextoDaInterface mensagem={"Escolha a rede e o formato: o estúdio ajusta o tamanho do quadro e avisa se passar do tempo que ela costuma aceitar. Nada é enviado para a internet."} /></p>
      {grupos.map(([rede, lista]) => (
        <div key={rede} className="estudio__rede">
          <h2>{rede}</h2>
          <div className="estudio__presets">
            {lista.map((preset) => (
              <button key={preset.id} type="button" className={`estudio__preset${atual === preset.id ? " estudio__cartao--ativo" : ""}`} onClick={() => escolher(preset)}>
                <span className="estudio__formato" style={{ aspectRatio: `${preset.largura} / ${preset.altura}` }} aria-hidden="true" />
                <span>
                  <strong><TextoDaInterface mensagem={preset.nome} /></strong>
                  <small>{preset.largura}×{preset.altura}{(preset.duracaoMaxima ? <TextoDaInterface mensagem={" · até {0}"} partes={[String(duracaoLegivel(preset.duracaoMaxima))]} /> : "")}</small>
                </span>
              </button>
            ))}
          </div>
        </div>
      ))}
      <div className="estudio__rede">
        <h2><TextoDaInterface mensagem={"Tamanho personalizado"} /></h2>
        <div className="estudio__linha">
          <label className="estudio__campo"><TextoDaInterface mensagem={"Largura (px)"} /><input inputMode="numeric" value={personalizado.largura} onChange={(e) => mudarPersonalizado({ ...personalizado, largura: e.target.value.replace(/\D/g, "").slice(0, 4) })} />
          </label>
          <label className="estudio__campo"><TextoDaInterface mensagem={"Altura (px)"} /><input inputMode="numeric" value={personalizado.altura} onChange={(e) => mudarPersonalizado({ ...personalizado, altura: e.target.value.replace(/\D/g, "").slice(0, 4) })} />
          </label>
          <button type="button" className="button" disabled={!valido} onClick={() => escolher(presetPorId("personalizado")!, largura, altura)}><TextoDaInterface mensagem={"Usar este tamanho"} /></button>
        </div>
      </div>
      <p className="estudio__dica"><TextoDaInterface mensagem={NOTA_DOS_PRESETS} /></p>
    </section>
  );
}

// ==================== prévia ====================

function Previa({
  projeto,
  arquivos,
  instante,
  tocando,
  irPara,
  tocar,
  aoSoltar,
  alvo,
}: {
  projeto: Projeto;
  arquivos: ReadonlyMap<string, File>;
  instante: number;
  tocando: boolean;
  irPara: (t: number) => void;
  tocar: (sim: boolean) => void;
  aoSoltar: (arquivos: File[]) => void;
  alvo: Alvo | null;
}) {
  const tela = useRef<HTMLCanvasElement>(null);
  const guias = useGuiasNaTela();
  const arrasto = useRef<{ x: number; y: number; mover: (dx: number, dy: number) => void } | null>(null);
  const [arrastando, setArrastando] = useState(false);
  const ativo = tocando ? null : alvo;

  // A roda do mouse (ou a pinça do touchpad) muda o tamanho do que está selecionado. O ouvinte
  // não é passivo para poder impedir a rolagem da página.
  useEffect(() => {
    const canvas = tela.current, zoom = ativo?.zoom;
    if (!canvas || !zoom) return;
    const roda = (e: WheelEvent) => {
      e.preventDefault();
      zoom(Math.exp(-e.deltaY * (e.ctrlKey ? 0.01 : 0.0015)));
    };
    canvas.addEventListener("wheel", roda, { passive: false });
    return () => canvas.removeEventListener("wheel", roda);
  }, [ativo]);
  const previa = useRef<PreviaDoEstudio | null>(null);
  const [erroDaPrevia, setErroDaPrevia] = useState<string | null>(null);
  const total = duracaoTotal(projeto);
  const recortaVideo = quadrosRecortados(projeto) > 0;
  // Pular continua tocando do novo ponto; quadro a quadro pausa para conferir o ponto exato.
  const pular = (t: number) => {
    const alvo = Math.max(0, Math.min(t, Math.max(0, total - 1 / projeto.fps)));
    if (tocando) { tocar(false); irPara(alvo); requestAnimationFrame(() => tocar(true)); } else irPara(alvo);
  };
  const quadro = (passo: number) => { tocar(false); irPara(Math.max(0, Math.min(total, (Math.round(instante * projeto.fps) + passo) / projeto.fps))); };
  const escala = Math.min(1, 720 / Math.max(projeto.largura, projeto.altura));
  const largura = Math.round(projeto.largura * escala);
  const altura = Math.round(projeto.altura * escala);

  useEffect(() => {
    if (!tela.current) return;
    const atual = new PreviaDoEstudio(tela.current);
    previa.current = atual;
    return () => {
      atual.liberar();
      previa.current = null;
    };
  }, []);

  useEffect(() => {
    let atual = true;
    if (!tocando) void previa.current?.desenhar(projeto, arquivos, instante)
      .then(() => { if (atual) setErroDaPrevia(null); })
      .catch((erro: unknown) => {
        if (atual && !(erro instanceof DOMException && erro.name === "AbortError"))
          setErroDaPrevia(erro instanceof Error ? erro.message : "Não foi possível desenhar a prévia.");
      });
    return () => { atual = false; };
  }, [projeto, arquivos, instante, tocando, largura, altura]);

  useEffect(() => {
    if (!tocando || !previa.current) return;
    setErroDaPrevia(null);
    return previa.current.tocar(projeto, arquivos, instante >= total - 0.05 ? 0 : instante, irPara, () => tocar(false),
      erro => setErroDaPrevia(erro instanceof Error ? erro.message : "Não foi possível reproduzir a prévia."));
    // Recomeça só quando a pessoa aperta tocar; mudar o projeto durante a reprodução para.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tocando]);

  const soltar = (evento: DragEvent<HTMLDivElement>) => {
    evento.preventDefault();
    aoSoltar([...evento.dataTransfer.files]);
  };

  return (
    <AtributosTraduzidos atributos={["aria-label"]}><section className="estudio__previa" aria-label="Prévia">
      {erroDaPrevia && <p role="alert">{erroDaPrevia}</p>}
      <div className="estudio__tela" onDragOver={(e) => e.preventDefault()} onDrop={soltar}>
        <div
          className={`estudio__quadro${alvo && !tocando ? " estudio__quadro--arrastavel" : ""}${arrastando ? " estudio__quadro--arrastando" : ""}`}
          onPointerDown={(e) => {
            if (!ativo || e.button !== 0) return;
            e.currentTarget.setPointerCapture(e.pointerId);
            arrasto.current = { x: e.clientX, y: e.clientY, mover: ativo.comecar() };
            setArrastando(true);
          }}
          onPointerMove={(e) => {
            const a = arrasto.current, r = tela.current?.getBoundingClientRect();
            if (!a || !r?.width || !r.height) return;
            a.mover((e.clientX - a.x) / r.width, (e.clientY - a.y) / r.height);
          }}
          onPointerUp={() => { arrasto.current = null; setArrastando(false); }}
          onPointerCancel={() => { arrasto.current = null; setArrastando(false); }}
        >
          <AtributosTraduzidos atributos={["aria-label"]}><canvas ref={tela} width={largura} height={altura} style={{ aspectRatio: `${projeto.largura} / ${projeto.altura}` }} aria-label="Prévia do projeto" /></AtributosTraduzidos>
          {guias.map((g) => <span key={`${g.vertical}${g.posicao}`} aria-hidden="true"
            className={`estudio__guia estudio__guia--${g.vertical ? "vertical" : "horizontal"}${g.tipo === "camada" ? " estudio__guia--camada" : ""}`}
            style={g.vertical ? { left: `${g.posicao * 100}%` } : { top: `${g.posicao * 100}%` }} />)}
        </div>
        {projeto.clipes.length === 0 && <p className="estudio__vazio"><TextoDaInterface mensagem={"Adicione vídeos ou fotos (ou arraste para cá)"} /></p>}
      </div>
      {alvo && !tocando && <p className="estudio__dica"><TextoDaInterface mensagem={"Arraste na prévia para mover o que está aberto no painel; a roda do mouse muda o tamanho. As guias piscam quando encaixa no centro ou nas bordas."} /></p>}
      {total > 0 && (
        <>
          <div className="estudio__tempo">
            <div className="estudio__controles-do-player">
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => pular(0)} aria-label="Voltar ao início" title="Voltar ao início">⏮</button></AtributosTraduzidos>
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => pular(instante - 5)} aria-label="Voltar 5 segundos" title="Voltar 5 segundos">−5 s</button></AtributosTraduzidos>
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => quadro(-1)} aria-label="Quadro anterior" title="Quadro anterior">◀|</button></AtributosTraduzidos>
              <button type="button" className="button button--primary" onClick={() => tocar(!tocando)} aria-label={tocando ? "Pausar" : "Tocar"}>
                {(tocando ? <TextoDaInterface mensagem={"❚❚ Pausar"} /> : <TextoDaInterface mensagem={"▶ Tocar"} />)}
              </button>
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => quadro(1)} aria-label="Próximo quadro" title="Próximo quadro">|▶</button></AtributosTraduzidos>
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => pular(instante + 5)} aria-label="Avançar 5 segundos" title="Avançar 5 segundos">+5 s</button></AtributosTraduzidos>
              <AtributosTraduzidos atributos={["aria-label","title"]}><button type="button" className="button" onClick={() => pular(total)} aria-label="Ir para o fim" title="Ir para o fim">⏭</button></AtributosTraduzidos>
            </div>
            <span>{tempo(instante)} / {tempo(total)}</span>
          </div>
          {recortaVideo && <p className="estudio__dica"><TextoDaInterface mensagem={"Remoção de fundo em vídeo: no navegador, a prévia recorta quadro a quadro e pode pular quadros. A exportação sai completa."} /></p>}
          <AtributosTraduzidos atributos={["aria-label"]}><input
            className="estudio__linha-do-tempo"
            type="range"
            min={0}
            max={total}
            step={0.05}
            value={Math.min(instante, total)}
            onChange={(e) => {
              tocar(false);
              irPara(Number(e.target.value));
            }}
            aria-label="Posição na linha do tempo"
          /></AtributosTraduzidos>
        </>
      )}
    </section></AtributosTraduzidos>
  );
}

// ==================== cartões ====================

function CartaoDoClipe({
  clipe,
  indice,
  quantidade,
  info,
  dublagem,
  aberto,
  abrir,
  mudar,
  mover,
  dividir,
  remover,
  fps,
  quadro,
}: {
  clipe: Clipe;
  indice: number;
  quantidade: number;
  info: Info | undefined;
  dublagem: React.ReactNode;
  aberto: boolean;
  abrir: () => void;
  mudar: (m: (c: Clipe) => Clipe) => void;
  mover: (passo: number) => void;
  dividir: () => void;
  remover: () => void;
  fps: number;
  quadro: Medidas;
}) {
  const duracaoDoArquivo = info?.duracao ?? clipe.fim ?? 10;
  return (
    <div className="estudio__item">
      <div className="estudio__cabeca">
        <button type="button" className="estudio__nome" onClick={abrir} aria-expanded={aberto}>
          <strong>{indice + 1}. {info?.nome ?? (clipe.tipo === "imagem" ? "Foto" : "Vídeo")}</strong>
          <small>
            {(clipe.tipo === "imagem" ? <TextoDaInterface mensagem={"Foto"} /> : <TextoDaInterface mensagem={"Vídeo"} />)} · {tempo(duracaoDoClipe(clipe))} · <TextoDaInterface mensagem={AJUSTES.find((a) => a.id === clipe.ajuste)?.titulo} />
            {(clipe.mudo ? <TextoDaInterface mensagem={" · sem som"} /> : "")}
          </small>
        </button>
        <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="estudio__icone" onClick={() => mover(-1)} disabled={indice === 0} aria-label="Subir">↑</button></AtributosTraduzidos>
        <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="estudio__icone" onClick={() => mover(1)} disabled={indice === quantidade - 1} aria-label="Descer">↓</button></AtributosTraduzidos>
        <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="estudio__icone" onClick={remover} aria-label="Remover">✕</button></AtributosTraduzidos>
      </div>
      {aberto && (
        <div className="estudio__detalhe">
          <button type="button" className="button" onClick={dividir}><TextoDaInterface mensagem={"Dividir clipe no cursor"} /></button>
          {dublagem}
          {clipe.tipo === "imagem" ? (
            <Controle rotulo={`Na tela por ${decimal(clipe.duracao ?? 3)} s`}>
              <Deslizante rotulo="Duração da foto" min={0.5} max={15} passo={0.5} valor={clipe.duracao ?? 3} mudar={(v) => mudar((c) => ({ ...c, duracao: v }))} />
            </Controle>
          ) : (
            <>
              <Controle rotulo={`Começa em ${tempo(clipe.inicio ?? 0)}`}>
                <input type="range" min={0} max={duracaoDoArquivo} step={0.05} value={clipe.inicio ?? 0}
                  onChange={(e) => mudar((c) => ({ ...c, inicio: Math.min(Number(e.target.value), (c.fim ?? duracaoDoArquivo) - 0.1) }))} />
              </Controle>
              <Controle rotulo={`Termina em ${tempo(clipe.fim ?? duracaoDoArquivo)}`}>
                <input type="range" min={0} max={duracaoDoArquivo} step={0.05} value={clipe.fim ?? duracaoDoArquivo}
                  onChange={(e) => mudar((c) => ({ ...c, fim: Math.max(Number(e.target.value), (c.inicio ?? 0) + 0.1) }))} />
              </Controle>
              <div className="estudio__linha">
                <CampoDeTempo rotulo="Início exato (s)" fps={fps} min={0} max={Math.max(0, (clipe.fim ?? duracaoDoArquivo) - 0.1)} valor={clipe.inicio ?? 0}
                  mudar={(v) => mudar((c) => ({ ...c, inicio: Math.min(v, (c.fim ?? duracaoDoArquivo) - 0.1) }))} />
                <CampoDeTempo rotulo="Fim exato (s)" fps={fps} min={(clipe.inicio ?? 0) + 0.1} max={duracaoDoArquivo} valor={clipe.fim ?? duracaoDoArquivo}
                  mudar={(v) => mudar((c) => ({ ...c, fim: Math.max(v, (c.inicio ?? 0) + 0.1) }))} />
              </div>
            </>
          )}
          <Controle rotulo="Enquadramento">
            <div className="estudio__chips">
              {AJUSTES.map((ajuste) => (
                <button key={ajuste.id} type="button" className={`estudio__chip${clipe.ajuste === ajuste.id ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((c) => ({ ...c, ajuste: ajuste.id }))} title={ajuste.descricao}>
                  <TextoDaInterface mensagem={ajuste.titulo} />
                </button>
              ))}
            </div>
          </Controle>
          {clipe.tipo==="video" && <Controle rotulo={`Velocidade: ${(clipe.velocidade??1).toFixed(2)}×`}><Deslizante rotulo="Velocidade" min={.25} max={4} passo={.05} valor={clipe.velocidade??1} mudar={v=>mudar(c=>({...c,velocidade:v}))}/></Controle>}
          <label className="estudio__campo"><TextoDaInterface mensagem={"Transição para o próximo clipe"} /><select value={clipe.transicao?.tipo??"corte"} onChange={e=>mudar(c=>({...c,transicao:{tipo:e.target.value as Transicao["tipo"],duracao:c.transicao?.duracao??.5}}))}>{TRANSICOES.map(t=><option key={t.id} value={t.id}><TextoDaInterface mensagem={t.titulo} /></option>)}</select></label>
          {clipe.transicao && clipe.transicao.tipo!=="corte" && <Controle rotulo={`Duração da transição: ${clipe.transicao.duracao.toFixed(1)} s`}><input type="range" min={.1} max={5} step={.1} value={clipe.transicao.duracao} onChange={e=>mudar(c=>({...c,transicao:{tipo:c.transicao!.tipo,duracao:Number(e.target.value)}}))}/><small><TextoDaInterface mensagem={"Limitada à metade dos clipes vizinhos. O último clipe termina sem transição."} /></small></Controle>}
          <ControlesDeCamada duracao={duracaoDoClipe(clipe)} valor={clipe.transformacao} medidas={quadro} mudar={transformacao => mudar(c => ({ ...c, transformacao }))}
            enquadrar={(ajuste) => mudar((c) => ({ ...c, ajuste }))} />
          {clipe.tipo === "video" && (
            <>
              <label className="estudio__chave">
                <input type="checkbox" checked={!clipe.mudo} onChange={(e) => mudar((c) => ({ ...c, mudo: !e.target.checked }))} /><TextoDaInterface mensagem={" Som do vídeo"} /></label>
              {!clipe.mudo && (
                <Controle rotulo={`Volume: ${Math.round((clipe.volume ?? 1) * 100)}%`}>
                  <Deslizante rotulo="Volume" min={0} max={2} passo={0.05} valor={clipe.volume ?? 1} mudar={(v) => mudar((c) => ({ ...c, volume: v }))} />
                </Controle>
              )}
            </>
          )}
        </div>
      )}
    </div>
  );
}

function CartaoDoTexto({
  texto,
  total,
  instante,
  aberto,
  abrir,
  mudar,
  remover,
  quadro,
}: {
  texto: Texto;
  total: number;
  instante: number;
  aberto: boolean;
  abrir: () => void;
  mudar: (m: (t: Texto) => Texto) => void;
  remover: () => void;
  quadro: Medidas;
}) {
  return (
    <div className="estudio__item">
      <div className="estudio__cabeca">
        <button type="button" className="estudio__nome" onClick={abrir} aria-expanded={aberto}>
          <strong>{texto.texto.trim() || "(vazio)"}</strong>
          <small>{tempo(texto.inicio)} → {tempo(texto.fim)}</small>
        </button>
        <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="estudio__icone" onClick={remover} aria-label="Remover">✕</button></AtributosTraduzidos>
      </div>
      {aberto && (
        <div className="estudio__detalhe">
          <label className="estudio__campo"><TextoDaInterface mensagem={"Texto"} /><textarea rows={2} maxLength={300} value={texto.texto} onChange={(e) => mudar((t) => ({ ...t, texto: e.target.value }))} />
          </label>
          <div className="estudio__chips">
            {["😀", "😂", "😍", "😎", "🔥", "❤️", "🎉", "👍"].map(emoji => <button key={emoji} type="button" className="button" onClick={() => mudar(t => ({ ...t, texto: t.texto === "Seu texto aqui" ? emoji : t.texto + emoji }))}>{emoji}</button>)}
          </div>
          <ControlesDeCamada duracao={texto.fim-texto.inicio} valor={texto.transformacao} medidas={quadro} permitirRecorte={false} mudar={transformacao => mudar(t => ({ ...t, transformacao }))} />
          <Controle rotulo="Fonte">
            <div className="estudio__chips">
              {FONTES.map((fonte) => (
                <button key={fonte.id} type="button" className={`estudio__chip${texto.fonte === fonte.id ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((t) => ({ ...t, fonte: fonte.id }))}>{fonte.nome}</button>
              ))}
            </div>
          </Controle>
          <Controle rotulo="Cor">
            <div className="estudio__chips">
              {CORES.map((cor) => (
                <button key={cor} type="button" className={`estudio__cor${texto.cor.toUpperCase() === cor ? " estudio__cor--ativa" : ""}`} style={{ background: cor }} onClick={() => mudar((t) => ({ ...t, cor }))} aria-label={`Cor ${cor}`} />
              ))}
            </div>
          </Controle>
          <label className="estudio__chave">
            <input type="checkbox" checked={texto.contorno !== null} onChange={(e) => mudar((t) => ({ ...t, contorno: e.target.checked ? (t.cor.toUpperCase() === "#000000" ? "#FFFFFF" : "#000000") : null }))} /><TextoDaInterface mensagem={" Contorno"} /></label>
          <label className="estudio__chave">
            <input type="checkbox" checked={texto.caixa !== null} onChange={(e) => mudar((t) => ({ ...t, caixa: e.target.checked ? "#000000AA" : null }))} /><TextoDaInterface mensagem={" Caixa de fundo"} /></label>
          <Controle rotulo={`Tamanho: ${Math.round(texto.tamanho * 1000) / 10}% da altura`}>
            <input type="range" min={0.03} max={0.16} step={0.005} value={texto.tamanho} onChange={(e) => mudar((t) => ({ ...t, tamanho: Number(e.target.value) }))} />
          </Controle>
          <Controle rotulo="Posição">
            <div className="estudio__chips">
              {([["Em cima", 0.15], ["No meio", 0.5], ["Embaixo", 0.85]] as const).map(([rotulo, y]) => (
                <button key={rotulo} type="button" className={`estudio__chip${Math.abs(texto.y - y) < 0.01 ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((t) => ({ ...t, y, x: 0.5 }))}><TextoDaInterface mensagem={rotulo} /></button>
              ))}
            </div>
          </Controle>
          <Controle rotulo={`Altura: ${Math.round(texto.y * 100)}%`}>
            <input type="range" min={0} max={1} step={0.01} value={texto.y} onChange={(e) => mudar((t) => ({ ...t, y: Number(e.target.value) }))} />
          </Controle>
          {total > 0 && (
            <>
              <Controle rotulo={`Aparece em ${tempo(texto.inicio)}`}>
                <input type="range" min={0} max={total} step={0.1} value={Math.min(texto.inicio, total)} onChange={(e) => mudar((t) => ({ ...t, inicio: Math.min(Number(e.target.value), t.fim - 0.1) }))} />
              </Controle>
              <Controle rotulo={`Some em ${tempo(texto.fim)}`}>
                <input type="range" min={0} max={total} step={0.1} value={Math.min(texto.fim, total)} onChange={(e) => mudar((t) => ({ ...t, fim: Math.max(Number(e.target.value), t.inicio + 0.1) }))} />
              </Controle>
              <div className="estudio__linha">
                <button type="button" className="button" onClick={() => mudar((t) => ({ ...t, inicio: instante, fim: Math.max(t.fim, instante + 0.5) }))}><TextoDaInterface mensagem={"Começa aqui"} /></button>
                <button type="button" className="button" onClick={() => mudar((t) => ({ ...t, fim: Math.max(instante, t.inicio + 0.5) }))}><TextoDaInterface mensagem={"Termina aqui"} /></button>
              </div>
            </>
          )}
        </div>
      )}
    </div>
  );
}

function CartaoDoAudio({
  audio,
  info,
  total,
  aberto,
  abrir,
  mudar,
  instante,
  editarTrecho,
  remover,
}: {
  audio: AudioExtra;
  info: Info | undefined;
  total: number;
  aberto: boolean;
  abrir: () => void;
  mudar: (m: (a: AudioExtra) => AudioExtra) => void;
  instante: number;
  editarTrecho: (dividir: boolean) => void;
  remover: () => void;
}) {
  const duracaoDoArquivo = info?.duracao ?? audio.fim;
  const entrada = audio.entrada ?? 0;
  const fim = entrada + audio.fim - audio.inicio;
  return (
    <div className="estudio__item">
      <div className="estudio__cabeca">
        <button type="button" className="estudio__nome" onClick={abrir} aria-expanded={aberto}>
          <strong>{info?.nome ?? "Áudio"}</strong>
          <small><TextoDaInterface mensagem={"Trecho "} />{tempo(audio.inicio)}–{tempo(audio.fim)}<TextoDaInterface mensagem={" · entra em "} />{tempo(audio.entrada ?? 0)} · {Math.round((audio.volume ?? 1) * 100)}%</small>
        </button>
        <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="estudio__icone" onClick={remover} aria-label="Remover">✕</button></AtributosTraduzidos>
      </div>
      {aberto && (
        <div className="estudio__detalhe">
          {audio.openverse && <p className="estudio__dica">{audio.openverse.autor ?? "Autoria não informada"} · {typeof audio.openverse.origem === "string" && audio.openverse.origem.startsWith("https://commons.wikimedia.org/") &&
            <a href={audio.openverse.origem} target="_blank" rel="noreferrer"><TextoDaInterface mensagem={"Origem da faixa CC0"} /></a>}</p>}
          <div className="estudio__acoes">
            <label className="estudio__chave"><input type="checkbox" checked={audio.mudo ?? false} onChange={(e) => mudar((a) => ({ ...a, mudo: e.target.checked }))} /><TextoDaInterface mensagem={" Silenciar"} /></label>
            <button type="button" className="button" disabled={instante - entrada < 0.05 || fim - instante < 0.05} onClick={() => editarTrecho(true)}><TextoDaInterface mensagem={"Dividir no cursor"} /></button>
            <button type="button" className="button" disabled={fim >= total} onClick={() => editarTrecho(false)}><TextoDaInterface mensagem={"Repetir após o trecho"} /></button>
          </div>
          <Controle rotulo={`Começa a música em ${tempo(audio.inicio)}`}>
            <input type="range" min={0} max={duracaoDoArquivo} step={0.1} value={audio.inicio} onChange={(e) => mudar((a) => ({ ...a, inicio: Math.min(Number(e.target.value), a.fim - 0.1) }))} />
          </Controle>
          <Controle rotulo={`Termina a música em ${tempo(audio.fim)}`}>
            <input type="range" min={0} max={duracaoDoArquivo} step={0.1} value={audio.fim} onChange={(e) => mudar((a) => ({ ...a, fim: Math.max(Number(e.target.value), a.inicio + 0.1) }))} />
          </Controle>
          {total > 0 && (
            <Controle rotulo={`Entra no vídeo em ${tempo(audio.entrada ?? 0)}`}>
              <input type="range" min={0} max={total} step={0.1} value={Math.min(audio.entrada ?? 0, total)} onChange={(e) => mudar((a) => ({ ...a, entrada: Number(e.target.value) }))} />
            </Controle>
          )}
          <Controle rotulo={`Volume: ${Math.round((audio.volume ?? 1) * 100)}%`}>
            <input type="range" min={0} max={2} step={0.05} value={audio.volume ?? 1} onChange={(e) => mudar((a) => ({ ...a, volume: Number(e.target.value) }))} />
          </Controle>
          <Controle rotulo="Fade de entrada">
            <div className="estudio__chips">
              {[0, 1, 2, 3].map((s) => (
                <button key={s} type="button" className={`estudio__chip${(audio.fadeEntrada ?? 0) === s ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((a) => ({ ...a, fadeEntrada: s }))}>{s} s</button>
              ))}
            </div>
          </Controle>
          <Controle rotulo="Fade de saída">
            <div className="estudio__chips">
              {[0, 1, 2, 3].map((s) => (
                <button key={s} type="button" className={`estudio__chip${(audio.fadeSaida ?? 0) === s ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((a) => ({ ...a, fadeSaida: s }))}>{s} s</button>
              ))}
            </div>
          </Controle>
        </div>
      )}
    </div>
  );
}

function PainelDeExportar({
  projeto,
  instante,
  ligado,
  mudar,
  exportar,
  ocupado,
  pro,
  qualidade,
  escolherQualidade,
  velocidade,
}: {
  projeto: Projeto;
  instante: number;
  ligado: boolean;
  mudar: (m: (p: Projeto) => Projeto) => void;
  exportar: (forcarNavegador?: boolean) => void;
  ocupado: boolean;
  pro: boolean;
  qualidade: Qualidade["id"];
  escolherQualidade: (id: Qualidade["id"]) => void;
  velocidade: Velocidade;
}) {
  const erros = problemas(projeto);
  const alertas = avisos(projeto);
  const leve = cabeNoNavegador(projeto);
  const saida = saidaPorId(projeto.saida);
  const precisaDoPlugin = projeto.saida === "texto";
  return (
    <div className="estudio__lista">
      <Controle rotulo="Exportar como">
        <div className="estudio__chips">
          {SAIDAS.map((s) => (
            <button key={s.id} type="button" className={`estudio__chip${projeto.saida === s.id ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((p) => ({ ...p, saida: s.id }))}><TextoDaInterface mensagem={s.titulo} /></button>
          ))}
        </div>
      </Controle>
      <p className="estudio__dica"><TextoDaInterface mensagem={saida?.descricao} /> · {projeto.largura}×{projeto.altura} · {duracaoLegivel(duracaoTotal(projeto))}</p>
      {projeto.saida === "imagem" && (
        <div className="estudio__linha">
          <span><TextoDaInterface mensagem={"Quadro em "} />{tempo(projeto.quadro)}</span>
          <button type="button" className="button" onClick={() => mudar((p) => ({ ...p, quadro: instante }))}><TextoDaInterface mensagem={"Usar o ponto da prévia ("} />{tempo(instante)})</button>
        </div>
      )}
      {projeto.saida === "gif" && (
        <Controle rotulo="Repetições">
          <div className="estudio__chips">
            {REPETICOES.map((r) => (
              <button key={r.valor} type="button" className={`estudio__chip${(projeto.repeticoes ?? 0) === r.valor ? " estudio__chip--ativo" : ""}`} onClick={() => mudar((p) => ({ ...p, repeticoes: r.valor }))}><TextoDaInterface mensagem={r.rotulo} /></button>
            ))}
          </div>
        </Controle>
      )}
      {(projeto.saida === "video" || projeto.saida === "gif" || projeto.saida === "imagem") && (
        <Controle rotulo="Qualidade">
          <div className="estudio__chips">
            {QUALIDADES.map((q) => (
              <button key={q.id} type="button" className={`estudio__chip${qualidade === q.id ? " estudio__chip--ativo" : ""}`} onClick={() => escolherQualidade(q.id)}><TextoDaInterface mensagem={q.titulo} /></button>
            ))}
          </div>
          {QUALIDADES.map((q) => {
            const final = aplicarQualidade(projeto, q);
            // Projeto grande com o plugin ligado vai para o FFmpeg: a velocidade é a do PC.
            const pelaMaquina = ligado && !cabeNoNavegador(final);
            return (
              <p key={q.id} className={qualidade === q.id ? "estudio__aviso" : "estudio__dica"}>
                <TextoDaInterface mensagem={q.titulo} />: {final.largura}×{final.altura} · <TextoDaInterface mensagem={q.descricao} /><TextoDaInterface mensagem={" Tempo estimado: "} />{tempoLegivel(pelaMaquina ? tempoEstimado(projeto, q, VELOCIDADE_PADRAO) : tempoEstimado(projeto, q, velocidade, true))}.
              </p>
            );
          })}
        </Controle>
      )}
      {erros.map((e) => <p key={e} className="estudio__erro">• {e}</p>)}
      {!pro && !precisaDoPlugin && <CotaDoGratis />}
      {alertas.map((a) => <p key={a} className="estudio__aviso">• {a}</p>)}
      {precisaDoPlugin && !ligado && (
        <p className="estudio__aviso"><TextoDaInterface mensagem={"A transcrição usa o Whisper pelo plugin, no seu computador. "} /><a href="/plugin"><TextoDaInterface mensagem={"Instale o plugin grátis"} /></a><TextoDaInterface mensagem={" e abra esta página de novo."} /></p>
      )}
      {!precisaDoPlugin && !leve && (
        <p className="estudio__aviso">
          {(ligado ? <TextoDaInterface mensagem={"Projeto grande: vai ser montado pelo plugin, com o FFmpeg da sua máquina."} /> : <TextoDaInterface mensagem={"Projeto grande para o navegador (mais de 3 minutos ou acima de 1080p). Com o plugin fica bem mais rápido; dá para tentar aqui mesmo, com paciência."} />)}
        </p>
      )}
      <button
        type="button"
        className="button button--primary estudio__largo"
        disabled={erros.length > 0 || ocupado || (precisaDoPlugin && !ligado)}
        onClick={() => exportar()}
      ><TextoDaInterface mensagem={"Exportar "} />{saida?.titulo.toLowerCase()}
        {((precisaDoPlugin || (!leve && ligado)) ? <TextoDaInterface mensagem={" pelo plugin"} /> : <TextoDaInterface mensagem={" no navegador"} />)}
      </button>
      {!precisaDoPlugin && ligado && !leve && (
        <button type="button" className="button estudio__largo" disabled={erros.length > 0 || ocupado} onClick={() => exportar(true)}><TextoDaInterface mensagem={"Exportar no navegador mesmo assim"} /></button>
      )}
    </div>
  );
}

// ==================== peças ====================

/** O que ainda cabe hoje no grátis, dito antes de a pessoa esbarrar no limite. */
function CotaDoGratis() {
  const porDia = limiteDoPlano("gratis", "estudio") ?? 0;
  const duracao = limiteDoPlano("gratis", "estudioDuracao") ?? 0;
  // O editor só existe no navegador (depois de escolher o destino), então o localStorage já
  // está à mão; cada exportação re-renderiza o painel e relê o contador.
  const restante = restanteHoje("gratis", "estudio") ?? porDia;
  return (
    <p className="estudio__dica"><TextoDaInterface mensagem={"Grátis: "} />{restante}<TextoDaInterface mensagem={" de "} />{porDia}<TextoDaInterface mensagem={" exportações hoje · projetos até "} />{duracaoLegivel(duracao)}<TextoDaInterface mensagem={" · remoção de fundo em fotos, stickers e GIFs. "} /><a href="/precos?origem=estudio"><TextoDaInterface mensagem={"No Pro, sem limite e com fundo removido também em vídeo."} /></a>
    </p>
  );
}

function EscolherArquivos({ rotulo, aceita, multiplos = false, aoEscolher }: { rotulo: string; aceita: string; multiplos?: boolean; aoEscolher: (arquivos: File[]) => void }) {
  const campo = useRef<HTMLInputElement>(null);
  const escolhidos = (evento: ChangeEvent<HTMLInputElement>) => {
    aoEscolher([...(evento.target.files ?? [])]);
    evento.target.value = "";
  };
  return (
    <>
      <button type="button" className="button button--primary estudio__largo" onClick={() => campo.current?.click()}><TextoDaInterface mensagem={rotulo} /></button>
      <input ref={campo} type="file" accept={aceita} multiple={multiplos} hidden onChange={escolhidos} />
    </>
  );
}

function Controle({ rotulo, children }: { rotulo: string; children: React.ReactNode }) {
  return (
    <div className="estudio__controle">
      <span><TextoDaInterface mensagem={rotulo} /></span>
      {children}
    </div>
  );
}

function DialogoDeAndamento({ andamento }: { andamento: Andamento }) {
  const porcentagem = Math.floor(Math.max(0, Math.min(1, andamento.fracao)) * 100);
  const { restante } = andamento;
  return (
    <AtributosTraduzidos atributos={["aria-label"]}><div className="estudio__andamento" role="dialog" aria-modal="true" aria-label="Exportando">
      <div>
        <strong><TextoDaInterface mensagem={andamento.etapa} />…</strong>
        <div className="estudio__barra"><span style={{ width: `${porcentagem}%` }} /></div>
        <span>{porcentagem}%{(restante !== null ? <TextoDaInterface mensagem={" · faltam cerca de {0}"} partes={[String(duracaoLegivel(Math.max(1, restante)))]} /> : "")}</span>
        <button type="button" className="button" onClick={andamento.cancelar}><TextoDaInterface mensagem={"Cancelar"} /></button>
      </div>
    </div></AtributosTraduzidos>
  );
}

/** "01:05,3": minutos, segundos e décimos. */
function tempo(segundos: number): string {
  const decimos = Math.max(0, Math.round(segundos * 10));
  return `${String(Math.floor(decimos / 600)).padStart(2, "0")}:${String(Math.floor(decimos / 10) % 60).padStart(2, "0")},${decimos % 10}`;
}

function decimal(valor: number): string {
  return Number.isInteger(valor) ? String(valor) : valor.toFixed(1).replace(".", ",");
}

const CHAVE_DA_VELOCIDADE = "estudio-velocidade-navegador";
/** Ponto de partida do navegador (canvas + WebCodecs e U²-Net em WASM): mais lento que o FFmpeg. */
const VELOCIDADE_DO_NAVEGADOR: Velocidade = { segundosPorMegapixelQuadro: 0.03, segundosPorMascara: 0.35 };

function lerVelocidade(): Velocidade {
  try {
    const salva = JSON.parse(localStorage.getItem(CHAVE_DA_VELOCIDADE) ?? "null") as Velocidade | null;
    if (salva && salva.segundosPorMegapixelQuadro > 0 && salva.segundosPorMascara > 0) return salva;
  } catch { /* sem localStorage: fica a velocidade de partida */ }
  return VELOCIDADE_DO_NAVEGADOR;
}

function guardarVelocidade(velocidade: Velocidade) {
  try { localStorage.setItem(CHAVE_DA_VELOCIDADE, JSON.stringify(velocidade)); } catch { /* sem localStorage */ }
}

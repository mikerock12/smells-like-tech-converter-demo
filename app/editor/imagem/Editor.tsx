"use client";

import { Texto, AtributosTraduzidos, useTexto } from "@/app/IdiomaDoSite";
import OsTresEstudios from "@/app/estudio/OsTresEstudios";
import { DialogoDeExclusaoNoEstudio, PesquisaDeProjetos, combinaComAPesquisa } from "@/app/cloud-sync/ExclusaoNoEstudio";
import { useCallback, useEffect, useEffectEvent, useRef, useState, useSyncExternalStore } from "react";
import { detectFormat } from "@/packages/converter-core/index.mjs";
import {
  AJUSTES_NEUTROS, ALINHAMENTOS, FAIXAS_HSL, FONTES, FORMAS, LIMITES_DOS_AJUSTES, MISTURAS, ROTULOS_DAS_MISTURAS,
  type Ajustes, type Camada, type Documento, type Forma, type Mascara, type Ponto,
} from "@/packages/converter-core/imagem-documento.mjs";
import { registrarUso, restanteHoje } from "@/lib/plano/contadores";
import { usePlano } from "@/lib/plano/usePlano";
import { podeInstalarAmpliador } from "@/lib/plano/chave";
import { usePlugin } from "@/lib/plugin/usePlugin";
import { useRouter } from "next/navigation";
import { offerPlayerFile, takePlayerFile } from "@/lib/player/handoff";
import { abrir, camada, conferirDocumento, documentoNovo, girarTela, hash, salvar } from "@/lib/image-editor/projeto";
import { areaTravada, cobrirComOFundo, enquadrar, fundoDaFoto, recortarElipse, recortarLivre, recortarRetangulo, semFundoDaFoto, type EfeitoDoFundo } from "@/packages/converter-core/imagem-composicao.mjs";
import { ControlesDoFundo, ControlesDoRecorte, ControlesDoTamanho, SobreposicaoDoRecorte, recorteNovo, type EstadoDoRecorte, type FormaDoRecorte } from "./Composicao";
import { deleteImageProjectFromOpfs, listImageProjectsInOpfs, loadImageProjectFromOpfs, saveImageProjectToOpfs } from "@/lib/cloud-sync/opfs-studios";
import { Compositor, cantosNaTela, rasterDaCamada } from "@/lib/image-editor/render";
import { removerDaFoto, removerFundoDaFoto } from "@/lib/image-editor/remover";
import { MAQUIAGENS, RETOQUES, apagarNaMascara, camadaDoRetoque, camadasDaMaquiagem } from "@/packages/converter-core/imagem-retoques.mjs";

async function lerFoto(fonte: Blob) {
  const tipo = detectFormat(new Uint8Array(await fonte.slice(0, 64).arrayBuffer()));
  if (!tipo || !["png", "jpg", "webp", "jxl"].includes(tipo)) throw new Error("Escolha uma foto PNG, JPEG, WebP ou JPEG XL.");
  const { decodificar } = await import("@/lib/converter/motores/imagem");
  const dados = await decodificar(fonte, tipo);
  if (dados.width * dados.height > 16 * 1024 ** 2) throw new Error("O limite do editor SDR é de 16 megapixels por imagem.");
  return createImageBitmap(dados);
}

function baixar(blob: Blob, nome: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = nome;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 30000);
}

const semAssinatura = () => () => {};

/** Os ajustes em grupos, com rótulo e passo: os mesmos do Windows e do Android. */
const GRUPOS: { titulo: string; itens: [keyof typeof LIMITES_DOS_AJUSTES, string, number][] }[] = [
  { titulo: "Luz", itens: [["exposicao", "Exposição (EV)", 0.05], ["brilho", "Brilho", 0.01], ["contraste", "Contraste", 0.01], ["realces", "Realces", 0.01],
    ["sombras", "Sombras", 0.01], ["brancos", "Brancos", 0.01], ["pretos", "Pretos", 0.01], ["gama", "Gama", 0.01]] },
  { titulo: "Cor", itens: [["temperatura", "Temperatura", 0.01], ["matiz", "Matiz (verde ↔ magenta)", 0.01], ["saturacao", "Saturação", 0.01], ["vibrance", "Vibração", 0.01]] },
  { titulo: "Efeitos", itens: [["vinheta", "Vinheta", 0.01], ["granulacao", "Granulação", 0.01], ["nitidez", "Nitidez", 0.01], ["desfoque", "Desfoque (px)", 0.5]] },
];

const CURVAS_PRONTAS: { id: string; rotulo: string; pontos: Ponto[] | null }[] = [
  { id: "linear", rotulo: "Linear (sem curva)", pontos: null },
  { id: "contraste", rotulo: "Contraste em S", pontos: [[0, 0], [0.25, 0.18], [0.75, 0.84], [1, 1]] },
  { id: "suave", rotulo: "Contraste suave", pontos: [[0, 0], [0.25, 0.22], [0.75, 0.79], [1, 1]] },
  { id: "desbotado", rotulo: "Desbotado (pretos lavados)", pontos: [[0, 0.12], [0.5, 0.52], [1, 0.94]] },
  { id: "clarear", rotulo: "Clarear os meios-tons", pontos: [[0, 0], [0.5, 0.62], [1, 1]] },
  { id: "escurecer", rotulo: "Escurecer os meios-tons", pontos: [[0, 0], [0.5, 0.4], [1, 1]] },
];

const ROTULOS_DAS_FORMAS: Record<Forma["tipo"], string> = { retangulo: "Retângulo", elipse: "Elipse", linha: "Linha", seta: "Seta", poligono: "Polígono" };
const ROTULOS_DAS_FONTES = { sans: "Sem serifa", serif: "Com serifa", mono: "Monoespaçada", display: "Título (pesada)" };
const ROTULOS_DOS_ALINHAMENTOS = { esquerda: "Esquerda", centro: "Centro", direita: "Direita" };

/** Polígono regular de n lados (pontos de 0 a 1 na caixa). */
function poligono(lados: number): Ponto[] {
  return Array.from({ length: lados }, (_, i) => {
    const a = -Math.PI / 2 + (i * 2 * Math.PI) / lados;
    return [0.5 + 0.5 * Math.cos(a), 0.5 + 0.5 * Math.sin(a)] as Ponto;
  });
}

const limitar = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));

function Faixa({ rotulo, valor, min, max, passo, mudar }: { rotulo: string; valor: number; min: number; max: number; passo: number; mudar: (v: number) => void }) {
  const t = useTexto();
  return <label className="foto-faixa"><Texto mensagem={rotulo} /> <output>{Number(valor.toFixed(3))}</output>
    <span><button type="button" aria-label={t("Diminuir {0}", t(rotulo))} onClick={() => mudar(limitar(valor - passo, min, max))}>−</button>
      <input type="range" min={min} max={max} step={passo} value={valor} onChange={(e) => mudar(Number(e.target.value))} />
      <button type="button" aria-label={t("Aumentar {0}", t(rotulo))} onClick={() => mudar(limitar(valor + passo, min, max))}>+</button></span></label>;
}

function Numero({ rotulo, valor, min, max, passo = 1, mudar }: { rotulo: string; valor: number; min: number; max: number; passo?: number; mudar: (v: number) => void }) {
  return <label><Texto mensagem={rotulo} /><input type="number" min={min} max={max} step={passo} value={Number(valor.toFixed(3))}
    onChange={(e) => { const v = e.target.valueAsNumber; if (Number.isFinite(v)) mudar(limitar(v, min, max)); }} /></label>;
}

export default function Editor({ titulo = "Estúdio de Imagem" }: { titulo?: string }) {
  const pronto = useSyncExternalStore(semAssinatura, () => true, () => false);
  const { plano, pro, estado } = usePlano();
  const plugin = usePlugin();
  const [usarPlugin, escolherPlugin] = useState(false);
  const [doc, definir] = useState<Documento | null>(null);
  const [selecionada, selecionar] = useState("");
  const [historico, guardar] = useState<Documento[]>([]);
  const [futuro, refazer] = useState<Documento[]>([]);
  const [ocupado, ocupar] = useState(false);
  const router = useRouter();
  const [erro, avisar] = useState("");
  const [ultimoExportado, definirUltimoExportado] = useState<File | null>(null);
  const [formato, formatoPara] = useState("jxl");
  const [ampliar, escolherAmpliacao] = useState(false);
  const [ferramenta, usarFerramenta] = useState<"mover" | "pincel" | "remover">("mover");
  const [projetosLocais, definirProjetosLocais] = useState<Array<{ id: string; title: string }>>([]);
  const [pesquisaDeProjetos, setPesquisaDeProjetos] = useState("");
  const [excluindoImagem, setExcluindoImagem] = useState<{ id: string; titulo: string } | null>(null);
  const [avisoDeExclusao, setAvisoDeExclusao] = useState<string | null>(null);
  const [borracha, ajustarBorracha] = useState(24);
  const [pincel, ajustarPincel] = useState({ raio: 40, dureza: 0.6, apagar: true });
  const [recorte, definirRecorte] = useState<EstadoDoRecorte | null>(null);
  const t = useTexto();
  const ampliadorLiberado = podeInstalarAmpliador(estado);
  const usarAmpliador = ampliadorLiberado && ampliar;
  const aceitaProjeto = plugin.apresentacao?.operacoes.some((op) =>
    op.id === "image.renderProject" && op.disponivel && op.saidas.includes(usarAmpliador ? "png" : formato));
  const tela = useRef<HTMLCanvasElement>(null);
  const arquivos = useRef(new Map<string, Blob>());
  const imagens = useRef(new Map<string, ImageBitmap>());
  const compositor = useRef(new Compositor());
  const trava = useRef(false);
  const contorno = useRef<SVGPolygonElement>(null);
  const rastro = useRef<SVGPolylineElement>(null);
  // `ultimo` guarda o documento do gesto: um pointercancel logo depois do pointermove chega antes do novo
  // render, e a closure do `soltar` ainda veria o documento antigo (a pincelada ou o movimento se perderia).
  const gesto = useRef<{ inicio: [number, number]; original: Camada; antes: Documento; traco?: Ponto[]; ultimo?: Documento } | null>(null);
  const ativa = doc?.layers.find((c) => c.id === selecionada);

  useEffect(() => {
    if (doc && tela.current) {
      try { compositor.current.renderizar(doc, imagens.current, tela.current); }
      catch (e) { queueMicrotask(() => avisar(e instanceof Error ? e.message : "Falha ao desenhar a composição.")); }
    }
    // O contorno da camada escolhida, direto no SVG (sem estado: ele segue a composição).
    const poligono = contorno.current;
    if (!poligono) return;
    let pontos = "";
    const c = doc?.layers.find((x) => x.id === selecionada);
    if (c) {
      try {
        const r = rasterDaCamada({ ...c, ajustes: AJUSTES_NEUTROS }, imagens.current);
        if (r) pontos = cantosNaTela(c, r).map((p) => p.join(",")).join(" ");
      } catch { pontos = ""; }
    }
    poligono.setAttribute("points", pontos);
  }, [doc, selecionada]);
  useEffect(() => {
    const cache = imagens.current;
    return () => { for (const foto of cache.values()) foto.close(); cache.clear(); };
  }, []);

  const abrirDaBiblioteca = useCallback(async (documentId: string) => {
    const loaded = await loadImageProjectFromOpfs(documentId);
    if (!loaded) throw new Error("Projeto de imagem não encontrado localmente. Sincronize primeiro no SLT Cloud.");
    const novos = new Map<string, ImageBitmap>();
    try {
      let pixels = 0;
      for (const [id, fonte] of loaded.fontes) {
        const imagem = await lerFoto(fonte);
        novos.set(id, imagem);
        pixels += imagem.width * imagem.height;
        if (pixels > 32 * 1024 ** 2) throw new Error("As camadas excedem o limite de memória do editor.");
      }
    } catch (e) { for (const foto of novos.values()) foto.close(); throw e; }
    for (const foto of imagens.current.values()) foto.close();
    imagens.current.clear();
    for (const [id, foto] of novos) imagens.current.set(id, foto);
    arquivos.current = loaded.fontes;
    compositor.current.limpar();
    guardar([]); refazer([]); definir(loaded.doc); selecionar(loaded.doc.layers.at(-1)?.id ?? "");
  }, []);

  useEffect(() => {
    void listImageProjectsInOpfs().then(definirProjetosLocais).catch(() => {});
    if (typeof window === "undefined") return;
    const pid = new URLSearchParams(window.location.search).get("projeto");
    if (pid) {
      void executar(() => abrirDaBiblioteca(pid));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!doc) return;
    const timer = window.setTimeout(() => {
      void saveImageProjectToOpfs(doc, arquivos.current)
        .then(() => listImageProjectsInOpfs().then(definirProjetosLocais))
        .catch(() => {});
    }, 1000);
    return () => window.clearTimeout(timer);
  }, [doc]);

  async function executar(acao: () => Promise<void>) {
    if (trava.current) return;
    trava.current = true;
    ocupar(true);
    avisar("");
    try { await acao(); } catch (e) { avisar(e instanceof Error ? e.message : "Falha ao processar a imagem."); }
    finally { trava.current = false; ocupar(false); }
  }
  const mudar = useCallback((proximo: Documento, base?: Documento) => {
    conferirDocumento(proximo);
    const anterior = base ?? doc;
    if (anterior) guardar((h) => [...h.slice(-79), anterior]);
    refazer([]);
    definir(proximo);
  }, [doc]);
  function editar(dados: Partial<Camada>) {
    if (!doc || !ativa) return;
    // Uma edição que o validador recusa vira aviso na tela, sem derrubar o handler do controle.
    try { mudar({ ...doc, layers: doc.layers.map((c) => (c === ativa ? { ...c, ...dados } : c)) }); }
    catch (e) { avisar(e instanceof Error ? e.message : "Edição recusada."); }
  }
  function editarAjustes(dados: Partial<Ajustes>) {
    if (ativa) editar({ ajustes: { ...ativa.ajustes, ...dados } });
  }
  const desfazer = useCallback(() => {
    if (!historico.length || !doc) return;
    refazer((f) => [...f, doc]);
    definir(historico.at(-1)!);
    guardar((h) => h.slice(0, -1));
  }, [doc, historico]);
  const refazerUm = useCallback(() => {
    if (!futuro.length || !doc) return;
    guardar((h) => [...h, doc]);
    definir(futuro.at(-1)!);
    refazer((f) => f.slice(0, -1));
  }, [doc, futuro]);

  useEffect(() => {
    const tecla = (e: KeyboardEvent) => {
      const alvo = e.target as HTMLElement | null;
      if (alvo && ["INPUT", "TEXTAREA", "SELECT"].includes(alvo.tagName)) return;
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "z") { e.preventDefault(); if (e.shiftKey) refazerUm(); else desfazer(); }
      else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "y") { e.preventDefault(); refazerUm(); }
      else if (ativa && !ativa.bloqueada && doc && ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].includes(e.key)) {
        e.preventDefault();
        const passo = e.shiftKey ? 10 : 1;
        const dx = e.key === "ArrowLeft" ? -passo : e.key === "ArrowRight" ? passo : 0;
        const dy = e.key === "ArrowUp" ? -passo : e.key === "ArrowDown" ? passo : 0;
        mudar({ ...doc, layers: doc.layers.map((c) => (c === ativa ? { ...c, x: c.x + dx, y: c.y + dy } : c)) });
      } else if (ativa && doc && e.key === "Delete") {
        mudar({ ...doc, layers: doc.layers.filter((c) => c !== ativa) });
        selecionar("");
      }
    };
    window.addEventListener("keydown", tecla);
    return () => window.removeEventListener("keydown", tecla);
  }, [doc, ativa, desfazer, refazerUm, mudar]);

  async function importar(f: File) {
    if (f.name.toLowerCase().endsWith(".sltimage")) {
      const projeto = await abrir(f);
      const novos = new Map<string, ImageBitmap>();
      try {
        let pixels = 0;
        for (const [id, fonte] of projeto.fontes) {
          const imagem = await lerFoto(fonte);
          novos.set(id, imagem);
          pixels += imagem.width * imagem.height;
          if (pixels > 32 * 1024 ** 2) throw new Error("As camadas excedem o limite de memória do editor.");
        }
      } catch (e) { for (const foto of novos.values()) foto.close(); throw e; }
      for (const foto of imagens.current.values()) foto.close();
      imagens.current.clear();
      for (const [id, foto] of novos) imagens.current.set(id, foto);
      arquivos.current = projeto.fontes;
      compositor.current.limpar();
      guardar([]); refazer([]); definir(projeto.doc); selecionar(projeto.doc.layers.at(-1)?.id ?? "");
      return;
    }
    if (f.size > 64 * 1024 ** 2) throw new Error("O limite por arquivo é de 64 MiB.");
    const id = await hash(new Uint8Array(await f.arrayBuffer()));
    const foto = imagens.current.get(id) ?? await lerFoto(f);
    if (!imagens.current.has(id)) {
      const pixels = [...imagens.current.values()].reduce((s, i) => s + i.width * i.height, foto.width * foto.height);
      const bytes = [...arquivos.current.values()].reduce((s, b) => s + b.size, f.size);
      if (pixels > 32 * 1024 ** 2 || bytes > 127 * 1024 ** 2) {
        foto.close();
        throw new Error("As camadas excedem o limite de memória do editor.");
      }
    }
    const c = { ...camada("foto", f.name), asset: id };
    const base = doc ?? documentoNovo(f.name.replace(/\.[^.]+$/, ""), foto.width, foto.height);
    const proximo = { ...base, layers: [...base.layers, c] };
    try { conferirDocumento(proximo); } catch (e) { if (!imagens.current.has(id)) foto.close(); throw e; }
    imagens.current.set(id, foto); arquivos.current.set(id, f);
    mudar(proximo); selecionar(c.id);
  }

  const receberDoPlayer = useEffectEvent((file: File) => void executar(() => importar(file)));
  useEffect(() => {
    let active = true;
    queueMicrotask(() => {
      if (!active) return;
      const fromPlayer = takePlayerFile("image-editor");
      if (fromPlayer) receberDoPlayer(fromPlayer);
    });
    return () => { active = false; };
  }, []);

  function acrescentar(c: Camada) {
    if (!doc) return;
    const meio = { ...c, x: Math.round(doc.canvas.width / 2 - (c.forma?.largura ?? 160) / 2), y: Math.round(doc.canvas.height / 2 - (c.forma?.altura ?? 40) / 2) };
    mudar({ ...doc, layers: [...doc.layers, meio] });
    selecionar(meio.id);
  }
  /** Troca a foto da camada pelo recorte com fundo transparente; a original fica oculta logo abaixo. */
  function removerFundo() {
    if (!doc || !ativa || ativa.tipo !== "foto" || !ativa.asset) return;
    if (doc.layers.length >= 64) { avisar("O limite é de 64 camadas."); return; }
    const c = ativa;
    void executar(async () => {
      const foto = imagens.current.get(c.asset!);
      if (!foto) throw new Error("A foto desta camada não está carregada.");
      const png = await removerFundoDaFoto(foto);
      const id = await hash(new Uint8Array(await png.arrayBuffer()));
      if (!imagens.current.has(id)) imagens.current.set(id, await createImageBitmap(png));
      arquivos.current.set(id, png);
      const original = { ...structuredClone(c), id: crypto.randomUUID(), nome: `${c.nome} (original)`, visivel: false };
      const lista = doc.layers.flatMap((x) => (x.id === c.id ? [original, { ...x, asset: id }] : [x]));
      mudar({ ...doc, layers: lista });
    });
  }

  /** Põe as camadas do retoque logo acima da foto escolhida e deixa o pincel pronto para revelar o efeito. */
  function retocar(camadas: Camada[]) {
    if (!doc || !ativa) return;
    if (doc.layers.length + camadas.length > 64) { avisar("O limite é de 64 camadas."); return; }
    const lista = [...doc.layers];
    lista.splice(lista.indexOf(ativa) + 1, 0, ...camadas);
    try { mudar({ ...doc, layers: lista }); } catch (e) { avisar(e instanceof Error ? e.message : "Retoque recusado."); return; }
    selecionar(camadas.at(-1)!.id);
    ajustarPincel((p) => ({ ...p, apagar: false }));
    usarFerramenta("pincel");
  }
  function mover(delta: number) {
    if (!doc || !ativa) return;
    const lista = [...doc.layers];
    const i = lista.indexOf(ativa);
    if (i + delta < 0 || i + delta >= lista.length) return;
    [lista[i], lista[i + delta]] = [lista[i + delta], lista[i]];
    mudar({ ...doc, layers: lista });
  }
  function duplicar() {
    if (!doc || !ativa || doc.layers.length >= 64) return;
    const copia = { ...structuredClone(ativa), id: crypto.randomUUID(), nome: `${ativa.nome} (cópia)`, x: ativa.x + 20, y: ativa.y + 20 };
    const lista = [...doc.layers];
    lista.splice(lista.indexOf(ativa) + 1, 0, copia);
    mudar({ ...doc, layers: lista });
    selecionar(copia.id);
  }

  const tamanhoDaFoto = (asset?: string): [number, number] | null => {
    const foto = asset ? imagens.current.get(asset) : undefined;
    return foto ? [foto.width, foto.height] : null;
  };
  function comecarRecorte(forma: FormaDoRecorte) {
    if (!doc) return;
    const { width: w, height: h } = doc.canvas;
    const novo = recorteNovo(w, h);
    definirRecorte(forma === "circulo" ? { ...novo, forma, proporcao: 1, area: areaTravada(w, h, 1) } : { ...novo, forma });
  }
  function aplicarRecorte() {
    if (!doc || !recorte) return;
    const r = recorte;
    void executar(async () => {
      const feito = r.forma === "retangulo" ? { documento: recortarRetangulo(doc, r.area, tamanhoDaFoto), puladas: 0 }
        : r.forma === "circulo" ? recortarElipse(doc, r.area, tamanhoDaFoto) : recortarLivre(doc, r.contorno, tamanhoDaFoto);
      mudar(feito.documento);
      definirRecorte(null);
      if (feito.puladas) avisar(t("Recortado. {0} camada(s) já tinham máscara e ficaram com a delas.", feito.puladas));
    });
  }
  function mudarTamanho(largura: number, altura: number) {
    if (doc) void executar(async () => mudar(enquadrar(doc, largura, altura, tamanhoDaFoto)));
  }
  function fundoSem(cor: string | null) {
    if (!doc) return;
    const novo = semFundoDaFoto(doc);
    novo.canvas.fundo = cor;
    void executar(async () => mudar(novo));
  }
  function fundoDaPropriaFoto(efeito: EfeitoDoFundo, intensidade: number) {
    if (doc) void executar(async () => mudar(fundoDaFoto(doc, efeito, intensidade, tamanhoDaFoto, crypto.randomUUID())));
  }

  /** Coordenadas da tela (pixels do documento) a partir do evento. */
  function pontoDoEvento(e: React.PointerEvent<HTMLCanvasElement>): Ponto {
    const r = e.currentTarget.getBoundingClientRect();
    return [((e.clientX - r.left) / r.width) * e.currentTarget.width, ((e.clientY - r.top) / r.height) * e.currentTarget.height];
  }
  function comecar(e: React.PointerEvent<HTMLCanvasElement>) {
    if (!doc || !ativa || ativa.bloqueada) return;
    e.currentTarget.setPointerCapture(e.pointerId);
    const p = pontoDoEvento(e);
    if (ferramenta === "remover" && ativa.tipo !== "foto") { avisar("Remover objeto funciona numa camada de foto: escolha a foto nas camadas."); return; }
    gesto.current = { inicio: p, original: ativa, antes: doc, traco: ferramenta !== "mover" ? [p] : undefined };
    if (ferramenta === "remover") rastro.current?.setAttribute("points", p.join(","));
  }
  function arrastar(e: React.PointerEvent<HTMLCanvasElement>) {
    const g = gesto.current;
    if (!g || !doc) return;
    const p = pontoDoEvento(e);
    if (g.traco) {
      g.traco.push(p);
      if (ferramenta === "remover") rastro.current?.setAttribute("points", g.traco.map((q) => q.join(",")).join(" "));
      else { g.ultimo = comTraco(doc, g.original.id, g.traco); definir(g.ultimo); }
      return;
    }
    const dx = Math.round(p[0] - g.inicio[0]);
    const dy = Math.round(p[1] - g.inicio[1]);
    g.ultimo = { ...doc, layers: doc.layers.map((c) => (c.id === g.original.id ? { ...c, x: limitar(g.original.x + dx, -32768, 32768), y: limitar(g.original.y + dy, -32768, 32768) } : c)) };
    definir(g.ultimo);
  }
  function soltar() {
    const g = gesto.current;
    gesto.current = null;
    if (!g || !doc) return;
    if (ferramenta === "remover" && g.traco) {
      const pontos = g.traco;
      void executar(async () => {
        try {
          const c = g.original;
          const foto = c.asset ? imagens.current.get(c.asset) : undefined;
          if (!foto) throw new Error("A foto desta camada não está carregada.");
          const png = await removerDaFoto(c, foto, [{ pontos, raio: borracha }], doc.canvas.width, doc.canvas.height);
          const id = await hash(new Uint8Array(await png.arrayBuffer()));
          if (!imagens.current.has(id)) imagens.current.set(id, await createImageBitmap(png));
          arquivos.current.set(id, png);
          mudar({ ...doc, layers: doc.layers.map((x) => (x.id === c.id ? { ...x, asset: id } : x)) });
        } finally { rastro.current?.setAttribute("points", ""); }
      });
      return;
    }
    // Um toque sem arraste também pinta um ponto.
    if (g.traco && !g.ultimo) g.ultimo = comTraco(doc, g.original.id, g.traco);
    try { mudar(g.ultimo ?? doc, g.antes); } catch (e) { definir(g.antes); avisar(e instanceof Error ? e.message : "Movimento recusado."); }
  }
  function comTraco(d: Documento, id: string, pontos: Ponto[]): Documento {
    return { ...d, layers: d.layers.map((c) => {
      if (c.id !== id) return c;
      const tracos = c.mascara?.tipo === "pincel" ? c.mascara.tracos : [];
      // Numa máscara invertida (retoques e maquiagem) o pincel pinta ao contrário.
      const invertida = (gesto.current?.original.mascara ?? c.mascara)?.tipo === "pincel" && !!(gesto.current?.original.mascara ?? c.mascara)?.invertida;
      const novo = { pontos: pontos.map(([x, y]) => [Math.round(x * 10) / 10, Math.round(y * 10) / 10] as Ponto), raio: pincel.raio, dureza: pincel.dureza,
        apagar: apagarNaMascara(pincel.apagar, invertida) };
      const base = gesto.current?.original.mascara?.tipo === "pincel" ? gesto.current.original.mascara.tracos : tracos;
      return { ...c, mascara: { tipo: "pincel", invertida: c.mascara?.invertida ?? false, tracos: [...base, novo] } };
    }) };
  }


  async function exportar() {
    if (!doc || !tela.current) return;
    if (!pro && restanteHoje(plano, "editor") === 0) throw new Error("Você usou as 3 exportações de hoje do estúdio de imagem no plano grátis. Amanhã elas voltam; no Pro não há limite.");
    let renderDoPlugin: Blob | undefined;
    if (usarPlugin && aceitaProjeto) {
      const pacote = await salvar(doc, arquivos.current);
      const arquivo = new File([pacote], "projeto.sltimage", { type: pacote.type });
      let trabalho = await plugin.cliente.converterArquivo(arquivo, { operation: "image.renderProject", OutputFormat: usarAmpliador ? "png" : formato });
      while (!trabalho.encerrado) {
        await new Promise((resolve) => setTimeout(resolve, 600));
        trabalho = await plugin.cliente.consultar(trabalho.id);
      }
      const saida = trabalho.arquivos[0];
      if (!saida) throw new Error(trabalho.erro || trabalho.mensagem || "O plugin não produziu a imagem.");
      const resposta = await fetch(plugin.cliente.enderecoDoArquivo(trabalho.id, saida.indice, trabalho.chaveDoArquivo));
      if (!resposta.ok) throw new Error("Falha ao baixar a exportação do plugin.");
      renderDoPlugin = await resposta.blob();
      if (!usarAmpliador) {
        const nomePlugin = doc.title + "." + formato;
        definirUltimoExportado(new File([renderDoPlugin], nomePlugin, { type: renderDoPlugin.type || `image/${formato === "jpg" ? "jpeg" : formato}` }));
        baixar(renderDoPlugin, nomePlugin);
        if (!pro) registrarUso("editor");
        return;
      }
    }
    const ctx = tela.current.getContext("2d");
    if (!ctx) throw new Error("Canvas indisponível.");
    const { achatar, codificar, decodificar } = await import("@/lib/converter/motores/imagem");
    let pixels = renderDoPlugin ? await decodificar(renderDoPlugin, "png") : ctx.getImageData(0, 0, doc.canvas.width, doc.canvas.height);
    if (usarAmpliador) {
      const { ampliarComSlti } = await import("@/lib/image-editor/ampliador");
      pixels = await ampliarComSlti(pixels);
    }
    const tipo = formato as "jxl" | "png" | "jpg" | "webp";
    // Sem perdas, acima de 4 MP o esforço 5 grava em menos da metade do tempo do 7, com arquivo ~2% maior.
    let dados: ArrayBuffer;
    try {
      dados = tipo === "jxl"
        ? await (await import("@/lib/image-editor/exportar-jxl")).jxlNoWorker(pixels, 100, { perfilJxl: "sem-perdas", esforcoJxl: pixels.width * pixels.height > 4e6 ? 5 : 7 })
        : await codificar(tipo === "jpg" ? achatar(pixels, "#ffffff") : pixels, tipo, 92);
    } catch (e) {
      const { SemMemoriaParaJxl } = await import("@/lib/image-editor/exportar-jxl");
      if (e instanceof SemMemoriaParaJxl) throw new Error(t("O navegador ficou sem memória para gravar {0} × {1} px em JPEG XL. Exporte em PNG, diminua o tamanho da imagem ou use o plugin ou o aplicativo.", e.largura, e.altura));
      throw e;
    }
    const nomeFinal = doc.title + (usarAmpliador ? "-2x." : ".") + tipo;
    const blobFinal = new Blob([dados], { type: "image/" + (tipo === "jpg" ? "jpeg" : tipo) });
    definirUltimoExportado(new File([blobFinal], nomeFinal, { type: blobFinal.type }));
    baixar(blobFinal, nomeFinal);
    if (!pro) registrarUso("editor");
  }

  const m = ativa?.mascara ?? null;
  const definirMascara = (nova: Mascara | null) => editar({ mascara: nova });
  const hsl = ativa?.ajustes.hsl ?? null;
  const largura = doc?.canvas.width ?? 1;
  const altura = doc?.canvas.height ?? 1;

  return <main className="foto-editor">{titulo === "Estúdio de Imagem" && <OsTresEstudios atual="imagem" />}<header><div><h1><Texto mensagem={titulo} /></h1></div>
    <p><Texto mensagem={"SDR · sRGB · 8 bits"} />{pronto && !pro && <> · {restanteHoje(plano, "editor") ?? 0}<Texto mensagem={" de 3 exportações grátis hoje (contador separado do estúdio de vídeo)"} /></>}</p></header>
    <fieldset disabled={!pronto || ocupado}><legend className="sr-only"><Texto mensagem={"Ferramentas de imagem"} /></legend>
      <div className="foto-barra"><label>{(doc ? <Texto mensagem={"Adicionar foto ou abrir projeto"} /> : <Texto mensagem={"Abrir foto ou projeto"} />)}
        <input type="file" accept=".jpg,.jpeg,.png,.webp,.jxl,.sltimage" onChange={(e) => {
          const f = e.target.files?.[0]; e.target.value = ""; if (f) void executar(() => importar(f));
        }} /></label>
        <button type="button" disabled={!doc || doc.layers.length >= 64} onClick={() => acrescentar({ ...camada("texto", "Texto") })}><Texto mensagem={"+ Texto"} /></button>
        <label><Texto mensagem={"+ Forma"} /><select disabled={!doc || doc.layers.length >= 64} value="" onChange={(e) => {
          const tipo = e.target.value as Forma["tipo"];
          if (!tipo) return;
          const c = camada("forma", ROTULOS_DAS_FORMAS[tipo]);
          acrescentar({ ...c, forma: { ...c.forma!, tipo, pontos: tipo === "poligono" ? poligono(5) : null, altura: tipo === "linha" || tipo === "seta" ? 0 : c.forma!.altura } });
        }}><option value=""><Texto mensagem={"Escolher…"} /></option>{FORMAS.map((f) => <option key={f} value={f}>{ROTULOS_DAS_FORMAS[f]}</option>)}</select></label>
        <AtributosTraduzidos atributos={["title"]}><button type="button" disabled={!historico.length} onClick={desfazer} title="Ctrl+Z"><Texto mensagem={"Desfazer"} /></button></AtributosTraduzidos>
        <AtributosTraduzidos atributos={["title"]}><button type="button" disabled={!futuro.length} onClick={refazerUm} title="Ctrl+Y"><Texto mensagem={"Refazer"} /></button></AtributosTraduzidos>
        <button type="button" disabled={!doc} onClick={() => doc && void executar(async () => mudar(cobrirComOFundo(girarTela(doc, 90), tamanhoDaFoto)))}><Texto mensagem={"Girar a tela 90°"} /></button>
        <AtributosTraduzidos atributos={["aria-label"]}><span className="foto-ferramentas" role="group" aria-label="Ferramenta na tela">
          <button type="button" aria-pressed={ferramenta === "mover"} onClick={() => usarFerramenta("mover")}><Texto mensagem={"Mover"} /></button>
          <button type="button" aria-pressed={ferramenta === "pincel"} disabled={!ativa} onClick={() => usarFerramenta("pincel")}><Texto mensagem={"Pincel de máscara"} /></button>
          <AtributosTraduzidos atributos={["title"]}><button type="button" aria-pressed={ferramenta === "remover"} disabled={ativa?.tipo !== "foto"} onClick={() => usarFerramenta("remover")}
            title="Pinte sobre o que quer tirar da foto: a área é preenchida com o que há em volta"><Texto mensagem={"Remover objeto"} /></button></AtributosTraduzidos></span></AtributosTraduzidos>
        {ferramenta === "remover" && <label><Texto mensagem={"Tamanho da borracha"} /><input type="range" min={2} max={200} value={borracha} onChange={(e) => ajustarBorracha(Number(e.target.value))} /> {borracha}<Texto mensagem={" px"} /></label>}
      </div>
      <div className="foto-area"><AtributosTraduzidos atributos={["aria-label"]}><aside aria-label="Camadas"><h2><Texto mensagem={"Camadas"} /></h2>
        <ol className="foto-camadas">{doc?.layers.toReversed().map((c) =>
          <li key={c.id}><button type="button" aria-pressed={c.id === selecionada} onClick={() => selecionar(c.id)}>{c.nome}{c.recorte ? " ↳" : ""}</button>
            <button type="button" aria-label={c.visivel ? `Ocultar ${c.nome}` : `Mostrar ${c.nome}`} onClick={() => mudar({ ...doc, layers: doc.layers.map((x) => (x === c ? { ...x, visivel: !x.visivel } : x)) })}>{c.visivel ? "👁" : "⊘"}</button>
            <button type="button" aria-label={c.bloqueada ? `Desbloquear ${c.nome}` : `Bloquear ${c.nome}`} onClick={() => mudar({ ...doc, layers: doc.layers.map((x) => (x === c ? { ...x, bloqueada: !x.bloqueada } : x)) })}>{c.bloqueada ? "🔒" : "🔓"}</button></li>)}</ol>
        {ativa && <div className="foto-acoes"><button type="button" onClick={() => mover(1)}><Texto mensagem={"Para frente"} /></button><button type="button" onClick={() => mover(-1)}><Texto mensagem={"Para trás"} /></button>
          <button type="button" onClick={duplicar}><Texto mensagem={"Duplicar"} /></button>
          <button type="button" onClick={() => { if (doc) { mudar({ ...doc, layers: doc.layers.filter((c) => c !== ativa) }); selecionar(""); } }}><Texto mensagem={"Excluir"} /></button></div>}
      </aside></AtributosTraduzidos><section aria-label={doc ? t("Prévia da composição, {0} × {1} px", largura, altura) : t("Prévia")}>{doc ? <div className="foto-palco">
        <canvas ref={tela} aria-label={doc.title} onPointerDown={comecar} onPointerMove={arrastar} onPointerUp={soltar} onPointerCancel={soltar}
          style={{ cursor: ferramenta !== "mover" ? "crosshair" : ativa && !ativa.bloqueada ? "move" : "default" }} />
        <svg viewBox={`0 0 ${largura} ${altura}`} aria-hidden="true"><polygon ref={contorno} />
          <polyline ref={rastro} className="foto-rastro" strokeWidth={2 * borracha} /></svg>
        {recorte && recorte.largura === largura && recorte.altura === altura && <SobreposicaoDoRecorte estado={recorte} mudar={(f) => definirRecorte((e) => e && f(e))} />}
      </div> :
        <div><h2><Texto mensagem={"Abra sua imagem"} /></h2><p><Texto mensagem={"JPEG, PNG, WebP, JPEG XL ou projeto .sltimage"} /></p>
          {projetosLocais.length > 0 && <div style={{ marginTop: 12, display: "grid", gap: 6 }}>
            <strong><Texto mensagem={"Projetos salvos e sincronizados"} /></strong>
            <PesquisaDeProjetos valor={pesquisaDeProjetos} mudar={setPesquisaDeProjetos} />
            {projetosLocais.filter((p) => combinaComAPesquisa(p.title, pesquisaDeProjetos)).map((p) => (
              <span key={p.id} style={{ display: "flex", gap: 6 }}>
                <button type="button" className="button" style={{ flex: 1 }} onClick={() => void executar(() => abrirDaBiblioteca(p.id))}>{p.title}</button>
                <button type="button" className="button" aria-label={t("Excluir {0}", p.title)} onClick={() => setExcluindoImagem({ id: p.id, titulo: p.title })}>✕</button>
              </span>
            ))}
            {excluindoImagem && <DialogoDeExclusaoNoEstudio alvo={excluindoImagem}
              apagarLocal={() => deleteImageProjectFromOpfs(excluindoImagem.id)}
              aoConcluir={(msg) => { setExcluindoImagem(null); definirProjetosLocais((l) => l.filter((x) => x.id !== excluindoImagem.id)); setAvisoDeExclusao(msg); }}
              cancelar={() => setExcluindoImagem(null)} />}
            {avisoDeExclusao && <p role="status">{avisoDeExclusao}</p>}
          </div>}
        </div>}</section>
      <AtributosTraduzidos atributos={["aria-label"]}><aside aria-label="Propriedades da camada">{doc && <details open><summary><Texto mensagem={"Composição"} /></summary>
        <p className="foto-dica"><Texto mensagem={"Recorte na foto, mude o tamanho da imagem e escolha o fundo."} /></p>
        {recorte && recorte.largura === largura && recorte.altura === altura
          ? <ControlesDoRecorte estado={recorte} mudar={definirRecorte} aplicar={aplicarRecorte} cancelar={() => definirRecorte(null)} />
          : <div className="foto-chips">
            <button type="button" onClick={() => comecarRecorte("retangulo")}><Texto mensagem={"Recortar em retângulo"} /></button>
            <button type="button" onClick={() => comecarRecorte("circulo")}><Texto mensagem={"Recortar em círculo"} /></button>
            <button type="button" onClick={() => comecarRecorte("livre")}><Texto mensagem={"Recortar à mão livre"} /></button></div>}
        <ControlesDoTamanho largura={largura} altura={altura} mudar={mudarTamanho} />
        <ControlesDoFundo doc={doc} semFundo={fundoSem} daFoto={fundoDaPropriaFoto} />
      </details>}
        <h2><Texto mensagem={"Propriedades"} /></h2>{ativa && <fieldset className="foto-props" disabled={ativa.bloqueada}><legend className="sr-only">{ativa.nome}</legend>
          {ativa.tipo === "foto" && doc && <details open><summary><Texto mensagem={"Retoques e maquiagem"} /></summary>
            <AtributosTraduzidos atributos={["title"]}><button type="button" onClick={removerFundo} title="Recorta a pessoa ou o objeto principal; a foto original fica oculta logo abaixo"><Texto mensagem={"Remover o fundo da foto"} /></button></AtributosTraduzidos>
            <p className="foto-dica"><Texto mensagem={"Cada retoque vira uma camada escondida sobre a foto: pinte com o pincel onde quer o efeito. A intensidade fica na opacidade."} /></p>
            <label><Texto mensagem={"Retoque"} /><select value="" onChange={(e) => { const id = e.target.value; if (id) retocar([camadaDoRetoque(id, ativa, doc.canvas, crypto.randomUUID())]); }}>
              <option value=""><Texto mensagem={"Escolher…"} /></option>
              <optgroup label="Rosto">{RETOQUES.filter((r) => r.grupo === "rosto").map((r) => <option key={r.id} value={r.id} title={r.dica}><Texto mensagem={r.rotulo} /></option>)}</optgroup>
              <optgroup label="Maquiagem">{RETOQUES.filter((r) => r.grupo === "maquiagem").map((r) => <option key={r.id} value={r.id} title={r.dica}><Texto mensagem={r.rotulo} /></option>)}</optgroup></select></label>
            <label><Texto mensagem={"Maquiagem pronta"} /><select value="" onChange={(e) => {
              const id = e.target.value;
              const m = MAQUIAGENS.find((x) => x.id === id);
              if (m) retocar(camadasDaMaquiagem(id, ativa, doc.canvas, m.itens.map(() => crypto.randomUUID())));
            }}><option value=""><Texto mensagem={"Escolher…"} /></option>{MAQUIAGENS.map((m) => <option key={m.id} value={m.id}><Texto mensagem={m.rotulo} /></option>)}</select></label></details>}
          <details open><summary><Texto mensagem={"Camada"} /></summary>
            <label><Texto mensagem={"Nome"} /><input value={ativa.nome} maxLength={512} onChange={(e) => editar({ nome: e.target.value })} /></label>
            <Faixa rotulo="Opacidade" valor={ativa.opacidade} min={0} max={1} passo={0.01} mudar={(v) => editar({ opacidade: v })} />
            <label><Texto mensagem={"Modo de mistura"} /><select value={ativa.mistura} onChange={(e) => editar({ mistura: e.target.value as Camada["mistura"] })}>
              {MISTURAS.map((m) => <option key={m} value={m}>{ROTULOS_DAS_MISTURAS[m]}</option>)}</select></label>
            <label className="foto-opcao"><input type="checkbox" checked={ativa.recorte} onChange={(e) => editar({ recorte: e.target.checked })} /><Texto mensagem={"Recortar pela camada de baixo"} /></label>
          </details>
          <details open><summary><Texto mensagem={"Posição e forma"} /></summary>
            <Numero rotulo="Posição X" valor={ativa.x} min={-32768} max={32768} mudar={(v) => editar({ x: v })} />
            <Numero rotulo="Posição Y" valor={ativa.y} min={-32768} max={32768} mudar={(v) => editar({ y: v })} />
            <Faixa rotulo="Escala" valor={ativa.escala} min={0.01} max={8} passo={0.01} mudar={(v) => editar({ escala: v })} />
            <Faixa rotulo="Rotação (°)" valor={ativa.angulo} min={-180} max={180} passo={1} mudar={(v) => editar({ angulo: v })} />
            <details><summary><Texto mensagem={"Perspectiva (cantos)"} /></summary>
              {["Superior esquerdo", "Superior direito", "Inferior direito", "Inferior esquerdo"].map((nome, i) => <div key={nome} className="foto-par">
                <Numero rotulo={`${nome} X`} valor={ativa.perspectiva?.[i * 2] ?? 0} min={-32768} max={32768} mudar={(v) => {
                  const p = [...(ativa.perspectiva ?? new Array(8).fill(0))]; p[i * 2] = v; editar({ perspectiva: p.every((x) => x === 0) ? null : p });
                }} />
                <Numero rotulo={`${nome} Y`} valor={ativa.perspectiva?.[i * 2 + 1] ?? 0} min={-32768} max={32768} mudar={(v) => {
                  const p = [...(ativa.perspectiva ?? new Array(8).fill(0))]; p[i * 2 + 1] = v; editar({ perspectiva: p.every((x) => x === 0) ? null : p });
                }} /></div>)}
              <button type="button" disabled={!ativa.perspectiva} onClick={() => editar({ perspectiva: null })}><Texto mensagem={"Tirar a perspectiva"} /></button>
            </details>
          </details>
          {ativa.tipo === "texto" && <details open><summary><Texto mensagem={"Texto"} /></summary>
            <label><Texto mensagem={"Texto"} /><textarea value={ativa.texto} maxLength={4096} rows={3} onChange={(e) => editar({ texto: e.target.value })} /></label>
            <label><Texto mensagem={"Cor"} /><input type="color" value={ativa.cor} onChange={(e) => editar({ cor: e.target.value })} /></label>
            <Numero rotulo="Tamanho" valor={ativa.tamanho ?? 48} min={1} max={4096} mudar={(v) => editar({ tamanho: v })} />
            <label><Texto mensagem={"Fonte"} /><select value={ativa.fonte} onChange={(e) => editar({ fonte: e.target.value as Camada["fonte"] })}>
              {FONTES.map((f) => <option key={f} value={f}>{ROTULOS_DAS_FONTES[f]}</option>)}</select></label>
            <label><Texto mensagem={"Alinhamento"} /><select value={ativa.alinhamento} onChange={(e) => editar({ alinhamento: e.target.value as Camada["alinhamento"] })}>
              {ALINHAMENTOS.map((a) => <option key={a} value={a}>{ROTULOS_DOS_ALINHAMENTOS[a]}</option>)}</select></label>
            <Faixa rotulo="Entrelinha" valor={ativa.entrelinha ?? 1.2} min={0.5} max={4} passo={0.05} mudar={(v) => editar({ entrelinha: v })} />
            <label className="foto-opcao"><input type="checkbox" checked={!!ativa.negrito} onChange={(e) => editar({ negrito: e.target.checked })} /><Texto mensagem={"Negrito"} /></label>
            <label className="foto-opcao"><input type="checkbox" checked={!!ativa.italico} onChange={(e) => editar({ italico: e.target.checked })} /><Texto mensagem={"Itálico"} /></label>
            <label className="foto-opcao"><input type="checkbox" checked={!!ativa.contorno} onChange={(e) => editar({ contorno: e.target.checked ? { cor: "#000000", largura: 3 } : null })} /><Texto mensagem={"Contorno"} /></label>
            {ativa.contorno && <><label><Texto mensagem={"Cor do contorno"} /><input type="color" value={ativa.contorno.cor} onChange={(e) => editar({ contorno: { ...ativa.contorno!, cor: e.target.value } })} /></label>
              <Numero rotulo="Largura do contorno" valor={ativa.contorno.largura} min={0} max={256} mudar={(v) => editar({ contorno: { ...ativa.contorno!, largura: v } })} /></>}
            <label className="foto-opcao"><input type="checkbox" checked={!!ativa.sombra} onChange={(e) => editar({ sombra: e.target.checked ? { cor: "#000000", x: 4, y: 4, desfoque: 6 } : null })} /><Texto mensagem={"Sombra"} /></label>
            {ativa.sombra && <><label><Texto mensagem={"Cor da sombra"} /><input type="color" value={ativa.sombra.cor} onChange={(e) => editar({ sombra: { ...ativa.sombra!, cor: e.target.value } })} /></label>
              <Numero rotulo="Sombra X" valor={ativa.sombra.x} min={-512} max={512} mudar={(v) => editar({ sombra: { ...ativa.sombra!, x: v } })} />
              <Numero rotulo="Sombra Y" valor={ativa.sombra.y} min={-512} max={512} mudar={(v) => editar({ sombra: { ...ativa.sombra!, y: v } })} />
              <Numero rotulo="Desfoque da sombra" valor={ativa.sombra.desfoque} min={0} max={256} mudar={(v) => editar({ sombra: { ...ativa.sombra!, desfoque: v } })} /></>}
          </details>}
          {ativa.tipo === "forma" && ativa.forma && <details open><summary><Texto mensagem={"Forma"} /></summary>
            <label><Texto mensagem={"Tipo"} /><select value={ativa.forma.tipo} onChange={(e) => { const tipo = e.target.value as Forma["tipo"]; editar({ forma: { ...ativa.forma!, tipo, pontos: tipo === "poligono" ? (ativa.forma!.pontos ?? poligono(5)) : null } }); }}>
              {FORMAS.map((f) => <option key={f} value={f}>{ROTULOS_DAS_FORMAS[f]}</option>)}</select></label>
            <Numero rotulo="Largura" valor={ativa.forma.largura} min={1} max={32768} mudar={(v) => editar({ forma: { ...ativa.forma!, largura: v } })} />
            <Numero rotulo="Altura" valor={ativa.forma.altura} min={0} max={32768} mudar={(v) => editar({ forma: { ...ativa.forma!, altura: v } })} />
            {ativa.forma.tipo === "retangulo" && <Numero rotulo="Cantos arredondados" valor={ativa.forma.raio} min={0} max={16384} mudar={(v) => editar({ forma: { ...ativa.forma!, raio: v } })} />}
            {ativa.forma.tipo === "poligono" && <Numero rotulo="Lados" valor={ativa.forma.pontos?.length ?? 5} min={3} max={64} mudar={(v) => editar({ forma: { ...ativa.forma!, pontos: poligono(Math.round(v)) } })} />}
            {ativa.forma.tipo !== "linha" && ativa.forma.tipo !== "seta" && <><label className="foto-opcao"><input type="checkbox" checked={!!ativa.forma.preenchimento} onChange={(e) => editar({ forma: { ...ativa.forma!, preenchimento: e.target.checked ? "#ff7a00" : null } })} /><Texto mensagem={"Preenchimento"} /></label>
              {ativa.forma.preenchimento && <label><Texto mensagem={"Cor"} /><input type="color" value={ativa.forma.preenchimento.slice(0, 7)} onChange={(e) => editar({ forma: { ...ativa.forma!, preenchimento: e.target.value } })} /></label>}</>}
            <label className="foto-opcao"><input type="checkbox" checked={!!ativa.forma.traco} onChange={(e) => editar({ forma: { ...ativa.forma!, traco: e.target.checked ? { cor: "#ffffff", largura: 4 } : null } })} /><Texto mensagem={"Traço"} /></label>
            {ativa.forma.traco && <><label><Texto mensagem={"Cor do traço"} /><input type="color" value={ativa.forma.traco.cor.slice(0, 7)} onChange={(e) => editar({ forma: { ...ativa.forma!, traco: { ...ativa.forma!.traco!, cor: e.target.value } } })} /></label>
              <Numero rotulo="Largura do traço" valor={ativa.forma.traco.largura} min={0.5} max={512} passo={0.5} mudar={(v) => editar({ forma: { ...ativa.forma!, traco: { ...ativa.forma!.traco!, largura: v } } })} /></>}
          </details>}
          {GRUPOS.map((g) => <details key={g.titulo}><summary><Texto mensagem={g.titulo} /></summary>
            {g.itens.map(([k, rotulo, passo]) => <Faixa key={k} rotulo={rotulo} valor={ativa.ajustes[k] as number} min={LIMITES_DOS_AJUSTES[k][0]} max={LIMITES_DOS_AJUSTES[k][1]} passo={passo} mudar={(v) => editarAjustes({ [k]: v })} />)}
          </details>)}
          <details><summary><Texto mensagem={"Curvas"} /></summary>
            {(["rgb", "r", "g", "b"] as const).map((canal) => <label key={canal}>{(canal === "rgb" ? <Texto mensagem={"Todos os canais"} /> : <Texto mensagem={"Canal {0}"} partes={[String(canal.toUpperCase())]} />)}
              <select value={CURVAS_PRONTAS.find((c) => JSON.stringify(c.pontos) === JSON.stringify(ativa.ajustes.curvas?.[canal] ?? null))?.id ?? "personalizada"}
                onChange={(e) => {
                  const pontos = CURVAS_PRONTAS.find((c) => c.id === e.target.value)?.pontos ?? null;
                  const curvas = { ...(ativa.ajustes.curvas ?? {}), [canal]: pontos };
                  editarAjustes({ curvas: Object.values(curvas).some(Boolean) ? curvas : null });
                }}>{CURVAS_PRONTAS.map((c) => <option key={c.id} value={c.id}><Texto mensagem={c.rotulo} /></option>)}<option value="personalizada" disabled><Texto mensagem={"Personalizada"} /></option></select></label>)}
          </details>
          <details><summary><Texto mensagem={"Cor por faixa (HSL)"} /></summary>
            <label className="foto-opcao"><input type="checkbox" checked={!!hsl} onChange={(e) => editarAjustes({ hsl: e.target.checked ? FAIXAS_HSL.map(() => ({ h: 0, s: 0, l: 0 })) : null })} /><Texto mensagem={"Ajustar cada faixa de cor"} /></label>
            {hsl && FAIXAS_HSL.map((f, i) => <fieldset key={f.id} className="foto-hsl"><legend>{f.id[0].toUpperCase() + f.id.slice(1)}</legend>
              <Faixa rotulo="Matiz" valor={hsl[i].h} min={-180} max={180} passo={1} mudar={(v) => editarAjustes({ hsl: hsl.map((x, j) => (j === i ? { ...x, h: v } : x)) })} />
              <Faixa rotulo="Saturação" valor={hsl[i].s} min={-1} max={1} passo={0.01} mudar={(v) => editarAjustes({ hsl: hsl.map((x, j) => (j === i ? { ...x, s: v } : x)) })} />
              <Faixa rotulo="Luminância" valor={hsl[i].l} min={-1} max={1} passo={0.01} mudar={(v) => editarAjustes({ hsl: hsl.map((x, j) => (j === i ? { ...x, l: v } : x)) })} />
            </fieldset>)}
          </details>
          <button type="button" onClick={() => editar({ ajustes: { ...AJUSTES_NEUTROS } })}><Texto mensagem={"Redefinir os ajustes"} /></button>
          <details><summary><Texto mensagem={"Máscara"} /></summary>
            <label><Texto mensagem={"Tipo"} /><select value={m?.tipo ?? "nenhuma"} onChange={(e) => {
              const tipo = e.target.value;
              if (tipo === "nenhuma") definirMascara(null);
              else if (tipo === "linear") definirMascara({ tipo, invertida: false, x0: 0, y0: altura / 2, x1: largura, y1: altura / 2 });
              else if (tipo === "radial") definirMascara({ tipo, invertida: false, cx: largura / 2, cy: altura / 2, rx: largura / 3, ry: altura / 3, suavidade: 0.5 });
              else { definirMascara({ tipo: "pincel", invertida: false, tracos: [] }); usarFerramenta("pincel"); }
            }}><option value="nenhuma"><Texto mensagem={"Nenhuma"} /></option><option value="linear"><Texto mensagem={"Gradiente linear"} /></option><option value="radial"><Texto mensagem={"Gradiente radial"} /></option><option value="pincel"><Texto mensagem={"Pincel"} /></option></select></label>
            {m && <label className="foto-opcao"><input type="checkbox" checked={m.invertida} onChange={(e) => definirMascara({ ...m, invertida: e.target.checked })} /><Texto mensagem={"Inverter"} /></label>}
            {m?.tipo === "linear" && <>{(["x0", "y0", "x1", "y1"] as const).map((k) => <Numero key={k} rotulo={{ x0: "Início X", y0: "Início Y", x1: "Fim X", y1: "Fim Y" }[k]} valor={m[k]} min={-4 * Math.max(largura, altura)} max={4 * Math.max(largura, altura)} mudar={(v) => definirMascara({ ...m, [k]: v })} />)}</>}
            {m?.tipo === "radial" && <>{(["cx", "cy", "rx", "ry"] as const).map((k) => <Numero key={k} rotulo={{ cx: "Centro X", cy: "Centro Y", rx: "Raio horizontal", ry: "Raio vertical" }[k]} valor={m[k]} min={k.startsWith("r") ? 1 : -4 * Math.max(largura, altura)} max={4 * Math.max(largura, altura)} mudar={(v) => definirMascara({ ...m, [k]: v })} />)}
              <Faixa rotulo="Suavidade" valor={m.suavidade} min={0} max={1} passo={0.01} mudar={(v) => definirMascara({ ...m, suavidade: v })} /></>}
            {m?.tipo === "pincel" && <>
              <p className="foto-dica"><Texto mensagem={"Com “Pincel de máscara” ligado, pinte na tela: esconder apaga a camada, revelar traz de volta."} /></p>
              <AtributosTraduzidos atributos={["aria-label"]}><div className="foto-ferramentas" role="group" aria-label="Modo do pincel"><button type="button" aria-pressed={pincel.apagar} onClick={() => ajustarPincel({ ...pincel, apagar: true })}><Texto mensagem={"Esconder"} /></button>
                <button type="button" aria-pressed={!pincel.apagar} onClick={() => ajustarPincel({ ...pincel, apagar: false })}><Texto mensagem={"Revelar"} /></button></div></AtributosTraduzidos>
              <Faixa rotulo="Tamanho do pincel" valor={pincel.raio} min={1} max={512} passo={1} mudar={(v) => ajustarPincel({ ...pincel, raio: v })} />
              <Faixa rotulo="Dureza" valor={pincel.dureza} min={0} max={1} passo={0.01} mudar={(v) => ajustarPincel({ ...pincel, dureza: v })} />
              <button type="button" disabled={!m.tracos.length} onClick={() => definirMascara({ ...m, tracos: m.tracos.slice(0, -1) })}><Texto mensagem={"Tirar a última pincelada"} /></button>
              <button type="button" disabled={!m.tracos.length} onClick={() => definirMascara({ ...m, tracos: [] })}><Texto mensagem={"Limpar as pinceladas"} /></button></>}
          </details>
        </fieldset>}</aside></AtributosTraduzidos></div>
      <div className="foto-barra"><button type="button" disabled={!doc} onClick={() => void executar(async () => { if (doc) baixar(await salvar(doc, arquivos.current), doc.title + ".sltimage"); })}><Texto mensagem={"Salvar projeto"} /></button>
        <label><Texto mensagem={"Formato de exportação"} /><select value={formato} onChange={(e) => formatoPara(e.target.value)}><option value="jxl"><Texto mensagem={"JPEG XL sem perdas dos pixels"} /></option>
          <option value="png"><Texto mensagem={"PNG"} /></option><option value="jpg"><Texto mensagem={"JPEG"} /></option><option value="webp"><Texto mensagem={"WebP"} /></option></select></label>
        {aceitaProjeto && <label className="foto-opcao"><input type="checkbox" checked={usarPlugin} onChange={(e) => escolherPlugin(e.target.checked)} /><Texto mensagem={"Renderizar no plugin Windows"} /></label>}
        <label className="foto-opcao"><input type="checkbox" disabled={!doc || !ampliadorLiberado} checked={usarAmpliador} onChange={(e) => escolherAmpliacao(e.target.checked)} /><Texto mensagem={"Ampliar 2× na exportação · criação da SLTI (Pro)"} /></label>
        <button type="button" disabled={!doc} onClick={() => void executar(exportar)}><Texto mensagem={"Exportar imagem"} /></button>
        {ultimoExportado && <button type="button" onClick={() => {
          offerPlayerFile("player", ultimoExportado, { kind: "image" });
          router.push("/player");
        }}><Texto mensagem={"Abrir no SLT Player"} /></button>}</div>
    </fieldset><p role="status">{(ocupado ? <Texto mensagem={"Processando no dispositivo…"} /> : erro)}</p>
  </main>;
}

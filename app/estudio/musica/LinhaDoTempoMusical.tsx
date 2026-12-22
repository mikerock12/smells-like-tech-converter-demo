"use client";

import { Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import { useEffect, useRef, useState, type PointerEvent as EventoDoPonteiro } from "react";
import { createPortal } from "react-dom";

import { PERFIS_DO_RESTAURADOR } from "@/packages/converter-core/restaurador.mjs";

import { AJUSTE_MAXIMO_DB, AJUSTE_MINIMO_DB, PASSOS_DA_MUSICA, dbParaLinear, duracaoEmQuadros, novaFaixa, percentualParaVolume, quadroDaBatida, quadrosPorBatida, quadrosPorCompasso, textoDoPan, volumeParaPercentual, type Clipe, type Faixa, type ProjetoMusical } from "@/packages/converter-core/musica.mjs";
import type { EstadoDoMotor } from "@/lib/musica/motor";
import { QUADROS_POR_PICO } from "@/lib/musica/picos";
import { QUADROS_POR_ONDA } from "@/lib/musica/ondas";
import { novoId, type Mudar, type Selecao } from "./CriacaoMusical";
import { AjusteMusical } from "./AjusteMusical";

type Props = {
  projeto: ProjetoMusical;
  picos: Map<string, Float32Array>;
  /** A onda de cada faixa depois de volume, pan e efeitos (colunas de QUADROS_POR_ONDA da linha do tempo). */
  ondas?: Map<string, Float32Array>;
  estado: EstadoDoMotor;
  zoom: number;
  mudar: Mudar;
  irPara: (quadro: number) => void;
  selecao: Selecao;
  selecionar: (s: Selecao | ((s: Selecao) => Selecao)) => void;
  gravando: string | null;
  exportarFaixa: (id: string) => void;
  abrirEfeitos: (id: string) => void;
  /** Reduz o ruído de fundo de um clipe gravado (cria uma mídia nova; Desfazer volta). */
  limparClipe?: (faixaId: string, clipeId: string) => void;
  /** Restaurador (experimental): cria a versão restaurada do clipe, com A/B no menu da faixa. */
  restaurarClipe?: (faixaId: string, clipeId: string, perfil: string) => void;
  aplicarEfeitoAoTrecho?: (faixa: Faixa, clipe: Clipe, inicio: number, fim: number, efeito: string) => Promise<boolean>;
};

export function recortarClipe(clipe: Clipe, inicio: number, fim: number, id = clipe.id): Clipe {
  const deslocamento = inicio - clipe.inicio;
  const duracao = fim - inicio;
  const entradaSuave = Math.min(duracao, Math.max(0, clipe.entradaSuave - deslocamento));
  return { ...clipe, id, inicio, duracao, entradaSuave,
    inicioNaMidia: clipe.inicioNaMidia + Math.round(deslocamento * (clipe.velocidade ?? 1)),
    saidaSuave: Math.min(duracao - entradaSuave, Math.max(0, clipe.saidaSuave - (clipe.inicio + clipe.duracao - fim))) };
}

function mudarFaixa(mudar: Mudar, id: string, f: (faixa: Faixa) => Faixa, juntar?: string) {
  mudar((p) => ({ ...p, faixas: p.faixas.map((faixa) => (faixa.id === id ? f(faixa) : faixa)) }), juntar);
}

/**
 * A onda do clipe como soa: a da faixa processada (volume, pan, ganho do clipe e efeitos), ou, até
 * ela ficar pronta, a da mídia com o volume da faixa e do clipe. Acima de 0 dBFS ela fica vermelha.
 */
function Onda({ picos, onda, clipe, largura, cor, ganho }: { picos: Float32Array | undefined; onda: Float32Array | undefined; clipe: Clipe; largura: number; cor: string; ganho: number }) {
  const tela = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const c = tela.current;
    if (!c) return;
    const w = Math.max(1, Math.min(8192, Math.round(largura)));
    const h = 56;
    c.width = w;
    c.height = h;
    const ctx = c.getContext("2d")!;
    ctx.clearRect(0, 0, w, h);
    const processada = onda && !clipe.mudo ? onda : undefined;
    if (!processada && !picos) return;
    for (let x = 0; x < w; x += 1) {
      let min = 0;
      let max = 0;
      if (processada) {
        const colunas = processada.length / 2;
        const de = clipe.inicio + (x / w) * clipe.duracao;
        const ate = clipe.inicio + ((x + 1) / w) * clipe.duracao;
        for (let k = Math.floor(de / QUADROS_POR_ONDA); k <= Math.min(colunas - 1, Math.floor(ate / QUADROS_POR_ONDA)); k += 1) {
          min = Math.min(min, processada[k * 2]);
          max = Math.max(max, processada[k * 2 + 1]);
        }
      } else if (picos) {
        const colunas = picos.length / 2;
        const de = clipe.inicioNaMidia + (x / w) * clipe.duracao * (clipe.velocidade ?? 1);
        const ate = clipe.inicioNaMidia + ((x + 1) / w) * clipe.duracao * (clipe.velocidade ?? 1);
        for (let k = Math.floor(de / QUADROS_POR_PICO); k <= Math.min(colunas - 1, Math.floor(ate / QUADROS_POR_PICO)); k += 1) {
          min = Math.min(min, picos[k * 2]);
          max = Math.max(max, picos[k * 2 + 1]);
        }
        min *= ganho;
        max *= ganho;
      }
      ctx.fillStyle = max > 1 || min < -1 ? "#ff4d4d" : cor;
      const y0 = ((1 - Math.min(1, Math.max(-1, max))) / 2) * h;
      const y1 = ((1 - Math.min(1, Math.max(-1, min))) / 2) * h;
      ctx.fillRect(x, y0, 1, Math.max(1, y1 - y0));
    }
  }, [picos, onda, clipe.inicio, clipe.inicioNaMidia, clipe.duracao, clipe.velocidade, clipe.mudo, largura, cor, ganho]);
  return <canvas ref={tela} className="musica__onda" aria-hidden />;
}

export default function LinhaDoTempoMusical({ projeto, picos, ondas, estado, zoom, mudar, irPara, selecao, selecionar, gravando, exportarFaixa, abrirEfeitos, limparClipe, restaurarClipe, aplicarEfeitoAoTrecho }: Props) {
  const [perfilDoRestaurador, setPerfilDoRestaurador] = useState("auto");
  const [menu, setMenu] = useState<string | null>(null);
  const [clipeDoMenu, setClipeDoMenu] = useState<string | null>(null);
  const [encaixe, setEncaixe] = useState(true);
  const [trecho, setTrecho] = useState<{ id: string; inicio: number; fim: number } | null>(null);
  const [ganho, setGanho] = useState(-3);
  const [efeito, setEfeito] = useState("passa-alta");
  const [aplicando, setAplicando] = useState(false);
  const [acompanhar, setAcompanhar] = useState(true);
  const rolagem = useRef<HTMLDivElement>(null);
  const [vista, setVista] = useState({ esquerda: 0, largura: 1, total: 1 });
  const arraste = useRef<{ clipe: Clipe; faixa: string; x0: number; ancora: number; mover: boolean } | null>(null);
  const taxa = projeto.taxa;
  const px = (quadro: number) => (quadro / taxa) * zoom;
  const quadroDe = (x: number) => (x / zoom) * taxa;
  const total = Math.max(duracaoEmQuadros(projeto) + taxa * 30, taxa * 60, estado.quadro + taxa * 10);
  const largura = px(total);
  const visiveis = projeto.faixas.filter((f) => !f.oculta);
  const cursorPx = px(estado.quadro);

  // A barra de rolagem acompanha a rolagem da grade (também a feita pelo trackpad ou pela roda).
  const lerVista = () => {
    const r = rolagem.current;
    if (r) setVista({ esquerda: r.scrollLeft, largura: r.clientWidth, total: Math.max(1, r.scrollWidth) });
  };
  useEffect(lerVista, [largura]);
  // Tocando, a linha do tempo acompanha o cursor quando ele sai da parte visível.
  useEffect(() => {
    const r = rolagem.current;
    if (!acompanhar || !estado.tocando || !r) return;
    const cabeca = r.scrollWidth - largura;
    const x = cabeca + cursorPx;
    const visivel = r.clientWidth - cabeca;
    if (visivel <= 0) return;
    if (x < r.scrollLeft + cabeca || x > r.scrollLeft + cabeca + visivel * 0.9) r.scrollLeft = Math.max(0, cursorPx - visivel / 10);
  }, [acompanhar, estado.tocando, cursorPx, largura]);
  const ocultas = projeto.faixas.filter((f) => f.oculta);

  // Régua: compassos, com batidas quando o zoom deixa.
  const porCompasso = quadrosPorCompasso(projeto);
  const compassos = Math.ceil(total / porCompasso);
  const passoDosRotulos = Math.max(1, Math.ceil(40 / px(porCompasso)));

  const ajustarAoTempo = (quadro: number) => {
    if (!encaixe) return Math.max(0, Math.round(quadro));
    const batida = quadrosPorBatida(projeto);
    return Math.max(0, quadroDaBatida(projeto, Math.round(quadro / batida)));
  };

  const comecarArraste = (e: EventoDoPonteiro<HTMLDivElement>, faixa: Faixa, clipe: Clipe) => {
    e.stopPropagation();
    if (e.button !== 0) return;
    selecionar((s) => ({ ...s, faixa: faixa.id, clipe: clipe.id }));
    setTrecho(null);
    if (gravando) return;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
    const ancora = clipe.inicio + Math.min(clipe.duracao, Math.max(0, Math.round(quadroDe(e.clientX - e.currentTarget.getBoundingClientRect().left))));
    arraste.current = { clipe, faixa: faixa.id, x0: e.clientX, ancora, mover: e.ctrlKey };
  };

  const moverArraste = (e: EventoDoPonteiro<HTMLDivElement>) => {
    const a = arraste.current;
    if (!a) return;
    const delta = e.clientX - a.x0;
    if (Math.abs(delta) < 4) { setTrecho(null); e.currentTarget.style.transform = ""; return; }
    if (a.mover) {
      const inicio = ajustarAoTempo(a.clipe.inicio + quadroDe(delta));
      e.currentTarget.style.transform = `translateX(${px(inicio - a.clipe.inicio)}px)`;
      return;
    }
    const outro = Math.min(a.clipe.inicio + a.clipe.duracao, Math.max(a.clipe.inicio, Math.round(a.ancora + quadroDe(delta))));
    setTrecho({ id: a.clipe.id, inicio: Math.min(a.ancora, outro), fim: Math.max(a.ancora, outro) });
  };
  const terminarArraste = (e: EventoDoPonteiro<HTMLDivElement>, cancelar = false) => {
    const a = arraste.current;
    arraste.current = null;
    e.currentTarget.style.transform = "";
    if (cancelar) { setTrecho(null); return; }
    if (!a?.mover || Math.abs(e.clientX - a.x0) < 4) return;
    const inicio = ajustarAoTempo(a.clipe.inicio + quadroDe(e.clientX - a.x0));
    mudarFaixa(mudar, a.faixa, (f) => ({ ...f, clipes: f.clipes.map((c) => c.id === a.clipe.id ? { ...c, inicio } : c) }));
  };

  const selecionado = selecao.clipe ? projeto.faixas.flatMap((f) => f.clipes.map((c) => ({ faixa: f, clipe: c }))).find((x) => x.clipe.id === selecao.clipe) : null;
  const intervalo = trecho && trecho.id === selecionado?.clipe.id && trecho.inicio >= selecionado.clipe.inicio &&
    trecho.fim > trecho.inicio && trecho.fim <= selecionado.clipe.inicio + selecionado.clipe.duracao ? trecho : null;
  const editarTrecho = (acao: "dividir" | "manter" | "excluir" | "ganho") => {
    if (!selecionado || !intervalo) return;
    const { faixa, clipe } = selecionado;
    const partes: Clipe[] = [];
    if (acao !== "manter" && intervalo.inicio > clipe.inicio) partes.push(recortarClipe(clipe, clipe.inicio, intervalo.inicio, novoId("clipe")));
    if (acao !== "excluir") {
      const meio = recortarClipe(clipe, intervalo.inicio, intervalo.fim);
      if (acao === "ganho") meio.ganhoDb = Math.max(-60, Math.min(24, meio.ganhoDb + ganho));
      partes.push(meio);
    }
    const fim = clipe.inicio + clipe.duracao;
    if (acao !== "manter" && intervalo.fim < fim) partes.push(recortarClipe(clipe, intervalo.fim, fim, novoId("clipe")));
    mudarFaixa(mudar, faixa.id, (f) => ({ ...f, clipes: f.clipes.flatMap((c) => c.id === clipe.id ? partes : [c]) }));
    if (acao !== "ganho") setTrecho(null);
    if (acao === "excluir") selecionar((s) => ({ ...s, clipe: null }));
  };
  const faixaDoMenu = menu ? visiveis.find((f) => f.id === menu) : undefined;
  const alternativas = faixaDoMenu?.clipes.filter((c) => !clipeDoMenu || c.id === clipeDoMenu).flatMap((c) => {
    const atual = projeto.midias.find((m) => m.id === c.midia);
    const destino = atual?.restauracao ? atual.origem : projeto.midias.find((m) => m.origem === atual?.id && m.restauracao)?.id;
    return destino ? [{ clipe: c, destino, versao: atual?.restauracao ? "bruta" : "restaurada" }] : [];
  }) ?? [];

  const dividir = () => {
    if (!selecionado) return;
    const { faixa, clipe } = selecionado;
    const corte = Math.round(estado.quadro);
    if (corte <= clipe.inicio || corte >= clipe.inicio + clipe.duracao) return;
    const esquerda = corte - clipe.inicio;
    const a: Clipe = { ...clipe, duracao: esquerda, saidaSuave: Math.min(clipe.saidaSuave, esquerda), entradaSuave: Math.min(clipe.entradaSuave, esquerda) };
    const b: Clipe = { ...clipe, id: novoId("clipe"), inicio: corte, inicioNaMidia: clipe.inicioNaMidia + Math.round(esquerda * (clipe.velocidade ?? 1)), duracao: clipe.duracao - esquerda, entradaSuave: 0, saidaSuave: Math.min(clipe.saidaSuave, clipe.duracao - esquerda) };
    a.saidaSuave = 0;
    mudarFaixa(mudar, faixa.id, (f) => ({ ...f, clipes: f.clipes.flatMap((c) => (c.id === clipe.id ? [a, b] : [c])) }));
  };

  const acaoDaFaixa = (faixa: Faixa, acao: string) => {
    setMenu(null);
    if (acao === "duplicar") {
      mudar((p) => {
        const i = p.faixas.findIndex((f) => f.id === faixa.id);
        const copia: Faixa = { ...structuredClone(faixa), id: novoId("faixa"), nome: `${faixa.nome} (cópia)`, gravar: false, solo: false, clipes: faixa.clipes.map((c) => ({ ...c, id: novoId("clipe") })) };
        return { ...p, faixas: [...p.faixas.slice(0, i + 1), copia, ...p.faixas.slice(i + 1)] };
      });
    } else if (acao === "acima" || acao === "abaixo") {
      mudar((p) => {
        const i = p.faixas.findIndex((f) => f.id === faixa.id);
        const j = acao === "acima" ? i - 1 : i + 1;
        if (j < 0 || j >= p.faixas.length) return p;
        const faixas = [...p.faixas];
        [faixas[i], faixas[j]] = [faixas[j], faixas[i]];
        return { ...p, faixas };
      });
    } else if (acao === "ocultar") mudarFaixa(mudar, faixa.id, (f) => ({ ...f, oculta: true }));
    else if (acao === "remover") {
      if (confirm(`Remover a faixa “${faixa.nome}”? As gravações continuam guardadas e voltam com Desfazer.`)) mudar((p) => ({ ...p, faixas: p.faixas.filter((f) => f.id !== faixa.id) }));
    } else if (acao === "exportar") exportarFaixa(faixa.id);
    else if (acao === "efeitos") abrirEfeitos(faixa.id);
    else if (acao === "barramento") {
      mudar((p) => {
        const id = novoId("bus");
        return { ...p, barramentos: [...p.barramentos, { id, nome: `Bus ${faixa.nome}`, ganhoDb: 0, pan: 0, mudo: false, efeitos: [] }], faixas: p.faixas.map((f) => (f.id === faixa.id ? { ...f, saida: id } : f)) };
      });
    }
  };

  const armar = (faixa: Faixa) => mudar((p) => ({ ...p, faixas: p.faixas.map((f) => ({ ...f, gravar: f.id === faixa.id ? !f.gravar : false })) }));

  return (
    <div className="musica__tempo">
      <div className="musica__barra-do-tempo">
        <button type="button" className="button button--ghost" onClick={() => mudar((p) => ({ ...p, faixas: [...p.faixas, novaFaixa(novoId("faixa"), `Faixa ${p.faixas.length + 1}`, p.faixas.length)] }))}><Texto mensagem={"+ Faixa"} /></button>
        <label className="estudio__chave"><input type="checkbox" checked={encaixe} onChange={(e) => setEncaixe(e.target.checked)} /><Texto mensagem={" Encaixar nas batidas"} /></label>
        <label className="estudio__chave"><input type="checkbox" checked={acompanhar} onChange={(e) => setAcompanhar(e.target.checked)} /><Texto mensagem={" Acompanhar a reprodução"} /></label>
        {ocultas.length > 0 && <span className="estudio__dica"><Texto mensagem={"Ocultas: "} />{ocultas.map((f) => <button key={f.id} type="button" className="estudio__chip" onClick={() => mudarFaixa(mudar, f.id, (x) => ({ ...x, oculta: false }))}>{f.nome}</button>)}</span>}
      </div>
      <div className="musica__barra-de-rolagem">
        <AtributosTraduzidos atributos={["aria-label"]}><input type="range" aria-label="Rolar a linha do tempo" min={0} max={Math.max(0, vista.total - vista.largura)} step={1}
          value={Math.min(vista.esquerda, Math.max(0, vista.total - vista.largura))}
          style={{ ["--musica-vista" as string]: `${Math.min(100, (vista.largura / vista.total) * 100)}%` }}
          onChange={(e) => { const r = rolagem.current; if (r) { r.scrollLeft = Number(e.target.value); lerVista(); } }} /></AtributosTraduzidos>
        <span className="musica__barra-cursor" aria-hidden style={{ left: `${Math.min(100, ((vista.total - largura + cursorPx) / vista.total) * 100)}%` }} />
      </div>
      <div className="musica__rolagem" ref={rolagem} onScroll={lerVista}>
        <div className="musica__grade" style={{ width: `calc(var(--musica-cabeca) + ${largura}px)` }}>
          <AtributosTraduzidos atributos={["aria-label"]}><div className="musica__regua" style={{ marginLeft: "var(--musica-cabeca)", width: largura }} onPointerDown={(e) => irPara(ajustarAoTempo(quadroDe(e.clientX - (e.currentTarget as HTMLElement).getBoundingClientRect().left)))} role="slider" aria-label="Posição" aria-valuenow={Math.round(estado.quadro / taxa)} tabIndex={0}>
            {projeto.loop.fim > projeto.loop.inicio && <div className={`musica__loop${projeto.loop.ligado ? " musica__loop--ligado" : ""}`} style={{ left: px(projeto.loop.inicio), width: px(projeto.loop.fim - projeto.loop.inicio) }} />}
            {projeto.punch.ligado && <AtributosTraduzidos atributos={["title"]}><div className="musica__punch" style={{ left: px(projeto.punch.entrada), width: px(projeto.punch.saida - projeto.punch.entrada) }} title="Punch" /></AtributosTraduzidos>}
            {Array.from({ length: compassos }, (_, i) => i).filter((i) => i % passoDosRotulos === 0).map((i) => (
              <span key={i} className="musica__compasso" style={{ left: px(i * porCompasso) }}>{i + 1}</span>
            ))}
            {projeto.marcadores.map((m) => <span key={m.id} className="musica__marcador" style={{ left: px(m.quadro) }} title={m.nome}>◆ {m.nome}</span>)}
          </div></AtributosTraduzidos>
          {visiveis.map((faixa) => {
            const medidor = estado.medidores[faixa.id];
            const nivel = medidor ? Math.max(medidor[0], medidor[1]) : 0;
            const ativa = selecao.faixa === faixa.id;
            return (
              <div key={faixa.id} className={`musica__faixa${ativa ? " musica__faixa--ativa" : ""}${faixa.mudo ? " musica__faixa--muda" : ""}`}>
                <div className={`musica__cabeca${menu === faixa.id ? " musica__cabeca--menu" : ""}`} role="group" aria-label={`Faixa ${faixa.nome}`} style={{ width: "var(--musica-cabeca)", borderLeftColor: faixa.cor }} onFocusCapture={() => selecionar((s) => ({ ...s, faixa: faixa.id }))} onContextMenu={(e) => { e.preventDefault(); setClipeDoMenu(null); setMenu(faixa.id); }}>
                  <div className="musica__linha">
                    <AtributosTraduzidos atributos={["aria-label"]}><input className="musica__nome" aria-label="Nome da faixa" value={faixa.nome} maxLength={60} onChange={(e) => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, nome: e.target.value }), `nome-${faixa.id}`)} /></AtributosTraduzidos>
                    <button type="button" className="estudio__icone" aria-label={`Mais ações de ${faixa.nome}`} aria-haspopup="menu" aria-expanded={menu === faixa.id} onClick={(e) => { e.stopPropagation(); setClipeDoMenu(null); setMenu(menu === faixa.id ? null : faixa.id); }}>⋯</button>
                  </div>
                  <div className="musica__linha">
                    <AtributosTraduzidos atributos={["title"]}><button type="button" className={`musica__mini musica__mini--rec${faixa.gravar ? " musica__mini--ligado" : ""}`} aria-pressed={faixa.gravar} onClick={() => armar(faixa)} title="Armar para gravar" disabled={!!gravando}><Texto mensagem={"REC"} /></button></AtributosTraduzidos>
                    <AtributosTraduzidos atributos={["title"]}><button type="button" className={`musica__mini${faixa.monitorar ? " musica__mini--ligado" : ""}`} aria-pressed={faixa.monitorar} onClick={() => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, monitorar: !f.monitorar }))} title="Ouvir a entrada ao vivo (use fones)"><Texto mensagem={"MON"} /></button></AtributosTraduzidos>
                    <button type="button" className={`musica__mini musica__mini--solo${faixa.solo ? " musica__mini--ligado" : ""}`} aria-pressed={faixa.solo} onClick={() => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, solo: !f.solo }))}>S</button>
                    <button type="button" className={`musica__mini musica__mini--mudo${faixa.mudo ? " musica__mini--ligado" : ""}`} aria-pressed={faixa.mudo} onClick={() => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, mudo: !f.mudo }))}>M</button>
                    <AtributosTraduzidos atributos={["title"]}><button type="button" className="musica__mini" onClick={() => abrirEfeitos(faixa.id)} title="Efeitos da faixa"><Texto mensagem={"FX"} />{faixa.efeitos.length ? ` ${faixa.efeitos.length}` : ""}</button></AtributosTraduzidos>
                    <span className="musica__nivel" aria-hidden><span style={{ width: `${Math.min(100, Math.max(0, (20 * Math.log10(nivel + 1e-9) + 60) / 60) * 100)}%`, background: nivel >= 1 ? "#e53935" : undefined }} /></span>
                  </div>
                  <div className="musica__linha">
                    <AtributosTraduzidos atributos={["title"]}><div className="musica__rotulo" title="Volume"><Texto mensagem={"Vol "} />{volumeParaPercentual(faixa.ganhoDb)}
                      <AjusteMusical valor={volumeParaPercentual(faixa.ganhoDb)} min={0} max={100} passo={1} rotulo={`volume de ${faixa.nome}`} textoDoValor={`${volumeParaPercentual(faixa.ganhoDb)} de 100`} padrao={100} mudar={(v) => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, ganhoDb: percentualParaVolume(v) }), `vol-${faixa.id}`)} />
                    </div></AtributosTraduzidos>
                    <AtributosTraduzidos atributos={["title"]}><div className="musica__rotulo" title="Pan (duplo clique centraliza)"><Texto mensagem={"Pan "} />{textoDoPan(faixa.pan)}
                      <AjusteMusical valor={faixa.pan} min={-100} max={100} passo={PASSOS_DA_MUSICA.pan} rotulo={`pan de ${faixa.nome}`} textoDoValor={textoDoPan(faixa.pan)} padrao={0} mudar={(v) => mudarFaixa(mudar, faixa.id, (f) => ({ ...f, pan: v }), `pan-${faixa.id}`)} />
                    </div></AtributosTraduzidos>
                  </div>
                </div>
                <div className="musica__pista" style={{ width: largura }} onContextMenu={(e) => { if (e.target === e.currentTarget) { e.preventDefault(); setClipeDoMenu(null); setMenu(faixa.id); } }} onPointerDown={(e) => { if (e.button === 0 && e.target === e.currentTarget) irPara(ajustarAoTempo(quadroDe(e.clientX - e.currentTarget.getBoundingClientRect().left))); }}>
                  {faixa.clipes.map((clipe) => (
                    <div key={clipe.id} className={`musica__clipe${clipe.mudo ? " musica__clipe--mudo" : ""}${selecao.clipe === clipe.id ? " musica__clipe--selecionado" : ""}`}
                      style={{ left: px(clipe.inicio), width: Math.max(2, px(clipe.duracao)), borderColor: faixa.cor }}
                      onPointerDown={(e) => comecarArraste(e, faixa, clipe)} onPointerMove={moverArraste} onPointerUp={(e) => terminarArraste(e)}
                      onPointerCancel={(e) => terminarArraste(e, true)}
                      onContextMenu={(e) => { e.preventDefault(); setClipeDoMenu(clipe.id); setMenu(faixa.id); }}
                      role="button" tabIndex={0} aria-label={`${clipe.nome ?? "Clipe"} em ${(clipe.inicio / taxa).toFixed(2)} s`}>
                      <span className="musica__clipe-nome">{clipe.nome ?? "Clipe"}{(clipe.mudo ? <Texto mensagem={" (mudo)"} /> : "")}</span>
                      <Onda picos={picos.get(clipe.midia)} onda={ondas?.get(faixa.id)} clipe={clipe} largura={px(clipe.duracao)} cor={faixa.cor} ganho={dbParaLinear(faixa.ganhoDb + clipe.ganhoDb)} />
                      {intervalo?.id === clipe.id && <span aria-hidden style={{ position: "absolute", insetBlock: 0,
                        left: px(intervalo.inicio - clipe.inicio), width: px(intervalo.fim - intervalo.inicio),
                        background: "rgba(255, 190, 80, .32)", border: "1px solid #ffbe50", pointerEvents: "none" }} />}
                    </div>
                  ))}
                  {gravando === faixa.id && <div className="musica__gravacao" style={{ left: px(projeto.punch.ligado ? projeto.punch.entrada : estado.quadro), width: 4 }} />}
                </div>
              </div>
            );
          })}
          <div className="musica__cursor" style={{ left: `calc(var(--musica-cabeca) + ${px(estado.quadro)}px)` }} aria-hidden />
        </div>
      </div>
      {faixaDoMenu && createPortal(
        <>
          <AtributosTraduzidos atributos={["aria-label"]}><button type="button" className="musica__menu-fundo" aria-label="Fechar o menu da faixa" onClick={() => setMenu(null)} /></AtributosTraduzidos>
          <div className="musica__menu" role="menu" aria-label={`Ações de ${faixaDoMenu.nome}`}>
            {alternativas.map(({ clipe, destino, versao }) => <button key={clipe.id} type="button" role="menuitem" onClick={() => {
              mudarFaixa(mudar, faixaDoMenu.id, (f) => ({ ...f, clipes: f.clipes.map((c) => c.id === clipe.id ? { ...c, midia: destino } : c) }));
              setMenu(null);
            }}><Texto mensagem={"Alternar para versão "} />{versao}{alternativas.length > 1 ? ` · ${clipe.nome ?? "Clipe"}` : ""}</button>)}
            <button type="button" role="menuitem" onClick={() => { mudarFaixa(mudar, faixaDoMenu.id, (f) => ({ ...f, mudo: !f.mudo })); setMenu(null); }}>{(faixaDoMenu.mudo ? <Texto mensagem={"Desmutar faixa"} /> : <Texto mensagem={"Mutar faixa"} />)}</button>
            <button type="button" role="menuitem" onClick={() => { mudarFaixa(mudar, faixaDoMenu.id, (f) => ({ ...f, solo: !f.solo })); setMenu(null); }}>{(faixaDoMenu.solo ? <Texto mensagem={"Desativar solo"} /> : <Texto mensagem={"Ouvir em solo"} />)}</button>
            <button type="button" role="menuitem" onClick={() => { const nome = prompt("Nome da faixa", faixaDoMenu.nome)?.trim(); if (nome) mudarFaixa(mudar, faixaDoMenu.id, (f) => ({ ...f, nome: nome.slice(0, 60) })); setMenu(null); }}><Texto mensagem={"Renomear faixa"} /></button>
            <button type="button" role="menuitem" onClick={() => { selecionar((s) => ({ ...s, faixa: faixaDoMenu.id, clipe: clipeDoMenu ?? faixaDoMenu.clipes[0]?.id ?? null })); setMenu(null); }}><Texto mensagem={"Propriedades"} /></button>
            {([["duplicar", "Duplicar"], ["acima", "Mover para cima"], ["abaixo", "Mover para baixo"], ["efeitos", "Filtros e efeitos"], ["barramento", "Criar barramento para ela"], ["exportar", "Exportar só esta faixa"], ["ocultar", "Ocultar"], ["remover", "Remover faixa"]] as const).map(([id, rotulo]) => (
              <button key={id} type="button" role="menuitem" onClick={(e) => { e.stopPropagation(); acaoDaFaixa(faixaDoMenu, id); }}><Texto mensagem={rotulo} /></button>
            ))}
          </div>
        </>,
        document.body,
      )}
      {intervalo && selecionado && <AtributosTraduzidos atributos={["aria-label"]}><div className="musica__linha" aria-label="Trecho selecionado">
        <strong>{(intervalo.inicio / taxa).toFixed(3)}–{(intervalo.fim / taxa).toFixed(3)} s</strong>
        <button type="button" className="button button--ghost" onClick={() => editarTrecho("dividir")}><Texto mensagem={"Dividir nas bordas"} /></button>
        <button type="button" className="button button--ghost" onClick={() => editarTrecho("manter")}><Texto mensagem={"Manter só o trecho"} /></button>
        <button type="button" className="button button--ghost" onClick={() => editarTrecho("excluir")}><Texto mensagem={"Excluir trecho"} /></button>
        <label className="musica__campo"><Texto mensagem={"Trecho (dB)"} /><input type="number" min={-60} max={24} value={ganho} onChange={(e) => setGanho(Number(e.target.value))} /></label>
        <button type="button" className="button button--ghost" onClick={() => editarTrecho("ganho")}><Texto mensagem={"Aplicar ganho"} /></button>
        {aplicarEfeitoAoTrecho && <>
          <label className="musica__campo"><Texto mensagem={"Efeito no trecho"} /><select value={efeito} onChange={(e) => setEfeito(e.target.value)}>
            <option value="passa-alta"><Texto mensagem={"Filtro passa-alta"} /></option><option value="passa-baixa"><Texto mensagem={"Filtro passa-baixa"} /></option><option value="compressor"><Texto mensagem={"Compressor"} /></option>
          </select></label>
          <button type="button" className="button button--ghost" disabled={aplicando} onClick={async () => {
            setAplicando(true);
            try {
              if (await aplicarEfeitoAoTrecho(selecionado.faixa, selecionado.clipe, intervalo.inicio, intervalo.fim, efeito)) setTrecho(null);
            } finally { setAplicando(false); }
          }}><Texto mensagem={"Aplicar efeito"} /></button>
        </>}
      </div></AtributosTraduzidos>}
      {selecionado && !intervalo && (
        <div className="musica__clipe-editor">
          <strong>{selecionado.clipe.nome ?? "Clipe"}</strong>
          <label className="musica__campo"><Texto mensagem={"Início (s)"} /><input type="number" step={0.001} min={0} value={(selecionado.clipe.inicio / taxa).toFixed(3)} onChange={(e) => mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.map((c) => (c.id === selecionado.clipe.id ? { ...c, inicio: Math.max(0, Math.round(Number(e.target.value) * taxa)) } : c)) }), "inicio")} /></label>
          <label className="musica__campo"><Texto mensagem={"Ganho (dB)"} /><input type="number" step={0.5} min={-60} max={24} value={selecionado.clipe.ganhoDb} onChange={(e) => mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.map((c) => (c.id === selecionado.clipe.id ? { ...c, ganhoDb: Math.min(24, Number(e.target.value)) } : c)) }), "ganho")} /></label>
          <label className="musica__campo"><Texto mensagem={"Entrada suave (ms)"} /><input type="number" step={10} min={0} value={Math.round((selecionado.clipe.entradaSuave / taxa) * 1000)} onChange={(e) => mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.map((c) => (c.id === selecionado.clipe.id ? { ...c, entradaSuave: Math.min(c.duracao - c.saidaSuave, Math.max(0, Math.round((Number(e.target.value) / 1000) * taxa))) } : c)) }), "entrada")} /></label>
          <label className="musica__campo"><Texto mensagem={"Saída suave (ms)"} /><input type="number" step={10} min={0} value={Math.round((selecionado.clipe.saidaSuave / taxa) * 1000)} onChange={(e) => mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.map((c) => (c.id === selecionado.clipe.id ? { ...c, saidaSuave: Math.min(c.duracao - c.entradaSuave, Math.max(0, Math.round((Number(e.target.value) / 1000) * taxa))) } : c)) }), "saida")} /></label>
          <label className="estudio__chave"><input type="checkbox" checked={!selecionado.clipe.mudo} onChange={(e) => mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.map((c) => (c.id === selecionado.clipe.id ? { ...c, mudo: !e.target.checked } : c)) }))} /><Texto mensagem={" Tomada ativa"} /></label>
          <button type="button" className="button button--ghost" onClick={dividir}><Texto mensagem={"Dividir no cursor"} /></button>
          {limparClipe && <AtributosTraduzidos atributos={["title"]}><button type="button" className="button button--ghost" onClick={() => limparClipe(selecionado.faixa.id, selecionado.clipe.id)} title="Para gravações com chiado, ventilador ou ar-condicionado ao fundo: aprende o ruído nos trechos mais silenciosos e o tira do clipe todo. Numa música já mixada quase nunca ajuda. A original fica guardada (Desfazer volta)."><Texto mensagem={"Reduzir ruído deste clipe"} /></button></AtributosTraduzidos>}
          {restaurarClipe && (
            <span className="musica__linha">
              <AtributosTraduzidos atributos={["aria-label"]}><select aria-label="Tipo de gravação para restaurar" value={perfilDoRestaurador} onChange={(e) => setPerfilDoRestaurador(e.target.value)}>
                {PERFIS_DO_RESTAURADOR.filter((p) => p.id !== "manual").map((p) => <option key={p.id} value={p.id}><Texto mensagem={p.rotulo} /></option>)}
                <option value="lossy+ia"><Texto mensagem={"MP3/AAC + IA (Apollo, baixa 74 MB; lento)"} /></option>
              </select></AtributosTraduzidos>
              <AtributosTraduzidos atributos={["title"]}><button type="button" className="button button--ghost" onClick={() => restaurarClipe(selecionado.faixa.id, selecionado.clipe.id, perfilDoRestaurador)}
                title="Analisa o clipe e trata só o que encontrar (zumbido, estalos, recorte, chiado), neste aparelho. Cria uma versão restaurada com o mesmo volume; o menu da faixa alterna original/restaurada. Não recria o que a gravação perdeu."><Texto mensagem={"Restaurar áudio (experimental)"} /></button></AtributosTraduzidos>
            </span>
          )}
          <button type="button" className="button button--ghost" onClick={() => { mudarFaixa(mudar, selecionado.faixa.id, (f) => ({ ...f, clipes: f.clipes.filter((c) => c.id !== selecionado.clipe.id) })); selecionar((s) => ({ ...s, clipe: null })); }}><Texto mensagem={"Remover clipe"} /></button>
          <span className="estudio__dica"><Texto mensagem={"A mídia original nunca muda: cortar, mover e remover mexem só no clipe."} /></span>
        </div>
      )}
      {selecionado === null && selecao.faixa && (() => {
        const f = projeto.faixas.find((x) => x.id === selecao.faixa);
        if (!f) return null;
        return (
          <div className="musica__clipe-editor">
            <strong>{f.nome}</strong>
            <label className="musica__campo"><Texto mensagem={"Ajuste L (dB)"} /><input type="number" step={0.5} min={AJUSTE_MINIMO_DB} max={AJUSTE_MAXIMO_DB} value={f.ajusteEsquerdoDb} onChange={(e) => mudarFaixa(mudar, f.id, (x) => ({ ...x, ajusteEsquerdoDb: Math.max(AJUSTE_MINIMO_DB, Math.min(AJUSTE_MAXIMO_DB, Number(e.target.value))) }), "ajL")} /></label>
            <label className="musica__campo"><Texto mensagem={"Ajuste R (dB)"} /><input type="number" step={0.5} min={AJUSTE_MINIMO_DB} max={AJUSTE_MAXIMO_DB} value={f.ajusteDireitoDb} onChange={(e) => mudarFaixa(mudar, f.id, (x) => ({ ...x, ajusteDireitoDb: Math.max(AJUSTE_MINIMO_DB, Math.min(AJUSTE_MAXIMO_DB, Number(e.target.value))) }), "ajR")} /></label>
            <label className="musica__campo"><Texto mensagem={"Entrada"} /><select value={f.canaisDeEntrada} onChange={(e) => mudarFaixa(mudar, f.id, (x) => ({ ...x, canaisDeEntrada: Number(e.target.value) }))}><option value={1}><Texto mensagem={"Mono"} /></option><option value={2}><Texto mensagem={"Estéreo"} /></option></select></label>
            <span className="estudio__dica"><Texto mensagem={"O pan move a faixa no estéreo; o ajuste L/R corrige o nível de cada canal sozinho."} /></span>
          </div>
        );
      })()}
    </div>
  );
}

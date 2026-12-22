"use client";

import { useRef, useState } from "react";
import { Texto, useTexto } from "@/app/IdiomaDoSite";
import type { Documento, Ponto } from "@/packages/converter-core/imagem-documento.mjs";
import {
  EFEITOS_DO_FUNDO, PROPORCOES_DA_TELA, PROPORCOES_DO_RECORTE, TAMANHOS_PRONTOS, areaInicial, areaTravada, arrastarAlca, corDoArcoIris,
  empurrar, fotoDeBase, fundoAtual, lerFundo, matizELuz, tamanhoNaProporcao,
  type Alca, type Area, type EfeitoDoFundo,
} from "@/packages/converter-core/imagem-composicao.mjs";

/**
 * A aba Composição do Estúdio de imagem na web: recorte desenhado na própria foto (retângulo com
 * alças, círculo ou contorno livre), tamanho da imagem e fundo (transparente, cor do arco-íris ou a
 * própria foto com efeito). Igual ao Android (ComposicaoNoEditor.kt) e ao Windows.
 */

export type FormaDoRecorte = "retangulo" | "circulo" | "livre";
export interface EstadoDoRecorte { largura: number; altura: number; forma: FormaDoRecorte; area: Area; contorno: Ponto[]; proporcao: number | null }

export const recorteNovo = (largura: number, altura: number): EstadoDoRecorte =>
  ({ largura, altura, forma: "retangulo", area: areaInicial(largura, altura), contorno: [], proporcao: null });

export const recortePronto = (e: EstadoDoRecorte) => e.forma !== "livre" || e.contorno.length >= 3;

function escolherForma(e: EstadoDoRecorte, forma: FormaDoRecorte): EstadoDoRecorte {
  const proporcao = forma === "circulo" ? 1 : null;
  return { ...e, forma, contorno: [], proporcao, area: proporcao ? areaTravada(e.largura, e.altura, proporcao) : e.area };
}

/** Por cima da prévia: escurece o que sai, desenha a forma com alças e deixa arrastar ou desenhar o contorno. */
/** `mudar` recebe uma função: vários movimentos do ponteiro podem chegar antes de a tela redesenhar. */
export function SobreposicaoDoRecorte({ estado, mudar }: { estado: EstadoDoRecorte; mudar: (f: (e: EstadoDoRecorte) => EstadoDoRecorte) => void }) {
  const t = useTexto();
  const svg = useRef<SVGSVGElement>(null);
  const gesto = useRef<{ alca: Alca; anterior: Ponto } | { livre: Ponto[] } | null>(null);
  const { largura: W, altura: H, area: a } = estado;
  const escala = () => { const r = svg.current!.getBoundingClientRect(); return r.width / W; };
  function doc(e: React.PointerEvent): Ponto {
    const r = svg.current!.getBoundingClientRect();
    return [Math.min(W, Math.max(0, ((e.clientX - r.left) / r.width) * W)), Math.min(H, Math.max(0, ((e.clientY - r.top) / r.height) * H))];
  }
  function comecar(e: React.PointerEvent<SVGSVGElement>) {
    e.currentTarget.setPointerCapture(e.pointerId);
    const p = doc(e);
    const s = estado;
    if (s.forma === "livre") { gesto.current = { livre: [p] }; mudar((x) => ({ ...x, contorno: [p] })); return; }
    const alcance = 22 / escala();
    const { esquerda: l, topo: tp, direita: r, base: b } = s.area;
    const pontos: [Alca, number, number][] = [["no", l, tp], ["ne", r, tp], ["so", l, b], ["se", r, b],
      ["n", (l + r) / 2, tp], ["s", (l + r) / 2, b], ["o", l, (tp + b) / 2], ["l", r, (tp + b) / 2]];
    let melhor: Alca | null = null;
    let distancia = Infinity;
    for (const [nome, x, y] of pontos) { const d = Math.hypot(x - p[0], y - p[1]); if (d < distancia) { distancia = d; melhor = nome; } }
    const alca: Alca | null = distancia <= alcance ? melhor : p[0] >= l && p[0] <= r && p[1] >= tp && p[1] <= b ? "mover" : null;
    gesto.current = alca ? { alca, anterior: p } : null;
  }
  function arrastar(e: React.PointerEvent<SVGSVGElement>) {
    const g = gesto.current;
    if (!g) return;
    const p = doc(e);
    if ("livre" in g) {
      const ultimo = g.livre.at(-1)!;
      if (Math.hypot(p[0] - ultimo[0], p[1] - ultimo[1]) >= 2 / escala() && g.livre.length < 1500) {
        g.livre.push(p);
        const contorno = [...g.livre];
        mudar((x) => ({ ...x, contorno }));
      }
      return;
    }
    const dx = p[0] - g.anterior[0];
    const dy = p[1] - g.anterior[1];
    g.anterior = p;
    const alca = g.alca;
    mudar((x) => ({ ...x, area: arrastarAlca(x.area, alca, dx, dy, W, H, x.proporcao) }));
  }
  const soltar = () => { gesto.current = null; };

  const fora = estado.forma === "circulo"
    ? `M${a.esquerda},${(a.topo + a.base) / 2} a${(a.direita - a.esquerda) / 2},${(a.base - a.topo) / 2} 0 1,0 ${a.direita - a.esquerda},0 a${(a.direita - a.esquerda) / 2},${(a.base - a.topo) / 2} 0 1,0 ${-(a.direita - a.esquerda)},0Z`
    : estado.forma === "livre"
      ? (estado.contorno.length >= 3 ? `M${estado.contorno.map((q) => q.join(",")).join("L")}Z` : "")
      : `M${a.esquerda},${a.topo}H${a.direita}V${a.base}H${a.esquerda}Z`;
  // Alças de ~2,5% do lado maior: na prévia (até ~800 px) ficam com uns 20 px.
  const lado = Math.max(W, H) * 0.025;
  const alcas: [number, number][] = [[a.esquerda, a.topo], [a.direita, a.topo], [a.esquerda, a.base], [a.direita, a.base],
    [(a.esquerda + a.direita) / 2, a.topo], [(a.esquerda + a.direita) / 2, a.base], [a.esquerda, (a.topo + a.base) / 2], [a.direita, (a.topo + a.base) / 2]];
  return <svg ref={svg} className="foto-recorte" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={t("Área do recorte: arraste as alças para ajustar")}
    onPointerDown={comecar} onPointerMove={arrastar} onPointerUp={soltar} onPointerCancel={soltar}>
    <path d={`M0,0H${W}V${H}H0Z${fora}`} fillRule="evenodd" className="foto-recorte__fora" />
    {estado.forma === "livre" ? estado.contorno.length >= 2 && <polyline points={estado.contorno.map((q) => q.join(",")).join(" ")} className="foto-recorte__linha" /> : <>
      {estado.forma === "circulo"
        ? <><ellipse cx={(a.esquerda + a.direita) / 2} cy={(a.topo + a.base) / 2} rx={(a.direita - a.esquerda) / 2} ry={(a.base - a.topo) / 2} className="foto-recorte__linha" />
          <rect x={a.esquerda} y={a.topo} width={a.direita - a.esquerda} height={a.base - a.topo} className="foto-recorte__guia" /></>
        : <><rect x={a.esquerda} y={a.topo} width={a.direita - a.esquerda} height={a.base - a.topo} className="foto-recorte__linha" />
          {[1, 2].map((k) => <g key={k} className="foto-recorte__guia">
            <line x1={a.esquerda + ((a.direita - a.esquerda) * k) / 3} x2={a.esquerda + ((a.direita - a.esquerda) * k) / 3} y1={a.topo} y2={a.base} />
            <line y1={a.topo + ((a.base - a.topo) * k) / 3} y2={a.topo + ((a.base - a.topo) * k) / 3} x1={a.esquerda} x2={a.direita} /></g>)}</>}
      {alcas.map(([x, y], i) => { const l = i < 4 ? lado : lado * 0.75; return <rect key={i} x={x - l / 2} y={y - l / 2} width={l} height={l} className="foto-recorte__alca" />; })}
    </>}
  </svg>;
}

function Escolha({ ativo, children, ...resto }: { ativo: boolean; children: React.ReactNode } & React.ButtonHTMLAttributes<HTMLButtonElement>) {
  return <button type="button" aria-pressed={ativo} className="foto-chip" {...resto}>{children}</button>;
}

/** Rótulo, −, valor e +. */
function AjusteFino({ rotulo, valor, menos, mais }: { rotulo: string; valor: string; menos: () => void; mais: () => void }) {
  const t = useTexto();
  return <div className="foto-fino"><span><Texto mensagem={rotulo} /></span>
    <button type="button" aria-label={`${t("Diminuir")} ${t(rotulo)}`} onClick={menos}>−</button>
    <output>{valor}</output>
    <button type="button" aria-label={`${t("Aumentar")} ${t(rotulo)}`} onClick={mais}>+</button></div>;
}

/** Os controles do recorte na tela: forma, proporção, ajuste fino e aplicar/cancelar. */
export function ControlesDoRecorte({ estado, mudar, aplicar, cancelar }:
  { estado: EstadoDoRecorte; mudar: (e: EstadoDoRecorte) => void; aplicar: () => void; cancelar: () => void }) {
  const t = useTexto();
  const [passo, definirPasso] = useState(1);
  const a = estado.area;
  return <div className="foto-composicao">
    <div className="foto-chips">{([["retangulo", "Retângulo"], ["circulo", "Círculo"], ["livre", "Livre"]] as const).map(([id, nome]) =>
      <Escolha key={id} ativo={estado.forma === id} onClick={() => mudar(escolherForma(estado, id))}><Texto mensagem={nome} /></Escolha>)}</div>
    {estado.forma === "livre" && <p className="foto-dica"><Texto mensagem={"Desenhe com o dedo ou o mouse em volta do que deve ficar. Solte para fechar o contorno; desenhe de novo para refazer."} /></p>}
    {estado.forma === "circulo" && <><p className="foto-dica"><Texto mensagem={"Arraste o círculo para mover e as alças quadradas para mudar o tamanho."} /></p>
      <div className="foto-chips">
        <Escolha ativo={estado.proporcao === 1} onClick={() => mudar({ ...estado, proporcao: 1, area: areaTravada(estado.largura, estado.altura, 1) })}><Texto mensagem={"Círculo perfeito"} /></Escolha>
        <Escolha ativo={estado.proporcao === null} onClick={() => mudar({ ...estado, proporcao: null })}><Texto mensagem={"Oval"} /></Escolha></div></>}
    {estado.forma === "retangulo" && <><p className="foto-dica"><Texto mensagem={"Arraste o quadro para mover e as alças quadradas dos cantos e dos lados para mudar o tamanho."} /></p>
      <div className="foto-chips">{PROPORCOES_DO_RECORTE.map(([nome, razao]) =>
        <Escolha key={nome} ativo={estado.proporcao === razao}
          onClick={() => mudar({ ...estado, proporcao: razao, area: razao ? areaTravada(estado.largura, estado.altura, razao) : estado.area })}><Texto mensagem={nome} /></Escolha>)}</div></>}
    {estado.forma !== "livre" && <>
      <div className="foto-fino-titulo"><strong><Texto mensagem={"Ajuste fino"} /></strong>
        {[1, 10].map((p) => <Escolha key={p} ativo={passo === p} onClick={() => definirPasso(p)}>{p}<Texto mensagem={" px"} /></Escolha>)}</div>
      {["Esquerda", "Topo", "Direita", "Base"].map((nome, i) => {
        const valor = [a.esquerda, a.topo, estado.largura - a.direita, estado.altura - a.base][i];
        // O valor é quanto sai daquela borda; + tira mais.
        const sinal = i < 2 ? 1 : -1;
        const mover = (s: number) => mudar({ ...estado, proporcao: null, area: empurrar(a, i as 0 | 1 | 2 | 3, s * passo, estado.largura, estado.altura) });
        return <AjusteFino key={nome} rotulo={nome} valor={t("{0} px", Math.round(valor))} menos={() => mover(-sinal)} mais={() => mover(sinal)} />;
      })}
      <p className="foto-dica">{t("Fica com {0} × {1} px", Math.round(a.direita - a.esquerda), Math.round(a.base - a.topo))}</p></>}
    <div className="foto-chips"><button type="button" className="foto-primario" disabled={!recortePronto(estado)} onClick={aplicar}><Texto mensagem={"Aplicar recorte"} /></button>
      <button type="button" onClick={cancelar}><Texto mensagem={"Cancelar"} /></button></div>
  </div>;
}

const ARCO_IRIS = `linear-gradient(to right, ${Array.from({ length: 13 }, (_, i) => corDoArcoIris(i * 30, 0)).join(", ")})`;

/** Uma barra de cores para tocar ou arrastar (valor de 0 a 1); aplica ao soltar. */
function BarraDeCor({ descricao, fundo, valor, mudar, soltar }: { descricao: string; fundo: string; valor: number; mudar: (v: number) => void; soltar: (v: number) => void }) {
  const t = useTexto();
  const ler = (e: React.PointerEvent<HTMLDivElement>) => { const r = e.currentTarget.getBoundingClientRect(); return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)); };
  const tocando = useRef(false);
  return <div className="foto-barra-de-cor" role="slider" aria-label={t(descricao)} aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(valor * 100)} tabIndex={0}
    style={{ background: fundo }}
    onKeyDown={(e) => { if (e.key === "ArrowLeft" || e.key === "ArrowRight") { e.preventDefault(); soltar(Math.min(1, Math.max(0, valor + (e.key === "ArrowLeft" ? -0.01 : 0.01)))); } }}
    onPointerDown={(e) => { e.currentTarget.setPointerCapture(e.pointerId); tocando.current = true; mudar(ler(e)); }}
    onPointerMove={(e) => { if (tocando.current) mudar(ler(e)); }}
    onPointerUp={(e) => { tocando.current = false; soltar(ler(e)); }}
    onPointerCancel={() => { tocando.current = false; }}>
    <span style={{ left: `${valor * 100}%` }} />
  </div>;
}

/** Escolhe a cor do fundo num arco-íris (tom) e numa barra de escuro a claro, com − e + para o ajuste fino. */
export function SeletorDeCorArcoIris({ inicial, aplicar }: { inicial: string; aplicar: (cor: string) => void }) {
  const t = useTexto();
  const [base, definirBase] = useState(inicial);
  const [[matiz, luz], definir] = useState<[number, number]>(() => matizELuz(inicial));
  if (base !== inicial) { definirBase(inicial); definir(matizELuz(inicial)); }
  const cor = corDoArcoIris(matiz, luz);
  const enviar = (m: number, l: number) => { definir([m, l]); const nova = corDoArcoIris(m, l); if (nova !== inicial.toLowerCase()) aplicar(nova); };
  return <div className="foto-composicao">
    <div className="foto-chips"><span className="foto-amostra" style={{ background: cor }} role="img" aria-label={t("Cor escolhida")} />
      {([["Branco", "#ffffff"], ["Preto", "#000000"], ["Cinza", "#808080"]] as const).map(([nome, hex]) =>
        <button key={nome} type="button" onClick={() => aplicar(hex)}><span className="foto-amostra foto-amostra--pequena" style={{ background: hex }} /> <Texto mensagem={nome} /></button>)}</div>
    <strong><Texto mensagem={"Cor"} /></strong>
    <BarraDeCor descricao="Arco-íris: toque ou arraste para escolher a cor" fundo={ARCO_IRIS} valor={matiz / 360}
      mudar={(v) => definir([v * 360, luz])} soltar={(v) => enviar(v * 360, luz)} />
    <AjusteFino rotulo="Tom" valor={`${Math.round(matiz)}°`} menos={() => enviar((matiz - 1 + 360) % 360, luz)} mais={() => enviar((matiz + 1) % 360, luz)} />
    <strong><Texto mensagem={"Claro ou escuro"} /></strong>
    <BarraDeCor descricao="Do escuro ao claro: toque ou arraste" fundo={`linear-gradient(to right, #000, ${corDoArcoIris(matiz, 0)}, #fff)`} valor={(luz + 1) / 2}
      mudar={(v) => definir([matiz, v * 2 - 1])} soltar={(v) => enviar(matiz, v * 2 - 1)} />
    <AjusteFino rotulo="Luz" valor={`${Math.round(luz * 100)}`} menos={() => enviar(matiz, Math.max(-1, luz - 0.02))} mais={() => enviar(matiz, Math.min(1, luz + 0.02))} />
  </div>;
}

/** Tamanho da imagem: proporções prontas, tamanhos de redes sociais e ajuste fino de largura e altura. */
export function ControlesDoTamanho({ largura: w, altura: h, mudar }: { largura: number; altura: number; mudar: (largura: number, altura: number) => void }) {
  const t = useTexto();
  const [base, definirBase] = useState(`${w}x${h}`);
  const [alvo, definirAlvo] = useState<[number, number]>([w, h]);
  const [passo, definirPasso] = useState(10);
  if (base !== `${w}x${h}`) { definirBase(`${w}x${h}`); definirAlvo([w, h]); }
  const [largura, altura] = alvo;
  return <div className="foto-composicao">
    <strong><Texto mensagem={"Tamanho da imagem"} /></strong>
    <p className="foto-dica">{t("Agora: {0} × {1} px. A foto fica inteira no centro e o que sobra vira fundo.", w, h)}</p>
    <div className="foto-chips">{PROPORCOES_DA_TELA.map(([nome, razao]) => {
      const [nw, nh] = tamanhoNaProporcao(w, h, razao);
      return <Escolha key={nome} ativo={Math.abs(w / h - razao) < 0.005} onClick={() => { if (nw !== w || nh !== h) mudar(nw, nh); }}>{nome}</Escolha>;
    })}</div>
    <div className="foto-chips">{TAMANHOS_PRONTOS.map(([lw, lh]) =>
      <Escolha key={`${lw}x${lh}`} ativo={w === lw && h === lh} onClick={() => { if (w !== lw || h !== lh) mudar(lw, lh); }}>{lw} × {lh}</Escolha>)}</div>
    <div className="foto-fino-titulo"><strong><Texto mensagem={"Ajuste fino"} /></strong>
      {[1, 10, 100].map((p) => <Escolha key={p} ativo={passo === p} onClick={() => definirPasso(p)}>{p}<Texto mensagem={" px"} /></Escolha>)}</div>
    <AjusteFino rotulo="Largura" valor={t("{0} px", largura)} menos={() => definirAlvo([Math.max(1, largura - passo), altura])} mais={() => definirAlvo([Math.min(16384, largura + passo), altura])} />
    <AjusteFino rotulo="Altura" valor={t("{0} px", altura)} menos={() => definirAlvo([largura, Math.max(1, altura - passo)])} mais={() => definirAlvo([largura, Math.min(16384, altura + passo)])} />
    {(largura !== w || altura !== h) && <button type="button" className="foto-primario" onClick={() => mudar(largura, altura)}><Texto mensagem={"Aplicar tamanho"} /></button>}
  </div>;
}

/** Fundo: transparente, uma cor do arco-íris ou a própria foto com um efeito. */
export function ControlesDoFundo({ doc, semFundo, daFoto }:
  { doc: Documento; semFundo: (cor: string | null) => void; daFoto: (efeito: EfeitoDoFundo, intensidade: number) => void }) {
  const t = useTexto();
  const camada = fundoAtual(doc);
  const cor = doc.canvas.fundo;
  const modo = camada ? "foto" : cor ? "cor" : "transparente";
  const temFoto = fotoDeBase(doc) !== null;
  const lido = camada ? lerFundo(camada) : null;
  const efeito = lido?.efeito ?? "desfocada";
  const [valor, definirValor] = useState(lido?.intensidade ?? 0.6);
  const [idDoFundo, definirId] = useState(camada?.id);
  if (idDoFundo !== camada?.id) { definirId(camada?.id); definirValor(lido?.intensidade ?? 0.6); }
  return <div className="foto-composicao">
    <strong><Texto mensagem={"Fundo"} /></strong>
    <div className="foto-chips">
      <Escolha ativo={modo === "transparente"} onClick={() => { if (modo !== "transparente") semFundo(null); }}><Texto mensagem={"Transparente"} /></Escolha>
      <Escolha ativo={modo === "cor"} onClick={() => { if (modo !== "cor") semFundo(cor ?? "#ffffff"); }}><Texto mensagem={"Cor"} /></Escolha>
      <Escolha ativo={modo === "foto"} disabled={!temFoto} onClick={() => { if (modo !== "foto") daFoto("desfocada", 0.6); }}><Texto mensagem={"A própria foto"} /></Escolha>
    </div>
    {modo === "cor" && <SeletorDeCorArcoIris inicial={cor ?? "#ffffff"} aplicar={(c) => semFundo(c)} />}
    {modo === "foto" && <>
      <p className="foto-dica"><Texto mensagem={"A foto preenche o fundo no formato escolhido, com um efeito."} /></p>
      <div className="foto-chips">{EFEITOS_DO_FUNDO.map((e) =>
        <Escolha key={e.id} ativo={e.id === efeito} onClick={() => { if (e.id !== efeito) daFoto(e.id, valor); }}><Texto mensagem={e.rotulo} /></Escolha>)}</div>
      <strong>{t("Intensidade · {0}%", Math.round(valor * 100))}</strong>
      <div className="foto-fino">
        <button type="button" aria-label={`${t("Diminuir")} ${t("Intensidade")}`} onClick={() => { const v = Math.max(0, valor - 0.05); definirValor(v); daFoto(efeito, v); }}>−</button>
        <input type="range" min={0} max={1} step={0.01} value={valor} aria-label={t("Intensidade")}
          onChange={(e) => definirValor(Number(e.target.value))}
          onPointerUp={(e) => daFoto(efeito, Number((e.target as HTMLInputElement).value))}
          onKeyUp={(e) => daFoto(efeito, Number((e.target as HTMLInputElement).value))} />
        <button type="button" aria-label={`${t("Aumentar")} ${t("Intensidade")}`} onClick={() => { const v = Math.min(1, valor + 0.05); definirValor(v); daFoto(efeito, v); }}>+</button>
      </div></>}
  </div>;
}

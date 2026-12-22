"use client";

import { ajusteFino } from "@/packages/converter-core/musica.mjs";

type Props = {
  valor: number;
  min: number;
  max: number;
  /** Passo dos botões − e + (ou fração relativa, nas frequências). */
  passo: number;
  relativo?: boolean;
  /** Passo da própria barra; por padrão, o dos botões. */
  passoDaBarra?: number;
  rotulo: string;
  mudar: (valor: number) => void;
  /** Valor do duplo clique na barra. */
  padrao?: number;
  vertical?: boolean;
  textoDoValor?: string;
};

/**
 * Barra de ajuste com − e + nas pontas: a barra para o gesto largo, os botões para o passo fino,
 * encaixado na grade do passo (ver ajusteFino em musica.mjs). Na vertical, o + fica em cima.
 */
export function AjusteMusical({ valor, min, max, passo, relativo = false, passoDaBarra, rotulo, mudar, padrao, vertical = false, textoDoValor }: Props) {
  const menos = (
    <button type="button" className="musica__passo" aria-label={`Diminuir ${rotulo}`} disabled={valor <= min} onClick={() => mudar(ajusteFino(valor, -1, passo, min, max, relativo))}>−</button>
  );
  const mais = (
    <button type="button" className="musica__passo" aria-label={`Aumentar ${rotulo}`} disabled={valor >= max} onClick={() => mudar(ajusteFino(valor, 1, passo, min, max, relativo))}>+</button>
  );
  const barra = (
    <input type="range" className={vertical ? "musica__vertical" : undefined} min={min} max={max} step={passoDaBarra ?? (relativo ? "any" : passo)} value={valor}
      aria-label={rotulo} aria-valuetext={textoDoValor} onChange={(e) => mudar(Number(e.target.value))} onDoubleClick={padrao === undefined ? undefined : () => mudar(padrao)} />
  );
  // O número sempre à vista: sem ele o usuário não sabe quanto de ganho ou efeito está aplicando.
  const numero = <output className="musica__valor" aria-hidden="true">{textoDoValor ?? valorLegivel(valor, min, max)}</output>;
  return <span className={`musica__ajuste${vertical ? " musica__ajuste--vertical" : ""}`}>{vertical ? <>{mais}{barra}{menos}{numero}</> : <>{menos}{barra}{mais}{numero}</>}</span>;
}

/** Casas decimais pela extensão da escala: 0–1 em porcentagem, até 10 com centésimos, até 100 com décimos. */
export function valorLegivel(valor: number, min: number, max: number): string {
  const extensao = Math.abs(max - min);
  const formatar = (v: number, casas: number) => v.toLocaleString("pt-BR", { maximumFractionDigits: casas });
  if (extensao <= 2) return `${formatar(valor * 100, 0)}%`;
  if (extensao > 100) return formatar(valor, 0);
  if (extensao > 10) return formatar(valor, 1);
  return formatar(valor, 2);
}

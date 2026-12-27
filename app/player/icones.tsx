"use client";

import type { ButtonHTMLAttributes } from "react";

/**
 * Os ícones do Player, preenchidos e com o desenho comum aos tocadores (24 × 24).
 * São os mesmos traçados do Android (`IconeDoPlayer`); o Windows usa os glifos do Segoe Fluent.
 */
export const ICONES = {
  tocar: "M8,5v14l11,-7z",
  pausar: "M6,19h4V5H6v14zm8,-14v14h4V5h-4z",
  parar: "M6,6h12v12H6z",
  anterior: "M6,6h2v12H6zm3.5,6l8.5,6V6z",
  proximo: "M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z",
  voltarSegundos: "M12,5V1L7,6l5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6H4c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8z",
  avancarSegundos: "M12,5V1l5,5 -5,5V7c-3.31,0 -6,2.69 -6,6s2.69,6 6,6 6,-2.69 6,-6h2c0,4.42 -3.58,8 -8,8s-8,-3.58 -8,-8 3.58,-8 8,-8z",
  telaCheia: "M7,14H5v5h5v-2H7v-3zm-2,-4h2V7h3V5H5v5zm12,7h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z",
  sairDaTelaCheia: "M5,16h3v3h2v-5H5v2zm3,-8H5v2h5V5H8v3zm6,11h2v-3h3v-2h-5v5zm2,-11V5h-2v5h5V8h-3z",
  repetir: "M7,7h10v3l4,-4 -4,-4v3H5v6h2V7zm10,10H7v-3l-4,4 4,4v-3h12v-6h-2v4z",
  volume: "M3,9v6h4l5,5V4L7,9H3zm13.5,3c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z",
  audio: "M12,3v9.28c-0.47,-0.17 -0.97,-0.28 -1.5,-0.28C8.01,12 6,14.01 6,16.5S8.01,21 10.5,21c2.31,0 4.2,-1.75 4.45,-4H15V6h4V3h-7z",
  legendas: "M19,4H5c-1.11,0 -2,0.9 -2,2v12c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM11,11H9.5v-0.5h-2v3h2V13H11v1c0,0.55 -0.45,1 -1,1H7c-0.55,0 -1,-0.45 -1,-1v-4c0,-0.55 0.45,-1 1,-1h3c0.55,0 1,0.45 1,1v1zM18,11h-1.5v-0.5h-2v3h2V13H18v1c0,0.55 -0.45,1 -1,1h-3c-0.55,0 -1,-0.45 -1,-1v-4c0,-0.55 0.45,-1 1,-1h3c0.55,0 1,0.45 1,1v1z",
  mudo: "M16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v2.21l2.45,2.45c0.03,-0.2 0.05,-0.41 0.05,-0.63zm2.5,0c0,0.94 -0.2,1.82 -0.54,2.64l1.51,1.51C20.63,14.91 21,13.5 21,12c0,-4.28 -2.99,-7.86 -7,-8.77v2.06c2.89,0.86 5,3.54 5,6.71zM4.27,3L3,4.27 7.73,9H3v6h4l5,5v-6.73l4.25,4.25c-0.67,0.52 -1.42,0.93 -2.25,1.18v2.06c1.38,-0.31 2.63,-0.95 3.69,-1.81L19.73,21 21,19.73l-9,-9L4.27,3zM12,4L9.91,6.09 12,8.18V4z",
  janelaFlutuante: "M19,11h-8v6h8v-6zm4,8V4.98C23,3.88 22.1,3 21,3H3c-1.1,0 -2,0.88 -2,1.98V19c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2zm-2,0.02H3V4.97h18v14.05z",
  editar: "M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z",
  paginaAnterior: "M15.41,7.41L14,6l-6,6 6,6 1.41,-1.41L10.83,12z",
  proximaPagina: "M10,6L8.59,7.41 13.17,12l-4.58,4.59L10,18l6,-6z",
  copiar: "M16,1H4c-1.1,0 -2,0.9 -2,2v14h2V3h12V1zm3,4H8c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zm0,16H8V7h11v14z",
  selecionarTudo: "M3,5h2V3c-1.1,0 -2,0.9 -2,2zm0,8h2v-2H3v2zm4,8h2v-2H7v2zM3,9h2V7H3v2zm10,-6h-2v2h2V3zm6,0v2h2c0,-1.1 -0.9,-2 -2,-2zM5,21v-2H3c0,1.1 0.9,2 2,2zm-2,-4h2v-2H3v2zM9,3H7v2h2V3zm2,18h2v-2h-2v2zm8,-8h2v-2h-2v2zm0,8c1.1,0 2,-0.9 2,-2h-2v2zm0,-12h2V7h-2v2zm0,8h2v-2h-2v2zm-4,4h2v-2h-2v2zm0,-16h2V3h-2v2zM7,17h10V7H7v10zm2,-8h6v6H9V9z",
  fechar: "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z",
} as const;

export type NomeDoIcone = keyof typeof ICONES;

export function Icone({ nome, tamanho = 24 }: { nome: NomeDoIcone; tamanho?: number }) {
  return <svg viewBox="0 0 24 24" width={tamanho} height={tamanho} aria-hidden="true" focusable="false" fill="currentColor">
    <path d={ICONES[nome]} />
  </svg>;
}

/** Botão só com ícone: o nome vai para o leitor de tela e para a dica do mouse. */
export function BotaoDeIcone({ nome, rotulo, numero, destaque, ...resto }:
  { nome: NomeDoIcone; rotulo: string; numero?: string; destaque?: boolean } & Omit<ButtonHTMLAttributes<HTMLButtonElement>, "children">) {
  return <button type="button" aria-label={rotulo} title={rotulo} {...resto}
    className={`slt-icone${destaque ? " slt-icone-destaque" : ""}${resto.className ? ` ${resto.className}` : ""}`}>
    <Icone nome={nome} tamanho={destaque ? 30 : 24} />
    {numero && <span className="slt-icone-numero" aria-hidden="true">{numero}</span>}
  </button>;
}

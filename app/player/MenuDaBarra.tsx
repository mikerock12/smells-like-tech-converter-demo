"use client";

import { useEffect, useId, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { BotaoDeIcone, type NomeDoIcone } from "./icones";

export type ItemDoMenu = { rotulo: string; detalhe?: string; marcado?: boolean; desligado?: boolean; mantem?: boolean; separar?: boolean; aoEscolher?: () => void };

/**
 * Botão com menu ao lado da barra de busca (áudio, legendas, velocidade). Abre para cima, por cima do
 * vídeo, e vai junto para a tela cheia. Setas, Início, Fim e Esc funcionam como nos menus do sistema.
 */
export default function MenuDaBarra({ icone, texto, rotulo, titulo, ativo, desligado, itens, aoAbrir }: {
  icone?: NomeDoIcone; texto?: ReactNode; rotulo: string; titulo: string; ativo?: boolean; desligado?: boolean; itens: ItemDoMenu[]; aoAbrir: (aberto: boolean) => void;
}) {
  const [aberto, setAberto] = useState(false);
  const area = useRef<HTMLSpanElement>(null);
  const lista = useRef<HTMLDivElement>(null);
  const id = useId();
  const avisar = useRef(aoAbrir);
  useEffect(() => { avisar.current = aoAbrir; });

  function mudar(novo: boolean, devolver = false) {
    setAberto(novo);
    avisar.current(novo);
    if (devolver) area.current?.querySelector("button")?.focus();
  }

  useEffect(() => {
    if (!aberto) return;
    const opcoes = lista.current?.querySelectorAll<HTMLButtonElement>("button:not(:disabled)");
    (lista.current?.querySelector<HTMLButtonElement>("[aria-checked=true]:not(:disabled)") ?? opcoes?.[0])?.focus();
    const fora = (event: PointerEvent) => {
      if (!area.current?.contains(event.target as Node)) { setAberto(false); avisar.current(false); }
    };
    document.addEventListener("pointerdown", fora, true);
    return () => document.removeEventListener("pointerdown", fora, true);
  }, [aberto, titulo]);

  function teclas(event: KeyboardEvent) {
    // As setas andam no menu, e não na posição do vídeo.
    event.stopPropagation();
    event.nativeEvent.stopImmediatePropagation();
    if (event.key === "Escape") { event.preventDefault(); mudar(false, true); return; }
    if (event.key === "Tab") { mudar(false); return; }
    const opcoes = [...lista.current?.querySelectorAll<HTMLButtonElement>("button:not(:disabled)") ?? []];
    const atual = opcoes.indexOf(document.activeElement as HTMLButtonElement);
    const destino = { ArrowDown: atual + 1, ArrowUp: atual - 1, Home: 0, End: opcoes.length - 1 }[event.key];
    if (destino === undefined || !opcoes.length) return;
    event.preventDefault();
    opcoes[(destino + opcoes.length) % opcoes.length].focus();
  }

  const comum = { "aria-haspopup": "menu" as const, "aria-expanded": aberto, "aria-controls": aberto ? id : undefined, disabled: desligado, onClick: () => mudar(!aberto) };
  return <span className="slt-menu-area" ref={area}>
    {icone ? <BotaoDeIcone nome={icone} rotulo={rotulo} className={ativo ? "slt-icone-ativo" : undefined} {...comum} />
      : <button type="button" className="slt-icone slt-icone-texto" aria-label={rotulo} title={rotulo} {...comum}>{texto}</button>}
    {aberto && <div className="slt-menu" id={id} role="menu" tabIndex={-1} aria-label={titulo} ref={lista} onKeyDown={teclas}>
      <p aria-hidden="true">{titulo}</p>
      {itens.map((item, indice) => <button key={`${indice}-${item.rotulo}`} type="button" role={item.marcado === undefined ? "menuitem" : "menuitemradio"}
        aria-checked={item.marcado} disabled={item.desligado} className={item.separar ? "slt-menu-separa" : undefined}
        onClick={() => { if (!item.mantem) mudar(false, true); item.aoEscolher?.(); }}>
        <span aria-hidden="true">{item.marcado ? "✓" : ""}</span>
        <span>{item.rotulo}{item.detalhe && <small>{item.detalhe}</small>}</span>
      </button>)}
    </div>}
  </span>;
}

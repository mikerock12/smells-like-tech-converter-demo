"use client";

import { useEffect, useRef, useState } from "react";

type API = {
  render(elemento: HTMLElement, opcoes: Record<string, string | ((valor: string) => void)>): string;
  remove(id: string): void;
};

let carregamento: Promise<API> | undefined;

function carregar(): Promise<API> {
  const global = window as Window & { turnstile?: API };
  if (global.turnstile) return Promise.resolve(global.turnstile);
  carregamento ??= new Promise<API>((resolve, reject) => {
    const script = document.createElement("script");
    script.src = "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit";
    script.async = true;
    script.addEventListener("load", () => global.turnstile ? resolve(global.turnstile) : reject());
    script.addEventListener("error", reject);
    document.head.append(script);
  });
  return carregamento;
}

export function Turnstile({ sitekey, acao, atualizar }: {
  sitekey: string; acao: string; atualizar: (token: string) => void;
}) {
  const destino = useRef<HTMLDivElement>(null);
  const [erro, setErro] = useState(false);
  useEffect(() => {
    let limpar: (() => void) | undefined;
    let desmontado = false;
    void carregar().then((api) => {
      if (desmontado || !destino.current) return;
      const id = api.render(destino.current, {
        sitekey, action: acao, language: "pt-br", callback: atualizar,
        "expired-callback": () => atualizar(""),
        "error-callback": () => { atualizar(""); setErro(true); },
      });
      limpar = () => api.remove(id);
    }).catch(() => { if (!desmontado) setErro(true); });
    return () => {
      desmontado = true;
      limpar?.();
    };
  }, [sitekey, acao, atualizar]);
  return <><div ref={destino} />{erro && <p role="status">A verificação está indisponível. Recarregue a página para tentar novamente.</p>}</>;
}

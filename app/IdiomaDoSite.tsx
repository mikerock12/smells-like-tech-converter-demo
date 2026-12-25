"use client";

import { cloneElement, createContext, useCallback, useContext, useEffect, useRef, useState, useSyncExternalStore, type ReactElement, type ReactNode } from "react";
import { IDIOMAS, IDIOMA_BASE, apagarPacote, obterPacote, texto, type Mensagens } from "@/lib/idiomas/pacote";

const CHAVE = "converter:idioma";
type Contexto = { id: string; mensagens: Mensagens; carregando: boolean; falhou: boolean; trocar: (id: string) => Promise<void> };
const Idioma = createContext<Contexto>({ id: IDIOMA_BASE, mensagens: {}, carregando: false, falhou: false, trocar: async () => {} });

export function IdiomaDoSite({ children }: { children: ReactNode }) {
  const [atual, setAtual] = useState({ id: IDIOMA_BASE, mensagens: {} as Mensagens });
  const [carregando, carregar] = useState(false);
  const [falhou, falhar] = useState(false);
  const anterior = useRef<AbortController | null>(null);

  async function trocar(id: string) {
    const idioma = IDIOMAS.find((i) => i.id === id);
    if (!idioma) return;
    anterior.current?.abort();
    const controle = new AbortController();
    anterior.current = controle;
    falhar(false);
    carregar(id !== IDIOMA_BASE);
    try {
      const mensagens = id === IDIOMA_BASE ? {} : await obterPacote(idioma, controle.signal);
      if (controle.signal.aborted) return;
      setAtual({ id, mensagens });
      document.documentElement.lang = id;
      document.documentElement.dir = idioma.rtl ? "rtl" : "ltr";
      try { localStorage.setItem(CHAVE, id); } catch { /* preferência indisponível */ }
    } catch { if (!controle.signal.aborted) falhar(true); }
    finally { if (!controle.signal.aborted) carregar(false); }
  }

  useEffect(() => {
    let ativo = true;
    try {
      const salvo = localStorage.getItem(CHAVE);
      if (salvo && salvo !== IDIOMA_BASE) queueMicrotask(() => { if (ativo) void trocar(salvo); });
    } catch { /* português inicial em modo restrito */ }
    return () => { ativo = false; anterior.current?.abort(); };
  }, []);

  return <Idioma.Provider value={{ ...atual, carregando, falhou, trocar }}>{children}</Idioma.Provider>;
}

export function useTexto() {
  const { mensagens } = useContext(Idioma);
  return useCallback((original: string, ...partes: (string | number)[]) => texto(mensagens, original, partes), [mensagens]);
}

export function Texto({ mensagem, partes }: { mensagem: ReactNode; partes?: (string | number)[] }) {
  const { mensagens } = useContext(Idioma);
  return typeof mensagem === "string" ? texto(mensagens, mensagem, partes) : mensagem;
}

/** Andamento com partes separadas por " · " e números no meio: "Criando as vozes · fala 3 de 12". */
export function Andamento({ mensagem }: { mensagem: string }) {
  const t = useTexto();
  return mensagem.split(" · ").map((parte) => {
    const numeros: string[] = [];
    const molde = parte.replace(/\d+/g, (n) => `{${numeros.push(n) - 1}}`);
    const frase = t(molde, ...numeros);
    return frase === parte ? t(parte) : frase;
  }).join(" · ");
}

export function AtributosTraduzidos({ atributos, children }: { atributos: string[]; children: ReactElement<Record<string, unknown>> }) {
  const t = useTexto();
  const localizados: Record<string, string> = {};
  for (const nome of atributos) {
    const valor = children.props[nome];
    if (typeof valor === "string") localizados[nome] = t(valor);
  }
  return cloneElement(children, localizados);
}

const modoApp = "(display-mode: standalone)";
function observarModoApp(ouvinte: () => void) {
  const consulta = matchMedia(modoApp);
  consulta.addEventListener("change", ouvinte);
  return () => consulta.removeEventListener("change", ouvinte);
}
const noModoApp = () => matchMedia(modoApp).matches;
const noServidor = () => false;

export function SeletorDeIdioma() {
  const impl = useContext(Idioma);
  const t = useTexto();
  const instalavel = useSyncExternalStore(observarModoApp, noModoApp, noServidor);
  const [erroAoExcluir, setErroAoExcluir] = useState(false);
  return (
    <div className="site-idioma">
      <label>
        <span>{t("Idioma")}</span>
        <select value={impl.id} onChange={(e) => { setErroAoExcluir(false); void impl.trocar(e.target.value); }} aria-busy={impl.carregando}>
          {IDIOMAS.map((i) => <option key={i.id} value={i.id} lang={i.id} dir={i.rtl ? "rtl" : "ltr"}>{i.nome}</option>)}
        </select>
      </label>
      {instalavel && impl.id !== IDIOMA_BASE && <button type="button" disabled={impl.carregando} onClick={async () => {
        try { await apagarPacote(impl.id); await impl.trocar(IDIOMA_BASE); }
        catch { setErroAoExcluir(true); }
      }}>{t("Excluir idioma")}</button>}
      {impl.falhou && <span role="status">{t("Não foi possível baixar o idioma.")}</span>}
      {erroAoExcluir && <span role="status">{t("Não foi possível atualizar o idioma.")}</span>}
    </div>
  );
}

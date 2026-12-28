"use client";

import { Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import { Turnstile } from "@/lib/conta/Turnstile";
import { useState } from "react";

import { PLANOS } from "@/packages/converter-core/precos.mjs";
import { chaveLegivel } from "@/packages/licenca/index.mjs";

import { usePlano } from "@/lib/plano/usePlano";

export default function AtivarChave({ sitekey }: { sitekey?: string }) {
  const [token, setToken] = useState("");
  const [desafio, setDesafio] = useState(0);
  const { estado, ativar, remover, pronto } = usePlano();
  const [texto, setTexto] = useState("");
  const [aviso, setAviso] = useState<string | null>(null);
  const [pedido, setPedido] = useState("");
  const [email, setEmail] = useState("");
  const [recuperada, setRecuperada] = useState<string | null>(null);
  const [buscando, setBuscando] = useState(false);

  async function confirmar() {
    setAviso(null);
    const resultado = await ativar(texto);
    if (resultado.situacao === "valida") {
      setTexto("");
      return;
    }
    if (resultado.situacao === "invalida" && resultado.motivo === "sem-chave-publica") {
      setAviso("Este site ainda não foi configurado para reconhecer chaves (falta a chave pública no build).");
    } else if (resultado.situacao === "invalida" && resultado.motivo === "revogada") {
      setAviso("Esta chave foi revogada: o pagamento dela foi estornado ou contestado.");
    } else if (resultado.situacao === "invalida" && resultado.motivo === "limite-aparelhos") {
      setAviso("O limite de aparelhos foi atingido. Libere um aparelho na página Minha conta e tente novamente.");
    } else if (resultado.situacao === "invalida" && resultado.motivo === "ativacao-online") {
      setAviso("Conecte-se à internet para confirmar a ativação deste navegador.");
    } else if (resultado.situacao === "invalida" && resultado.motivo === "assinatura") {
      setAviso("Essa chave não foi emitida por nós, ou foi alterada. Confira se copiou inteira.");
    } else {
      setAviso("Isso não parece uma chave. Ela começa com SLT1. e tem três partes separadas por ponto.");
    }
  }

  async function recuperar(evento: React.FormEvent) {
    evento.preventDefault();
    setBuscando(true);
    setRecuperada(null);
    setAviso(null);
    try {
      const resposta = await fetch("/api/chave/recuperar", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ pedido, email, token }),
      });
      const corpo = (await resposta.json()) as { chave?: string; erro?: string };
      if (!resposta.ok || !corpo.chave) {
        setAviso(corpo.erro ?? "Não encontrado.");
        return;
      }
      setRecuperada(corpo.chave);
      setTexto(corpo.chave);
    } catch {
      setAviso("Sem conexão com a loja agora.");
    } finally {
      setBuscando(false);
      setToken("");
      setDesafio((n) => n + 1);
    }
  }

  return (
    <>
      {pronto && estado.situacao === "valida" && (
        <aside className={`instalacao ${estado.plano === "pro" ? "instalacao--pronta" : "instalacao--aviso"}`} aria-live="polite">
          <span className="instalacao__selo">{(estado.plano === "pro" ? <Texto mensagem={"Pro ativo"} /> : <Texto mensagem={"chave válida"} />)}</span>
          <h2>
            {PLANOS[estado.carga.plano as keyof typeof PLANOS]?.nome ?? estado.carga.plano} · {estado.carga.email}
          </h2>
          <p className="instalacao__detalhe"><Texto mensagem={"Pedido "} />{estado.carga.id} ·{" "}
            {(estado.carga.expira ? (estado.vencida ? <Texto mensagem={"venceu em {0}"} partes={[String(new Date(estado.carga.expira).toLocaleDateString("pt-BR"))]} /> : <Texto mensagem={"vale até {0}"} partes={[String(new Date(estado.carga.expira).toLocaleDateString("pt-BR"))]} />) : <Texto mensagem={"não vence"} />)}
            {estado.plano !== "pro" && !estado.vencida && " · esta chave é do aplicativo e não libera o Pro no site."}
          </p>
          <div className="plugin__acoes">
            {estado.vencida && (
              <a className="button button--primary" href="/precos"><Texto mensagem={"Renovar"} /></a>
            )}
            <button type="button" className="button button--ghost" onClick={remover}><Texto mensagem={"Remover deste navegador"} /></button>
          </div>
        </aside>
      )}

      <section className="plugin-page__secao">
        <h2 className="panel__title"><Texto mensagem={"Ativar uma chave"} /></h2>
        <textarea
          className="texto-para-narrar chave-campo"
          rows={4}
          value={texto}
          onChange={(evento) => setTexto(evento.target.value)}
          placeholder="SLT1.…"
          aria-label="Chave de acesso"
          spellCheck={false}
        />
        <div className="panel__actions">
          <button type="button" className="button button--primary" onClick={() => void confirmar()} disabled={!texto.trim()}><Texto mensagem={"Ativar neste navegador"} /></button>
        </div>
        {aviso && <p className="notice notice--warning"><Texto mensagem={aviso} /></p>}
      </section>

      <section className="plugin-page__secao">
        <h2 className="panel__title"><Texto mensagem={"Perdi a chave"} /></h2>
        <p className="panel__descricao"><Texto mensagem={"O jeito mais fácil é"} />{" "}
          <a className="converter__link" href="/conta"><Texto mensagem={"entrar na conta"} /></a>{" "}<Texto mensagem={"com o e-mail da compra: todas as suas chaves estão lá. Ou informe aqui o e-mail e o número do pedido (SLT-XXXX-XXXX, no e-mail e no comprovante do Mercado Pago)."} /></p>
        <p className="panel__descricao"><Texto mensagem={"Para confirmar a compra, "} /><a className="converter__link" href="/conta"><Texto mensagem={"entre em Minha conta"} /></a><Texto mensagem={" com o e-mail do pedido."} /></p>
        <form className="grid" onSubmit={recuperar}>
          {sitekey && <Turnstile key={desafio} sitekey={sitekey} acao="chave_recuperar" atualizar={setToken} />}
          <label className="field">
            <span className="field__label"><Texto mensagem={"E-mail da compra"} /></span>
            <input type="email" value={email} onChange={(evento) => setEmail(evento.target.value)} required autoComplete="email" />
          </label>
          <label className="field">
            <span className="field__label"><Texto mensagem={"Número do pedido"} /></span>
            <AtributosTraduzidos atributos={["placeholder"]}><input type="text" value={pedido} onChange={(evento) => setPedido(evento.target.value.toUpperCase())} placeholder="SLT-XXXX-XXXX" required /></AtributosTraduzidos>
          </label>
          <div className="field field--wide">
            <button type="submit" className="button" disabled={buscando || (!!sitekey && !token)}>
              {(buscando ? <Texto mensagem={"Procurando…"} /> : <Texto mensagem={"Recuperar a chave"} />)}
            </button>
          </div>
        </form>
        {recuperada && <pre className="chave">{chaveLegivel(recuperada)}</pre>}
      </section>
    </>
  );
}

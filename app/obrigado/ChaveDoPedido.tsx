"use client";

import { Texto } from "@/app/IdiomaDoSite";
import { useEffect, useState, useSyncExternalStore } from "react";

import { chaveLegivel } from "@/packages/licenca/index.mjs";
import { PLANOS, alcanceDoPlano } from "@/packages/converter-core/precos.mjs";

import { usePlano } from "@/lib/plano/usePlano";

import { CHAVE_DA_VOLTA, chaveDoSegredo } from "../precos/BotaoDeCompra";

type Pedido = { ref: string; produto: string; plano: string; estado: string; chave: string | null; expira: string | null };

/**
 * A compra que nasceu no meio de uma conversão deixou o caminho de volta nesta aba. É
 * lido uma vez; no servidor não existe aba, daí o nulo.
 */
function lerVolta(): string | null {
  try {
    const caminho = window.sessionStorage.getItem(CHAVE_DA_VOLTA);
    return caminho && /^\/converter(\/[a-z0-9-]+)?$/.test(caminho) ? caminho : null;
  } catch {
    return null; // Sem armazenamento da aba: a página funciona igual, só sem o atalho.
  }
}
const semAssinatura = () => () => {};

/**
 * Acompanha o pedido até a chave aparecer, e a ativa neste navegador com um clique.
 * Consulta a cada poucos segundos enquanto está pendente — o webhook do Mercado Pago
 * chega por trás, e a página só precisa perguntar.
 */
export default function ChaveDoPedido({ pedido }: { pedido: string }) {
  const [dados, setDados] = useState<Pedido | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [copiado, setCopiado] = useState(false);
  const voltarPara = useSyncExternalStore(semAssinatura, lerVolta, () => null);
  const { ativar, estado } = usePlano();

  useEffect(() => {
    if (!pedido) return;
    let vivo = true;
    let temporizador: number | undefined;

    async function consultar() {
      try {
        let segredo: string | null = null;
        try {
          segredo = window.localStorage.getItem(chaveDoSegredo(pedido));
        } catch {
          // Sem armazenamento: consulta só o estado.
        }
        const resposta = await fetch(`/api/pedidos/${encodeURIComponent(pedido)}`, {
          cache: "no-store",
          headers: segredo ? { "X-Pedido-Segredo": segredo } : {},
        });
        const corpo = (await resposta.json()) as Pedido & { erro?: string };
        if (!vivo) return;
        if (!resposta.ok) {
          setErro(corpo.erro ?? "Não foi possível consultar o pedido.");
          return;
        }
        setDados(corpo);
        setErro(null);
        if (corpo.estado !== "pago" && corpo.estado !== "recusado" && corpo.estado !== "estornado") {
          temporizador = window.setTimeout(consultar, 4000);
        }
      } catch {
        if (vivo) temporizador = window.setTimeout(consultar, 8000);
      }
    }

    void consultar();
    return () => {
      vivo = false;
      if (temporizador) window.clearTimeout(temporizador);
    };
  }, [pedido]);

  if (!pedido) {
    return (
      <p className="notice notice--warning"><Texto mensagem={"Esta página precisa do número do pedido. Se você acabou de pagar, use o link do Mercado Pago; se perdeu a chave,"} />{" "}
        <a className="converter__link" href="/chave"><Texto mensagem={"recupere aqui"} /></a>
        .
      </p>
    );
  }

  if (erro) return <p className="notice notice--warning"><Texto mensagem={erro} /></p>;

  if (!dados) {
    return (
      <aside className="instalacao" aria-live="polite">
        <h2><Texto mensagem={"Consultando o pedido…"} /></h2>
      </aside>
    );
  }

  if (dados.estado === "recusado") {
    return (
      <aside className="instalacao instalacao--aviso" aria-live="polite">
        <h2><Texto mensagem={"O pagamento não foi aprovado"} /></h2>
        <p className="instalacao__detalhe"><Texto mensagem={"O Mercado Pago recusou este pagamento. Nada foi cobrado."} />{" "}
          <a className="converter__link" href="/precos"><Texto mensagem={"Tente de novo"} /></a>{" "}<Texto mensagem={"com outro meio, ou fale conosco citando o pedido "} />{dados.ref}.
        </p>
      </aside>
    );
  }

  if (dados.estado === "estornado") {
    return (
      <aside className="instalacao instalacao--aviso" aria-live="polite">
        <span className="instalacao__selo"><Texto mensagem={"estornado"} /></span>
        <h2><Texto mensagem={"Este pedido foi estornado"} /></h2>
        <p className="instalacao__detalhe"><Texto mensagem={"O valor do pedido "} />{dados.ref}<Texto mensagem={" voltou para quem pagou, pelo Mercado Pago. A chave deste pedido não aparece mais aqui nem em /chave. Se foi engano,"} />{" "}
          <a className="converter__link" href="/precos"><Texto mensagem={"compre de novo"} /></a>
          .
        </p>
      </aside>
    );
  }

  if (!dados.chave && dados.estado === "pago") {
    return (
      <aside className="instalacao instalacao--pronta" aria-live="polite">
        <span className="instalacao__selo"><Texto mensagem={"pago · chave emitida"} /></span>
        <h2><Texto mensagem={"Pagamento confirmado. A chave foi para o seu e-mail"} /></h2>
        <p className="instalacao__detalhe"><Texto mensagem={"Por segurança, a chave só aparece aqui no navegador que abriu o pagamento. Ela foi enviada ao e-mail da compra e também fica na sua conta:"} />{" "}
          <a className="converter__link" href="/conta"><Texto mensagem={"entre com o e-mail da compra"} /></a>{" "}<Texto mensagem={"ou"} />{" "}
          <a className="converter__link" href="/chave"><Texto mensagem={"recupere com o número do pedido"} /></a><Texto mensagem={". Pedido "} />{dados.ref}.
        </p>
      </aside>
    );
  }

  if (!dados.chave) {
    return (
      <aside className="instalacao" aria-live="polite">
        <span className="instalacao__selo"><Texto mensagem={"aguardando o pagamento"} /></span>
        <h2><Texto mensagem={"Esperando a confirmação do Mercado Pago"} /></h2>
        <p className="instalacao__detalhe"><Texto mensagem={"Esta página confere sozinha a cada poucos segundos. Pedido "} />{dados.ref} · {PLANOS[dados.plano as keyof typeof PLANOS]?.nome ?? dados.plano}.
        </p>
      </aside>
    );
  }

  const alcance = alcanceDoPlano(dados.plano);
  const ativa = estado.situacao === "valida" && estado.carga.id === dados.ref;

  return (
    <aside className="instalacao instalacao--pronta" aria-live="polite">
      <span className="instalacao__selo"><Texto mensagem={"pago · chave emitida"} /></span>
      <h2>{PLANOS[dados.plano as keyof typeof PLANOS]?.nome ?? dados.plano}<Texto mensagem={": esta é a sua chave"} /></h2>
      <pre className="chave">{chaveLegivel(dados.chave)}</pre>
      <div className="plugin__acoes">
        <button
          type="button"
          className="button"
          onClick={() => {
            void navigator.clipboard.writeText(dados.chave ?? "").then(() => setCopiado(true));
          }}
        >
          {(copiado ? <Texto mensagem={"Copiada"} /> : <Texto mensagem={"Copiar a chave"} />)}
        </button>
        {alcance.site && (
          <button type="button" className="button button--primary" onClick={() => void ativar(dados.chave ?? "")} disabled={ativa}>
            {(ativa ? <Texto mensagem={"Ativada neste navegador"} /> : <Texto mensagem={"Ativar neste navegador"} />)}
          </button>
        )}
      </div>
      <p className="instalacao__detalhe">
        {alcance.site && "No site: a chave fica guardada neste navegador; em outro computador, cole em /chave. "}
        {alcance.app && "No aplicativo: Configurações → Licença → colar a chave. "}
        {alcance.android && "No app para Android: Licença → colar a chave. "}
        {(dados.expira ? <Texto mensagem={"Vale até {0}."} partes={[String(new Date(dados.expira).toLocaleDateString("pt-BR"))]} /> : <Texto mensagem={"Não vence."} />)}<Texto mensagem={" Guarde o número do pedido: "} />{dados.ref}.
      </p>
      <p className="instalacao__detalhe"><Texto mensagem={"A chave também fica na sua conta:"} />{" "}
        <a className="converter__link" href="/conta"><Texto mensagem={"entre com o e-mail da compra"} /></a>{" "}<Texto mensagem={"em qualquer navegador para levá-la junto."} /></p>
      {voltarPara && ativa && (
        <a className="primary-action" href={voltarPara}><Texto mensagem={"Voltar para a sua conversão "} /><span aria-hidden="true">→</span>
        </a>
      )}
    </aside>
  );
}

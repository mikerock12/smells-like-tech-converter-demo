"use client";

import { Texto } from "@/app/IdiomaDoSite";
import { useEffect, useState, useSyncExternalStore } from "react";

import { formatBytes } from "@/packages/converter-core/index.mjs";

import {
  acabouDeInstalar,
  acompanharOffline,
  ehAparelhoDaApple,
  emModoApp,
  instalar,
  ouvirInstalacao,
  podeInstalar,
  type EstadoOffline,
} from "@/lib/pwa/app";

const semAssinatura = () => () => {};

/** O botão de instalar (ou o passo a passo) e o estado do modo sem internet. */
export default function InstalarApp() {
  const noApp = useSyncExternalStore(semAssinatura, emModoApp, () => false);
  const apple = useSyncExternalStore(semAssinatura, ehAparelhoDaApple, () => false);
  const direto = useSyncExternalStore(ouvirInstalacao, podeInstalar, () => false);
  const instalado = useSyncExternalStore(ouvirInstalacao, acabouDeInstalar, () => false);

  return (
    <>
      <aside className={`instalacao ${noApp || instalado ? "instalacao--pronta" : ""}`} aria-live="polite">
        {noApp ? (
          <>
            <span className="instalacao__selo"><Texto mensagem={"no app"} /></span>
            <h2><Texto mensagem={"Você já está no app"} /></h2>
            <p className="instalacao__detalhe"><Texto mensagem={"Ele abre pela tela inicial, em tela cheia. Abaixo, o que já está guardado para usar sem internet."} /></p>
          </>
        ) : instalado ? (
          <>
            <span className="instalacao__selo"><Texto mensagem={"instalado"} /></span>
            <h2><Texto mensagem={"Pronto: o Converter está na tela inicial"} /></h2>
            <p className="instalacao__detalhe"><Texto mensagem={"Abra por lá. Na primeira abertura, ele baixa o que falta para funcionar sem internet."} /></p>
          </>
        ) : direto ? (
          <>
            <h2><Texto mensagem={"Instalar como app"} /></h2>
            <p className="instalacao__detalhe"><Texto mensagem={"Um toque e o Converter vai para a tela inicial. Sem loja, sem cadastro."} /></p>
            <button type="button" className="button button--primary" onClick={() => void instalar()}><Texto mensagem={"Instalar o app"} /></button>
          </>
        ) : apple ? (
          <>
            <h2><Texto mensagem={"Instalar no iPhone ou iPad"} /></h2>
            <ol className="instalar__passos">
              <li><Texto mensagem={"Abra esta página no Safari."} /></li>
              <li><Texto mensagem={"Toque em Compartilhar (o quadrado com a seta para cima) na barra de baixo."} /></li>
              <li><Texto mensagem={"Escolha &ldquo;Adicionar à Tela de Início&rdquo; e confirme."} /></li>
            </ol>
          </>
        ) : (
          <>
            <h2><Texto mensagem={"Instalar no celular"} /></h2>
            <ol className="instalar__passos">
              <li><Texto mensagem={"Abra esta página no Chrome, no Edge ou no Samsung Internet do celular."} /></li>
              <li><Texto mensagem={"Toque no menu (⋮) e escolha &ldquo;Instalar app&rdquo; ou &ldquo;Adicionar à tela inicial&rdquo;."} /></li>
            </ol>
            <p className="instalacao__detalhe"><Texto mensagem={"No computador também dá: no Chrome e no Edge, o ícone de instalar aparece na barra de endereço."} /></p>
          </>
        )}
      </aside>

      <ModoOffline />
    </>
  );
}

function ModoOffline() {
  const [estado, setEstado] = useState<EstadoOffline | null>(null);
  const [pedido, setPedido] = useState(0);

  useEffect(() => acompanharOffline(setEstado, pedido > 0), [pedido]);

  const completo = estado?.preparado === true && !estado.erro;
  const preparando = estado?.preparando === true && !completo;

  return (
    <section className="plugin-page__secao">
      <h2 className="panel__title"><Texto mensagem={"Para usar sem internet"} /></h2>
      <p className="panel__descricao"><Texto mensagem={"O site guarda automaticamente no aparelho os motores de imagem, áudio, vídeo, PDF, legenda e OCR, inclusive na aba comum. Aguarde a preparação completa antes de desconectar. Só os motores: seus arquivos nunca."} /></p>
      {estado === null ? (
        <p className="panel__descricao"><Texto mensagem={"Este navegador ainda não preparou o modo offline. Ele aparece depois do primeiro carregamento completo do site."} /></p>
      ) : completo ? (
        <p className="notice"><Texto mensagem={"Pronto: todos os "} />{estado.total}<Texto mensagem={" arquivos dos motores estão guardados neste aparelho ("} />{formatBytes(estado.bytes)}<Texto mensagem={"). O conversor funciona sem internet."} /></p>
      ) : (
        <>
          <div className="offline__barra" role="progressbar" aria-valuemin={0} aria-valuemax={estado.total} aria-valuenow={estado.guardados}>
            <span style={{ width: `${Math.round((estado.guardados / Math.max(1, estado.total)) * 100)}%` }} />
          </div>
          <p className="panel__descricao">
            {estado.guardados}<Texto mensagem={" de "} />{estado.total}<Texto mensagem={" arquivos guardados."} /></p>
          <div className="plugin__acoes">
            <button type="button" className="button button--primary" disabled={preparando} onClick={() => setPedido((atual) => atual + 1)}>
              {(preparando ? <Texto mensagem={"Baixando…"} /> : <Texto mensagem={"Baixar tudo para usar sem internet ({0})"} partes={[String(formatBytes(estado.bytes))]} />)}
            </button>
          </div>
        </>
      )}
      <p className="panel__descricao"><Texto mensagem={"O OCR em português, inglês e espanhol já entra nessa preparação, antes do primeiro uso. "} /><a href="#nota-offline"><Texto mensagem={"* Veja as condições no rodapé."} /></a>
      </p>
    </section>
  );
}

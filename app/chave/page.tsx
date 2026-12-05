import { Texto } from "@/app/IdiomaDoSite";
import { ambiente } from "@/lib/nuvem/ambiente";
import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../SiteChrome";
import AtivarChave from "./AtivarChave";

export const metadata: Metadata = {
  title: "Minha chave — Smells Like Tech Converter",
  description: "Ative a chave do Pro neste navegador ou recupere a chave de uma compra.",
  robots: { index: false },
};

export default async function PaginaDaChave() {
  const { TURNSTILE_SITE_KEY } = await ambiente();
  return (
    <>
      <SiteHeader page="chave" />
      <main className="plugin-page">
        <header className="plugin-page__topo">
          <p className="converter__eyebrow"><Texto mensagem={"Ativar uma chave"} /></p>
          <h1><Texto mensagem={"Sua chave funciona"} /><br />
            <em><Texto mensagem={"sem internet."} /></em>
          </h1>
          <p className="plugin-page__lead"><Texto mensagem={"A chave é assinada digitalmente. A ativação registra este navegador, e o Pro funciona por até sete dias sem conexão. Quem comprou também pode"} />{" "}
            <a className="converter__link" href="/conta"><Texto mensagem={"entrar na conta"} /></a>{" "}<Texto mensagem={"com o e-mail da compra: a chave vem sozinha."} /></p>
        </header>
        <AtivarChave sitekey={TURNSTILE_SITE_KEY} />
      </main>
      <SiteFooter />
    </>
  );
}

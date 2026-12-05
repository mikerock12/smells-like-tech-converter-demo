import { Texto } from "@/app/IdiomaDoSite";
import { ambiente } from "@/lib/nuvem/ambiente";
import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../SiteChrome";
import MinhaConta from "./MinhaConta";

export const metadata: Metadata = {
  title: "Minha conta — Smells Like Tech Converter",
  description: "Entre com o e-mail da compra para ver as suas licenças e levar a chave para este navegador.",
  robots: { index: false },
};

export default async function PaginaDaConta() {
  const { TURNSTILE_SITE_KEY } = await ambiente();
  return (
    <>
      <SiteHeader page="conta" />
      <main className="plugin-page">
        <header className="plugin-page__topo">
          <p className="converter__eyebrow"><Texto mensagem={"Minha conta"} /></p>
          <h1><Texto mensagem={"Suas licenças,"} /><br />
            <em><Texto mensagem={"em qualquer navegador."} /></em>
          </h1>
          <p className="plugin-page__lead"><Texto mensagem={"Entre com o e-mail da compra: mandamos um código, sem senha nenhuma. As suas chaves ficam aqui, e a do Pro vai sozinha para este navegador. A conta é só para quem comprou; converter continua sem cadastro."} /></p>
        </header>
        <MinhaConta sitekey={TURNSTILE_SITE_KEY} />
      </main>
      <SiteFooter />
    </>
  );
}

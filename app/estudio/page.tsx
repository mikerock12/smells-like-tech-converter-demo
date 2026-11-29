import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../SiteChrome";
import Estudio from "./Estudio";

export const metadata: Metadata = {
  alternates: { canonical: "/estudio" },
  title: "Estúdio de vídeo, GIF e imagem para redes, sem upload",
  description:
    "Junte vídeos e fotos, corte, ponha texto, música e efeitos e exporte para Reels, Stories, TikTok e Shorts. Tudo no navegador, sem enviar arquivo.",
};

export default function EstudioPage() {
  return (
    <>
      <SiteHeader page="estudio" />
      <Estudio />
      <SiteFooter />
    </>
  );
}

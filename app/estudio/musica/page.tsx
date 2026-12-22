import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../../SiteChrome";
import CriacaoMusical from "./CriacaoMusical";

export const metadata: Metadata = {
  alternates: { canonical: "/estudio/musica" },
  title: "Estúdio Musical: grave, mixe e separe faixas sem upload",
  description:
    "Grave várias faixas, separe instrumentos por IA, mude tempo e tom, identifique BPM e tonalidade. Tudo no navegador, sem enviar arquivo.",
};

export default function CriacaoMusicalPage() {
  return (
    <>
      <SiteHeader page="estudio-musical" />
      <main><CriacaoMusical /></main>
      <SiteFooter />
    </>
  );
}

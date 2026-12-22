import type { Metadata } from "next";
import { SiteHeader } from "../SiteChrome";
import Player from "./Player";

export const metadata: Metadata = {
  title: "SLT Player",
  description: "Reproduza arquivos locais de áudio e vídeo, visualize imagens e PDFs e abra textos no navegador.",
  alternates: { canonical: "/player" },
};

export default function PlayerPage() {
  return <><SiteHeader page="player" /><Player /></>;
}

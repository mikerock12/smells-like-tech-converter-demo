"use client";

import { AtributosTraduzidos, Texto } from "../IdiomaDoSite";

/**
 * Os três estúdios lado a lado, com o mesmo destaque: de qualquer um se chega aos outros dois.
 * Os nomes são os mesmos do menu, da página inicial e dos apps.
 */
const ESTUDIOS = [
  { id: "video", href: "/estudio", nome: "Estúdio de Vídeo", icone: "✦" },
  { id: "imagem", href: "/editor/imagem", nome: "Estúdio de Imagem", icone: "◧" },
  { id: "musica", href: "/estudio/musica", nome: "Estúdio Musical", icone: "♫" },
] as const;

export default function OsTresEstudios({ atual }: { atual: (typeof ESTUDIOS)[number]["id"] }) {
  return (
    <AtributosTraduzidos atributos={["aria-label"]}><nav className="os-tres-estudios" aria-label="Estúdios">
      {ESTUDIOS.map((estudio) => (
        <a key={estudio.id} href={estudio.href} aria-current={estudio.id === atual ? "page" : undefined}>
          <span aria-hidden="true">{estudio.icone}</span> <Texto mensagem={estudio.nome} />
        </a>
      ))}
    </nav></AtributosTraduzidos>
  );
}

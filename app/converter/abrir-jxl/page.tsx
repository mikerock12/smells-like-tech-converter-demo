import { Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import type { Metadata } from "next";
import { SiteFooter, SiteHeader } from "../../SiteChrome";
import Editor from "../../editor/imagem/Editor";
import "../../editor/imagem/imagem.css";

export const metadata: Metadata = {
  title: "Abrir JPEG XL no navegador | Smells Like Tech Converter",
  description: "Visualize os pixels e a transparência de uma imagem JXL no dispositivo. Abra a foto no editor e exporte em PNG, JPEG, WebP ou JXL.",
  alternates: { canonical: "/converter/abrir-jxl" },
};

export default function AbrirJxl() {
  return <><SiteHeader page="converter" /><Editor titulo="Abrir JPEG XL no navegador" />
    <AtributosTraduzidos atributos={["aria-label"]}><section className="seo" aria-label="Sobre a leitura de JPEG XL"><div className="seo__coluna">
      <h2><Texto mensagem={"Onde a foto é aberta?"} /></h2>
      <p><Texto mensagem={"O navegador baixa o codec e lê a imagem no dispositivo. O editor trabalha em sRGB de 8 bits e mostra a transparência da foto."} /></p>
      <h2><Texto mensagem={"Como compartilhar a imagem?"} /></h2>
      <p><Texto mensagem={"Escolha PNG para manter a transparência ou JPEG para usar um fundo branco. Você também pode "} /><a href="/converter/jxl-para-pdf"><Texto mensagem={"criar um PDF"} /></a><Texto mensagem={" ou "} /><a href="/converter/redimensionar-jxl"><Texto mensagem={"ajustar as dimensões do JXL"} /></a>.</p>
    </div></section></AtributosTraduzidos><SiteFooter /></>;
}

import { SiteHeader } from "../../SiteChrome";
import EditorDeDocumentos from "./EditorDeDocumentos";

export const metadata = {
  alternates: { canonical: "/editor/documento" },
  title: "Editor de documentos | Smells Like Tech Converter",
  description: "Escreva e formate documentos no navegador: fontes, títulos, listas, tabelas, imagens, formas, gráficos, cabeçalho e rodapé. Exporte para Word, PDF e HTML sem enviar nada.",
};

export default function Pagina() {
  return <><SiteHeader page="documento" /><EditorDeDocumentos /></>;
}

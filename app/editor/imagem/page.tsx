import { SiteHeader } from "../../SiteChrome";
import Editor from "./Editor";
import "./imagem.css";

export const metadata = {
  alternates: { canonical: "/editor/imagem" }, title: "Estúdio de Imagem | Smells Like Tech Converter" };

export default function Pagina() {
  return <><SiteHeader page="estudio-imagem" /><Editor /></>;
}

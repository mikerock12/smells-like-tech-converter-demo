import {SiteHeader,SiteFooter} from "../SiteChrome";
import {Texto} from "../IdiomaDoSite";
import Ativacao from "./Ativacao";

export const metadata={title:"Ativar no Windows",robots:{index:false,follow:false},referrer:"no-referrer" as const};
export default function Ativar(){
  return <><SiteHeader page="precos" />
    <main className="plugin-page">
      <header className="plugin-page__topo">
        <h1><Texto mensagem="Ativar no Windows" /></h1>
        <p className="plugin-page__lead"><Texto mensagem="Copie o código do computador em Configurações → Licença. Depois importe o arquivo .lic nessa mesma tela." /></p>
      </header>
      <Ativacao />
    </main><SiteFooter /></>;
}

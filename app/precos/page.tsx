import { Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import type { Metadata } from "next";

import { COMPARATIVO, MAQUINAS_POR_LICENCA, PLANOS, formatarReais, produto } from "@/packages/converter-core/precos.mjs";
import { contagem } from "@/packages/converter-core/catalogo.mjs";
import { origemValida } from "@/packages/loja/index.mjs";

import { ANDROID_NA_PLAY } from "@/packages/converter-core/android.mjs";
import BotaoGooglePlay from "../BotaoGooglePlay";
import { SiteFooter, SiteHeader } from "../SiteChrome";
import BotaoDeCompra from "./BotaoDeCompra";

export const metadata: Metadata = {
  alternates: { canonical: "/precos" },
  title: "Preços: grátis de verdade, Pro, Windows e Android",
  description:
    "Grátis sem marca d'água e sem cadastro. Pro por R$ 19,99 a cada 31 dias ou R$ 149 por 366 dias. Windows e Android com 7 dias grátis. Ou os dois apps para sempre, com 1 ano de Pro, por R$ 349.",
};

const perguntas = [
  {
    pergunta: "O grátis tem marca d'água ou limite de qualidade?",
    resposta:
      "Nunca. O grátis converte com a mesma qualidade do Pro. Os limites são de volume: 5 arquivos por vez, vídeo até 10 minutos no navegador, PDF até 50 páginas e 5 conversões pesadas por dia pelo plugin. No Estúdio de Vídeo, 3 exportações por dia, projetos de até 1 minuto e remoção de fundo em fotos, stickers e GIFs. E dá para desligar a internet e continuar convertendo.",
  },
  {
    pergunta: "Como pago?",
    resposta: "No site ou no Windows, pague por Pix ou cartão pelo Mercado Pago. No app da Google Play, a compra é feita pela própria Play. Os novos planos não renovam automaticamente. Assinaturas antigas continuam sob controle da Play.",
  },
  {
    pergunta: "Como ativo a licença?",
    resposta: "No Android, entre com o e-mail da compra. No Windows, importe o arquivo .lic enviado por e-mail ou use o link para informar o código do computador. Use a chave Pro no site e no plugin. Em Minha conta você pode ativar outro computador.",
  },
  {
    pergunta: "Quantos aparelhos o pacote ativa?",
    resposta: "Até {0} ativações entre Windows, site e plugin. O Android usa o e-mail da compra e não ocupa essas vagas.",
  },
  {
    pergunta: "Tem garantia?",
    resposta:
      "Sete dias nas compras do site. Se não servir, mande um e-mail com o número do pedido e devolvemos. O aplicativo ainda tem 7 dias de teste completo antes de pedir licença, então dá para conferir tudo antes de pagar. Compras do Android feitas pela Google Play seguem a política de reembolso da Google Play, e você também pode nos escrever dentro de 7 dias que ajudamos a pedir.",
  },
];

export default async function PaginaDePrecos({ searchParams }: { searchParams: Promise<{ origem?: string }> }) {
  // Quem chega pelo aviso de limite traz "?origem=limite:lote"; a compra herda a origem.
  const origem = origemValida((await searchParams).origem) ?? "precos";
  const { noNavegador } = contagem();
  const planos = ["unificado-mensal","unificado-anual","completo-vitalicio"].map(id => produto(id)!);
  return (
    <>
      <SiteHeader page="precos" />

      <main className="precos">
        <header className="precos__topo">
          <p className="converter__eyebrow"><Texto mensagem={"Preços"} /></p>
          <h1><Texto mensagem={"O grátis é grátis de verdade."} /><br />
            <em><Texto mensagem={"O pago é para quem vive disso."} /></em>
          </h1>
          <p className="precos__lead"><Texto mensagem={"Como a conversão acontece no seu computador, não pagamos servidor por arquivo — e não repassamos um custo que não existe. Cobramos pelo que economiza o tempo de quem trabalha com mídia todo dia: lote sem limite, estúdio sem contador, transcrição, narração e o programa completo para Windows."} /></p>
          <AtributosTraduzidos atributos={["aria-label"]}><ul className="precos__selos" aria-label="Formas de pagamento">
            <li><Texto mensagem={"Pix"} /></li>
            <li><Texto mensagem={"Cartão"} /></li>
            <li><Texto mensagem={"Sem renovação automática no site e no Windows"} /></li>
          </ul></AtributosTraduzidos>
          <p className="precos__processado">
            <span><Texto mensagem={"Pagamentos processados pelo"} /></span>
            {/* SVG oficial do Mercado Pago, sem edição: o next/image não acrescenta nada a um vetor. */}
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <AtributosTraduzidos atributos={["alt"]}><img src="/marca/mercado-pago-branco.svg" alt="Mercado Pago" width={109} height={44} /></AtributosTraduzidos>
          </p>
        </header>

        <AtributosTraduzidos atributos={["aria-label"]}><section className="planos" aria-label="Planos">
          <article className="plano plano--gratis">
            <p className="plano__nome">{PLANOS.gratis.nome}</p>
            <p className="plano__preco">
              <strong>R$ 0</strong>
              <span><Texto mensagem={"para sempre"} /></span>
            </p>
            <p className="plano__chamada"><Texto mensagem={PLANOS.gratis.chamada} /></p>
            <ul className="plano__lista">
              <li>{noNavegador}<Texto mensagem={" ferramentas no navegador, sem instalar nada"} /></li>
              <li><Texto mensagem={"Sem marca d'água, sem cadastro, sem anúncio"} /></li>
              <li><Texto mensagem={"5 arquivos por vez · vídeo até 10 min · PDF até 50 páginas"} /></li>
              <li><Texto mensagem={"Plugin gratuito: 5 conversões pesadas por dia"} /></li>
              <li><Texto mensagem={"Estúdio de Vídeo: 3 exportações por dia, projetos de até 1 minuto"} /></li>
              <li><Texto mensagem={"Estúdio de Imagem: 3 exportações por dia em um contador próprio"} /></li>
              <li><Texto mensagem={"Transcrição, narração e OCR para experimentar"} /></li>
            </ul>
            <a className="button button--ghost plano__acao" href="/converter"><Texto mensagem={"Usar agora, sem conta"} /></a>
          </article>

          {planos.map((plano,i) => (
            <article key={plano.id} id={plano.id} className={["plano plano--app","plano plano--pro","plano plano--android"][i]}>
              <p className="plano__nome"><Texto mensagem={plano.dias === null ? "Licença vitalícia" : i === 0 ? "31 dias" : "366 dias"} /></p>
              <p className="plano__preco"><strong>{formatarReais(plano.centavos)}</strong></p>
              <p className="plano__chamada"><Texto mensagem="Windows e Android" /></p>
              <ul className="plano__lista">
                <li><Texto mensagem={plano.dias === null ? "Aplicativos vitalícios e 366 dias de Pro no site e no plugin" : "Site e plugin Pro pelo mesmo prazo"} /></li>
                <li><Texto mensagem="Até 3 ativações entre Windows, site e plugin" /></li>
                <li><Texto mensagem="Sem renovação automática" /></li>
              </ul>
              <BotaoDeCompra produto={plano.id} rotulo="Comprar a licença" destaque={i === 1} origem={origem} />
            </article>
          ))}
        </section></AtributosTraduzidos>
        <div className="plugin__acoes">
          <a className="button" href="/aplicativo"><Texto mensagem="Baixar para Windows" /></a>
          {ANDROID_NA_PLAY && <BotaoGooglePlay />}
          <a className="button button--ghost" href="/conta"><Texto mensagem="Minha conta" /></a>
        </div>

        <section className="comparativo" aria-labelledby="comparativo-titulo">
          <div className="section-heading section-heading--compacta">
            <div>
              <span><Texto mensagem={"Lado a lado"} /></span>
              <h2 id="comparativo-titulo"><Texto mensagem={"O que muda do grátis para o Pro"} /></h2>
            </div>
          </div>
          <table>
            <thead>
              <tr>
                <th scope="col"><span className="sr-only"><Texto mensagem={"Recurso"} /></span></th>
                <th scope="col"><Texto mensagem={"Grátis"} /></th>
                <th scope="col"><Texto mensagem={"Pro"} /></th>
              </tr>
            </thead>
            <tbody>
              {COMPARATIVO.map((linha) => (
                <tr key={linha.item}>
                  <th scope="row"><Texto mensagem={linha.item} /></th>
                  <td><Texto mensagem={linha.gratis} /></td>
                  <td><Texto mensagem={linha.pro} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>

        <section className="perguntas" aria-labelledby="perguntas-titulo">
          <div className="section-heading section-heading--compacta">
            <div>
              <span><Texto mensagem={"Sem letra miúda"} /></span>
              <h2 id="perguntas-titulo"><Texto mensagem={"Perguntas que a gente faria"} /></h2>
            </div>
          </div>
          <dl>
            {perguntas.map((item) => (
              <div key={item.pergunta}>
                <dt><Texto mensagem={item.pergunta} /></dt>
                <dd><Texto mensagem={item.resposta} partes={[MAQUINAS_POR_LICENCA]} /></dd>
              </div>
            ))}
          </dl>
        </section>
      </main>

      <SiteFooter />
    </>
  );
}

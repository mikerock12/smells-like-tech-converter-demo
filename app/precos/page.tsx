import { Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import type { Metadata } from "next";

import { COMPARATIVO, DIAS_DE_TESTE_DO_APP, MAQUINAS_POR_LICENCA, PLANOS, economiaDoAnual, formatarReais, produto } from "@/packages/converter-core/precos.mjs";
import { ANDROID_NA_PLAY } from "@/packages/converter-core/android.mjs";
import { contagem } from "@/packages/converter-core/catalogo.mjs";
import { origemValida } from "@/packages/loja/index.mjs";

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
    pergunta: "Por que não tem renovação automática no site e no Windows?",
    resposta:
      "Porque cancelar assinatura é a reclamação número um dos conversores por aí. No site e no Windows, cada pagamento libera um período: 31 dias ou 366 dias, no Pro e também no aplicativo para Windows. Acabou, você decide se paga de novo. Não existe o que cancelar, e ninguém cobra sem você clicar. A única exceção é o mensal do Android: assinatura mensal de R$ 19,99 que renova automaticamente pela Google Play; cancele quando quiser na Play.",
  },
  {
    pergunta: "Preciso criar conta?",
    resposta:
      "Não. Depois do pagamento você recebe uma chave. Cola no site (ou no aplicativo) e pronto. A chave se prova sozinha, com assinatura digital: não consulta servidor nenhum, funciona sem internet e não sabe nada sobre os seus arquivos.",
  },
  {
    pergunta: "Como pago?",
    resposta:
      "Pelo Mercado Pago: Pix, cartão de crédito, cartão de débito ou boleto. O pagamento acontece no site deles; nós nunca vemos o número do seu cartão. Pix libera a chave em segundos.",
  },
  {
    pergunta: "O que é 'vitalício' exatamente?",
    resposta:
      `Pagou uma vez, é seu. A licença do aplicativo para Windows vale em até {0} computadores seus, não vence, e inclui todas as atualizações. A do Android vale nos celulares com a mesma conta Google. O Pro não tem versão vitalícia: é por 31 ou 366 dias. O pacote “Tudo, para sempre” deixa os dois aplicativos vitalícios e inclui 1 ano de Pro no site e no plugin.`,
  },
  {
    pergunta: "Quantos aparelhos o pacote ativa?",
    resposta:
      "No computador: até 3 ativações somando Windows, site e plugin. No celular: o Android vale nos celulares da mesma conta Google e não entra nessa conta de 3. A chave do pacote é ativada no app para Android em Licença → “Ativar uma chave”.",
  },
  {
    pergunta: "E se eu perder a chave?",
    resposta:
      "Ela fica na página de confirmação, vai por e-mail e pode ser recuperada a qualquer momento com o e-mail da compra e o número do pedido, em /chave.",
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
  const mensal = produto("pro-mensal")!;
  const anual = produto("pro-anual")!;
  const app = produto("app-vitalicio")!;
  const appMensal = produto("app-mensal")!;
  const completo = produto("completo-vitalicio")!;
  const android = produto("android-vitalicio")!;
  const androidMensal = produto("android-mensal")!;
  // O app para Android é vendido dentro dele, pela Google Play: aqui é apresentado, com o
  // caminho da compra, e o "Tudo, para sempre" (vendido aqui) também o libera.
  const { total, noNavegador } = contagem();
  // Quanto o pacote completo economiza em relação a comprar as mesmas partes separadas: os dois
  // aplicativos vitalícios e um ano de Pro (o pacote inclui 1 ano de Pro, não um Pro vitalício).
  const separado = app.centavos + android.centavos + anual.centavos;
  const economia = separado - completo.centavos;
  const opcoes: { nome: string; site: string; windows: React.ReactNode; celular: React.ReactNode; preco: React.ReactNode; destaque?: boolean }[] = [
    { nome: PLANOS.completo.nome, site: "Pro por 1 ano incluído", windows: "Vitalício", celular: "Vitalício", preco: <Texto mensagem="{0}, uma vez" partes={[formatarReais(completo.centavos)]} />, destaque: true },
    { nome: "Só o celular", site: "Grátis", windows: "—", celular: "Vitalício ou mensal", preco: <Texto mensagem="{0} uma vez, ou {1}/mês pela Google Play" partes={[formatarReais(android.centavos), formatarReais(androidMensal.centavos)]} /> },
    { nome: "Só o Windows", site: "Grátis", windows: "Vitalício ou 31 dias", celular: "—", preco: <Texto mensagem="{0} uma vez, ou {1} por 31 dias" partes={[formatarReais(app.centavos), formatarReais(appMensal.centavos)]} /> },
    { nome: "Só o site e o plugin", site: "Pro", windows: "—", celular: "—", preco: <Texto mensagem="{0} por 31 dias ou {1} por 366 dias" partes={[formatarReais(mensal.centavos), formatarReais(anual.centavos)]} /> },
    { nome: PLANOS.gratis.nome, site: "Com limites de volume", windows: <Texto mensagem="{0} dias de teste" partes={[DIAS_DE_TESTE_DO_APP]} />, celular: <Texto mensagem="{0} dias de teste" partes={[DIAS_DE_TESTE_DO_APP]} />, preco: "R$ 0" },
  ];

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
            <li><Texto mensagem={"Boleto"} /></li>
            <li><Texto mensagem={"Sem renovação automática no site e no Windows"} /></li>
          </ul></AtributosTraduzidos>
          <p className="precos__nota-selo"><Texto mensagem={"Única exceção: mensal do Android, que renova automaticamente pela Google Play e pode ser cancelado lá."} /></p>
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

          <article className="plano plano--pro">
            <span className="plano__fita"><Texto mensagem={"mais escolhido"} /></span>
            <p className="plano__nome">{PLANOS.pro.nome}</p>
            <p className="plano__preco">
              <strong>{formatarReais(mensal.centavos)}</strong>
              <span><Texto mensagem={"por 31 dias · ou "} />{formatarReais(anual.centavos)}<Texto mensagem={" por 366 dias ("} />{economiaDoAnual()}<Texto mensagem={"% menos)"} /></span>
            </p>
            <p className="plano__chamada"><Texto mensagem={PLANOS.pro.chamada} /></p>
            <ul className="plano__lista">
              <li><Texto mensagem={"Tudo do grátis, sem nenhum limite de volume"} /></li>
              <li><Texto mensagem={"Transcrição e legenda em português, sem contador"} /></li>
              <li><Texto mensagem={"Narração, OCR em lote e PDF → Word"} /></li>
              <li><Texto mensagem={"Estúdio de Vídeo sem limite: exportações, duração e fundo removido também em vídeo"} /></li>
              <li><Texto mensagem={"Presets salvos e fila prioritária"} /></li>
              <li><Texto mensagem={"Vale no site e no plugin, neste e em qualquer computador"} /></li>
            </ul>
            <div className="plano__acoes">
              <BotaoDeCompra produto={mensal.id} rotulo={<Texto mensagem="Pro 31 dias · {0}" partes={[formatarReais(mensal.centavos)]} />} destaque origem={origem} />
              <BotaoDeCompra produto={anual.id} rotulo={<Texto mensagem="Pro 366 dias · {0}" partes={[formatarReais(anual.centavos)]} />} origem={origem} />
            </div>
            <p className="plano__nota"><Texto mensagem={mensal.nota} /></p>
          </article>

          <article className="plano plano--app">
            <p className="plano__nome"><Texto mensagem={PLANOS.app.nome} /></p>
            <p className="plano__preco">
              <strong>{formatarReais(app.centavos)}</strong>
              <span><Texto mensagem={"pagamento único · ou "} />{formatarReais(appMensal.centavos)}<Texto mensagem={" por 31 dias"} /></span>
            </p>
            <p className="plano__chamada"><Texto mensagem={PLANOS.app.chamada} /></p>
            <ul className="plano__lista">
              <li><Texto mensagem={"Todas as "} />{total}<Texto mensagem={" ferramentas, com janela, sem depender do site"} /></li>
              <li><Texto mensagem={"Vídeo de qualquer tamanho com a sua placa de vídeo"} /></li>
              <li><Texto mensagem={"Fila com histórico, lote a partir de pastas, presets"} /></li>
              <li><Texto mensagem={"Funciona sem internet, para sempre"} /></li>
              <li><Texto mensagem={"Até "} />{MAQUINAS_POR_LICENCA}<Texto mensagem={" computadores · "} />{DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias de teste antes de pagar"} /></li>
            </ul>
            <div className="plano__acoes">
              <BotaoDeCompra produto={app.id} rotulo={<Texto mensagem="Licença vitalícia · {0}" partes={[formatarReais(app.centavos)]} />} destaque origem={origem} />
              <BotaoDeCompra produto={appMensal.id} rotulo={<Texto mensagem="31 dias · {0}" partes={[formatarReais(appMensal.centavos)]} />} origem={origem} />
              <a className="button button--ghost" href="/aplicativo"><Texto mensagem={"Baixar e testar por "} />{DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias"} /></a>
            </div>
            <p className="plano__nota"><Texto mensagem={app.nota} /><Texto mensagem={" 31 dias: "} /><Texto mensagem={appMensal.nota} /></p>
          </article>
        </section></AtributosTraduzidos>

        {ANDROID_NA_PLAY && (
          <section className="android-planos" id="android" aria-labelledby="android-titulo">
            <div className="android-planos__topo">
              <p className="converter__eyebrow"><Texto mensagem={PLANOS.android.nome} /><Texto mensagem={" · Google Play"} /></p>
              <h2 id="android-titulo"><Texto mensagem={"O conversor inteiro no celular. "} /><em>{DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias grátis para testar."} /></em>
              </h2>
              <p><Texto mensagem={"Converter, Estúdio de Vídeo, Estúdio de Imagem, Estúdio Musical, figurinhas do WhatsApp, transcrição, narração e OCR, no próprio celular e sem internet. O plugin é só para Windows: no celular, é este app que faz tudo."} /></p>
            </div>
            <div className="android-planos__opcoes">
              <article className="plano">
                <p className="plano__nome"><Texto mensagem={"Assinatura mensal"} /></p>
                <p className="plano__preco">
                  <strong>{formatarReais(androidMensal.centavos)}</strong>
                  <span><Texto mensagem={"por mês, pela Google Play"} /></span>
                </p>
                <p className="plano__chamada"><Texto mensagem={"Para começar pagando pouco."} /></p>
                <ul className="plano__lista">
                  <li><Texto mensagem={"Assinatura mensal de R$ 19,99 que renova automaticamente pela Google Play; cancele quando quiser na Play."} /></li>
                  <li><Texto mensagem={"Troque pela vitalícia a qualquer momento"} /></li>
                </ul>
              </article>
              <article className="plano plano--pro">
                <span className="plano__fita"><Texto mensagem={"sem mensalidade"} /></span>
                <p className="plano__nome"><Texto mensagem={"Licença vitalícia"} /></p>
                <p className="plano__preco">
                  <strong>{formatarReais(android.centavos)}</strong>
                  <span><Texto mensagem={"uma vez, pela Google Play"} /></span>
                </p>
                <p className="plano__chamada"><Texto mensagem={"Para quem vai usar sempre."} /></p>
                <ul className="plano__lista">
                  <li><Texto mensagem={"Pagamento único, que não vence"} /></li>
                  <li><Texto mensagem={"Todas as atualizações incluídas"} /></li>
                  <li><Texto mensagem={"Vale nos celulares com a mesma conta Google"} /></li>
                </ul>
              </article>
            </div>
            <div className="android-planos__como">
              <h3><Texto mensagem={"Como assinar ou comprar"} /></h3>
              <ol>
                <li><strong><Texto mensagem={"Instale pela Google Play."} /></strong><Texto mensagem={" O app sai só pela loja oficial, e as atualizações chegam sozinhas."} /></li>
                <li><strong><Texto mensagem={"Use tudo por "} />{DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias."} /></strong><Texto mensagem={" Sem cartão, sem criar conta no app, sem marca d'água."} /></li>
                <li>
                  <strong><Texto mensagem={"No app, abra Licença"} /></strong><Texto mensagem={" e toque em “Assinar por mês” ou “Licença vitalícia, uma vez”. O pagamento é pela Google Play, com a forma de pagamento da sua conta Google."} /></li>
                <li>
                  <strong><Texto mensagem={"Já tem o “"} /><Texto mensagem={PLANOS.completo.nome} />”?</strong><Texto mensagem={" Em Licença, toque em “Ativar uma chave” e cole a sua chave: não paga de novo. Trocou de celular? “Já comprei: restaurar a compra”."} /></li>
              </ol>
              <div className="android-planos__acoes">
                <BotaoGooglePlay />
                <a className="button button--ghost" href="/android"><Texto mensagem={"Ver o que o app faz"} /></a>
              </div>
            </div>
          </section>
        )}

        <section className="combo" aria-labelledby="combo-titulo">
          <div>
            <p className="converter__eyebrow"><Texto mensagem={PLANOS.completo.nome} /><Texto mensagem={" · apps vitalícios + 1 ano de Pro"} /></p>
            <h2 id="combo-titulo">
              <Texto mensagem={PLANOS.completo.chamada} />. <em>{formatarReais(completo.centavos)}<Texto mensagem={", uma vez."} /></em>
            </h2>
            <p>
              <Texto mensagem={PLANOS.completo.descricao} /><Texto mensagem={" Comprando as mesmas partes separadas (Windows vitalício "} />{formatarReais(app.centavos)}<Texto mensagem={", Android vitalício"} />{" "}
              {formatarReais(android.centavos)}<Texto mensagem={" e 1 ano de Pro "} />{formatarReais(anual.centavos)}<Texto mensagem={"), seriam"} />{" "}
              {formatarReais(separado)}<Texto mensagem={": o pacote economiza "} /><strong>{formatarReais(economia)}</strong><Texto mensagem={". Os aplicativos não vencem; o Pro vale 1 ano a partir da compra e depois pode ser renovado à parte, se você quiser. No celular, a chave é ativada no app, em Licença → “Ativar uma chave”."} /></p>
          </div>
          <div className="combo__acao">
            <BotaoDeCompra produto={completo.id} rotulo={<Texto mensagem="Levar tudo · {0}" partes={[formatarReais(completo.centavos)]} />} destaque origem={origem} />
            <small><Texto mensagem={completo.nota} /></small>
          </div>
        </section>

        <section className="comparativo comparativo--opcoes" aria-labelledby="opcoes-titulo">
          <div className="section-heading section-heading--compacta">
            <div>
              <span><Texto mensagem={"Monte do seu jeito"} /></span>
              <h2 id="opcoes-titulo"><Texto mensagem={"Qual combinação escolher"} /></h2>
            </div>
          </div>
          <div className="comparativo__rolagem">
            <table>
              <thead>
                <tr>
                  <th scope="col"><Texto mensagem={"Opção"} /></th>
                  <th scope="col"><Texto mensagem={"Site e plugin"} /></th>
                  <th scope="col">Windows</th>
                  <th scope="col">Android</th>
                  <th scope="col"><Texto mensagem={"Preço"} /></th>
                </tr>
              </thead>
              <tbody>
                {opcoes.map((opcao) => (
                  <tr key={opcao.nome} className={opcao.destaque ? "comparativo__destaque" : undefined}>
                    <th scope="row"><Texto mensagem={opcao.nome} /></th>
                    <AtributosTraduzidos atributos={["data-rotulo"]}><td data-rotulo="Site e plugin"><Texto mensagem={opcao.site} /></td></AtributosTraduzidos>
                    <td data-rotulo="Windows"><Texto mensagem={opcao.windows} /></td>
                    <td data-rotulo="Android"><Texto mensagem={opcao.celular} /></td>
                    <AtributosTraduzidos atributos={["data-rotulo"]}><td data-rotulo="Preço" className="comparativo__preco"><Texto mensagem={opcao.preco} /></td></AtributosTraduzidos>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="estudio__dica"><Texto mensagem={"Dá para combinar: quem só usa o celular assina o Android; quem trabalha no computador fica com o Windows ou com o Pro; quem usa tudo economiza "} />{formatarReais(economia)}<Texto mensagem={" com o pacote completo. O site é sempre grátis, com limites de volume."} /></p>
        </section>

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

import type { Metadata } from "next";

import { DIAS_DE_TESTE_DO_APP, MAQUINAS_POR_LICENCA } from "@/packages/converter-core/precos.mjs";

import { SiteFooter, SiteHeader } from "../SiteChrome";

export const metadata: Metadata = {
  alternates: { canonical: "/termos" },
  title: "Termos de uso — Smells Like Tech Converter",
  description: "Termos do site, plugin e aplicativo Windows, com acesso aos Termos de Serviço do app Android.",
};

export default function PaginaDeTermos() {
  return (
    <>
      <SiteHeader page="outra" />
      <main className="plugin-page legal">
        <header className="plugin-page__topo">
          <p className="converter__eyebrow">Termos de uso</p>
          <h1>
            Regras simples,
            <br />
            <em>escritas para gente.</em>
          </h1>
          <p className="plugin-page__lead">
            Instalou o Converter no celular? Leia os <a href="/android/termos">Termos de Serviço do app Android</a>,
            incluindo assinatura, compra única, cancelamento, reembolso e suporte.
          </p>
        </header>

        <section className="plugin-page__secao">
          <h2 className="panel__title">1. O serviço</h2>
          <p>
            O Smells Like Tech Converter é um conjunto de ferramentas de conversão e edição de mídia que roda no seu
            navegador, no plugin e no aplicativo para Windows, todos operados pela Smells Like Tech Informática
            (CNPJ 30.054.253/0001-09). O plano grátis pode ser usado sem cadastro, para qualquer fim, inclusive
            comercial.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">2. Chaves e licenças</h2>
          <p>
            Os planos unificados valem por 31 ou 366 dias no Android, no Windows, no site e no plugin.
            No vitalício, Windows e Android não vencem e o Pro no site e no plugin dura 366 dias.
            Use o e-mail da compra no Android e o arquivo .lic no Windows. O limite de {MAQUINAS_POR_LICENCA}
            {" "}ativações soma Windows, site e plugin. Valem as condições originais das licenças anteriores.
          </p>
          <p>
            O plano Pro é liberado por uma chave de acesso válida pelo período comprado (31 ou 366 dias), no site e no
            plugin, em qualquer computador seu. Não há renovação automática: ao fim do período, a chave passa a valer
            como plano grátis até que você compre outra.
          </p>
          <p>
            A licença vitalícia do aplicativo é pessoal, não vence, inclui as atualizações e pode ser ativada em até{" "}
            {MAQUINAS_POR_LICENCA} computadores de uso do titular. O aplicativo pode ser usado por completo por{" "}
            {DIAS_DE_TESTE_DO_APP} dias antes de pedir a licença.
          </p>
          <p>A chave não pode ser revendida nem publicada. Chaves compartilhadas publicamente podem ser desativadas nas versões seguintes.</p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">3. Pagamento, garantia e reembolso</h2>
          <p>
            Os pagamentos feitos no site são processados pelo Mercado Pago. Você tem 7 dias corridos após a compra no site para pedir
            reembolso integral, por qualquer motivo, informando o número do pedido. Após o reembolso, a chave
            correspondente deixa de ser válida.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">4. Responsabilidade</h2>
          <p>
            Você é responsável pelo conteúdo que converte e pelos direitos sobre ele. As ferramentas são fornecidas
            como estão; fazemos o possível para que funcionem em todos os navegadores modernos, mas capacidades como
            WebCodecs dependem do navegador e do hardware de cada um — quando algo não é possível no navegador, o site
            diz e aponta o plugin. Não nos responsabilizamos por perdas decorrentes de arquivos corrompidos na origem
            ou de conversões interrompidas.
          </p>
          <p>
            A dublagem cria vozes por inteligência artificial. Ao usá-la, você concorda em usar gravações suas ou que
            tenha direito de usar, em não imitar a voz de alguém nem se passar por outra pessoa sem autorização, em
            avisar que a voz é gerada por IA quando publicar o resultado e em seguir as{" "}
            <a href="/modelos/dublagem-creditos.txt">regras de uso dos modelos de voz</a>, que valem para todos os
            aplicativos.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">5. SLT Cloud Sync e backups portáveis</h2>
          <p>
            A sincronização via SLT Cloud Sync é opcional e utiliza exclusivamente a área privada do aplicativo no
            Google Drive do próprio usuário, sujeita à cota e aos termos do Google. Itens enviados à lixeira permanecem
            recuperáveis por 90 dias a partir da confirmação e são removidos automaticamente após esse prazo enquanto
            houver autorização válida. Backups portáveis <code>.sltbackup</code> protegidos por senha utilizam
            criptografia local sem recuperação de senha perdida.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">6. Software de terceiros</h2>
          <p>
            O produto usa componentes de código aberto, entre eles FFmpeg (LGPL, no aplicativo e no plugin), whisper.cpp,
            Tesseract, pdf.js, pdf-lib, mediabunny, jSquash, lamejs, UTIF.js (MIT) e libheif (LGPL-3.0), cada um sob a
            própria licença. O libheif, que lê fotos HEIC no navegador, é um módulo separado, baixado à parte só quando
            aparece um HEIC; o código-fonte dele é público (github.com/strukturag/libheif) e a versão usada é a do pacote
            libheif-js 1.23.2. As atribuições acompanham o instalador e estão disponíveis mediante pedido.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">7. Foro</h2>
          <p>
            Aplicam-se os direitos e o foro que a legislação assegura ao consumidor. Quando a escolha de foro for permitida,
            fica eleito o foro de Porto Alegre/RS. Última atualização: 24 de dezembro de 2026.
          </p>
        </section>
      </main>
      <SiteFooter />
    </>
  );
}

import { Texto } from "@/app/IdiomaDoSite";
import type { Metadata } from "next";

import { ANDROID_NA_PLAY } from "@/packages/converter-core/android.mjs";
import { DIAS_DE_TESTE_DO_APP, formatarReais, produto } from "@/packages/converter-core/precos.mjs";

import BotaoGooglePlay from "../BotaoGooglePlay";
import { SiteFooter, SiteHeader } from "../SiteChrome";

export const metadata: Metadata = {
  alternates: { canonical: "/android" },
  title: "App para Android: converta tudo no celular, sem upload",
  description:
    "O conversor completo no celular: imagem, vídeo, áudio, PDF, transcrição, OCR e narração, sem enviar arquivo. Na Google Play, com 7 dias de teste.",
};

const passos = [
  {
    titulo: "Instale pela Google Play",
    corpo: "O app sai só pela loja oficial do Android. As atualizações chegam sozinhas, como em qualquer app da Play.",
  },
  {
    titulo: "Use tudo por 7 dias",
    corpo:
      "Escolha arquivos no app ou compartilhe da galeria, do WhatsApp ou do app Arquivos e escolha Converter. Os resultados vão para Downloads/SmellsLikeTech. O teste é completo, sem marca d'água nem qualidade reduzida.",
  },
  {
    titulo: "Gostou? Assine ou compre uma vez",
    corpo:
      "Dentro do app, pelo Google Play. Mensal: R$ 19,99/mês, assinatura que renova automaticamente pela Google Play; cancele quando quiser na Play. Vitalícia: R$ 249, pagamento único. As duas valem nos celulares com a mesma conta Google. Quem já tem o “Tudo, para sempre” ativa a chave no app e não paga de novo.",
  },
];

export default function PaginaDoAndroid() {
  const licenca = produto("android-vitalicio")!;
  const mensal = produto("android-mensal")!;

  return (
    <>
      <SiteHeader page="outra" />

      <main className="plugin-page">
        <header className="plugin-page__topo">
          <p className="converter__eyebrow">
            {(ANDROID_NA_PLAY ? <Texto mensagem={"Na Google Play"} /> : <Texto mensagem={"Em breve na Google Play"} />)} · {DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias de teste · Android 9 ou mais novo"} /></p>
          <h1><Texto mensagem={"O conversor completo no celular,"} /><br />
            <em><Texto mensagem={"mensal ou vitalício, você escolhe."} /></em>
          </h1>
          <p className="plugin-page__lead"><Texto mensagem={"O plugin é um programa para Windows e "} /><strong><Texto mensagem={"não funciona no celular"} /></strong><Texto mensagem={". No celular, quem faz tudo é este app: as mesmas conversões do aplicativo para Windows (imagem, vídeo, áudio, PDF e documentos), transcrição com o Whisper, OCR e narração, no próprio aparelho e sem o site. Nenhum arquivo sai do celular. Teste tudo por"} />{" "}
            {DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias; se ficar, a licença vitalícia custa "} /><strong>{formatarReais(licenca.centavos)}</strong><Texto mensagem={", pago uma vez só dentro do app, ou assine por "} /><strong>{formatarReais(mensal.centavos)}</strong><Texto mensagem={" por mês, com renovação automática pela Google Play, e cancele quando quiser na Play."} /></p>

          {ANDROID_NA_PLAY ? (
            <div className="android-planos__acoes">
              <BotaoGooglePlay />
              <a className="button button--ghost" href="/precos#android"><Texto mensagem={"Ver os preços"} /></a>
            </div>
          ) : (
            <p className="notice"><Texto mensagem={"O app está nos testes finais da Google Play e chega em breve. Quando sair, o link da loja aparece aqui. Enquanto isso, o site funciona no celular e"} />{" "}
              <a className="converter__link" href="/instalar"><Texto mensagem={"instala como app"} /></a><Texto mensagem={", com imagem, áudio, vídeo curto e PDF no navegador."} /></p>
          )}
        </header>

        <section className="plugin-page__secao">
          <h2 className="panel__title">{(ANDROID_NA_PLAY ? <Texto mensagem={"Como funciona"} /> : <Texto mensagem={"Como vai funcionar"} />)}</h2>
          <ol className="passos">
            {passos.map((passo, indice) => (
              <li key={passo.titulo}>
                <span>{indice + 1}</span>
                <div>
                  <strong><Texto mensagem={passo.titulo} /></strong>
                  <p><Texto mensagem={passo.corpo} /></p>
                </div>
              </li>
            ))}
          </ol>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title"><Texto mensagem={"O que ele faz"} /></h2>
          <div className="grid">
            <div className="cartao">
              <strong><Texto mensagem={"Imagem"} /></strong>
              <p><Texto mensagem={"Converter entre JPG, PNG, WEBP, AVIF, TIFF, BMP, GIF e ICO, comprimir, redimensionar, mudar a proporção, girar e juntar em PDF. Abre HEIC, a foto do iPhone."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"Vídeo"} /></strong>
              <p><Texto mensagem={"MP4, MKV, MOV, WEBM e AVI: converter, comprimir, cortar, tirar o áudio, virar GIF ou imagens. O H.264 sai do processador de vídeo do próprio celular."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"Áudio e transcrição"} /></strong>
              <p><Texto mensagem={"MP3, WAV, FLAC, AAC, M4A, OGG, OPUS e WMA, com bitrate e corte. O áudio do WhatsApp vira texto ou legenda (TXT, SRT, VTT) com o Whisper, no aparelho."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"PDF e documentos"} /></strong>
              <p><Texto mensagem={"Juntar, dividir, girar, virar imagens ou Word com OCR. DOC, DOCX, ODT, RTF, planilhas, apresentações, EPUB e HTML viram PDF, DOCX, TXT, HTML, Markdown ou CSV."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"OCR e narração"} /></strong>
              <p><Texto mensagem={"Texto de foto e de PDF escaneado, e texto ou legenda virando áudio com a voz do celular, em português."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"Estúdio de Vídeo"} /></strong>
              <p><Texto mensagem={"Reels, TikTok e Shorts no tamanho certo, com cortes, textos, efeitos animados, transições, música, legendas automáticas e fundo removido."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"Estúdio Musical"} /></strong>
              <p><Texto mensagem={"Grave várias faixas ouvindo as outras e separe instrumentos por IA. Mude a velocidade com ou sem alterar o tom, transponha por semitons, identifique BPM e tonalidade e iguale o ritmo entre faixas. Exporte em WAV, FLAC, MP3, AAC ou Opus."} /></p>
            </div>
            <div className="cartao">
              <strong><Texto mensagem={"Figurinhas do WhatsApp"} /></strong>
              <p><Texto mensagem={"Crie figurinhas estáticas ou animadas com fotos, GIFs e vídeos. Recorte, remova o fundo e adicione até 10 segundos de áudio. No WhatsApp 2.26.48.10 ou mais recente, toque na figurinha na conversa para ouvir."} /></p>
            </div>
          </div>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title"><Texto mensagem={"Antes de instalar, saiba"} /></h2>
          <ul className="ressalvas">
            <li>
              <strong><Texto mensagem={"O processamento é no celular."} /></strong><Texto mensagem={" Internet é usada na loja, nos catálogos online e para baixar modelos sob demanda. O Whisper precisa de um modelo, baixado quando você pede (de 74 MB a 1 GB); o Small, recomendado, tem 465 MB."} /></li>
            <li>
              <strong><Texto mensagem={"Transcrever pesa."} /></strong><Texto mensagem={" Quanto maior o modelo, mais preciso e mais lento; num celular simples, o Medium e o Large demoram bastante. Para horas de gravação, o "} /><a href="/aplicativo"><Texto mensagem={"aplicativo para Windows"} /></a><Texto mensagem={" é mais rápido."} /></li>
            <li>
              <strong><Texto mensagem={"Depois de "} />{DIAS_DE_TESTE_DO_APP}<Texto mensagem={" dias, pede a licença."} /></strong><Texto mensagem={" O teste é completo, sem cartão, sem marca d'água nem qualidade reduzida. A compra do Android é separada da licença do Windows; o “Tudo, para sempre” vale nos dois, com a chave do pacote ativada no app."} /></li>
            <li>
              <strong><Texto mensagem={"Reembolso."} /></strong><Texto mensagem={" A compra no app é feita pela Google Play e segue a política de reembolso da Google Play: você pede pela própria Play, em play.google.com, na página de pedidos. Se preferir, escreva para converter@smellsliketech.com.br em até 7 dias da compra que a gente ajuda a pedir. A assinatura mensal se cancela na Play e não cobra os meses seguintes."} /></li>
          </ul>
          <p><a className="converter__link" href="/android/termos"><Texto mensagem={"Termos de Serviço do app Android"} /></a></p>
        </section>
      </main>

      <SiteFooter />
    </>
  );
}

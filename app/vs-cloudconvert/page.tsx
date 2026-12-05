import { Texto } from "@/app/IdiomaDoSite";
import Artigo, { PRECOS, metadadosDoArtigo } from "../Artigo";

export const metadata = metadadosDoArtigo("vs-cloudconvert");

export default function PaginaVsCloudConvert() {
  return (
    <Artigo
      slug="vs-cloudconvert"
      abertura={
        <>
          <p><Texto mensagem={"O CloudConvert é um dos conversores na nuvem mais conhecidos — e um dos mais cuidadosos. Se você está comparando, a diferença que importa é onde a conversão acontece: lá, nos servidores deles; aqui, no seu computador."} /></p>
        </>
      }
      risco={{
        titulo: "O que acontece com o arquivo no CloudConvert",
        corpo: (
          <>
            <p><Texto mensagem={"Segundo a política de privacidade do CloudConvert, os arquivos são processados em servidores na Alemanha e apagados logo depois da conversão, no máximo em 24 horas; a empresa tem certificação ISO 27001. É um cuidado acima da média."} /></p>
            <p><Texto mensagem={"Ainda assim, o arquivo precisa subir e ficar, por um tempo, fora do seu computador. Se ele tem dado pessoal de outra pessoa, isso é transferência internacional pela LGPD — veja "} /><a href="/lgpd-conversor"><Texto mensagem={"conversor de PDF e LGPD"} /></a>.
            </p>
            <p className="artigo__nota"><Texto mensagem={"Conferido em setembro de 2026 na página de privacidade do CloudConvert (cloudconvert.com/privacy). Políticas mudam: vale conferir a versão atual."} /></p>
          </>
        ),
      }}
      extra={
        <section className="artigo__secao">
          <h2><Texto mensagem={"Lado a lado"} /></h2>
          <div className="tabela-rolagem">
            <table className="tabela-comparacao">
              <thead>
                <tr>
                  <th scope="col"> </th>
                  <th scope="col"><Texto mensagem={"CloudConvert"} /></th>
                  <th scope="col">Smells Like Tech Converter</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <th scope="row"><Texto mensagem={"Onde converte"} /></th>
                  <td><Texto mensagem={"Em servidores na Alemanha"} /></td>
                  <td><Texto mensagem={"No seu navegador, no seu computador"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"O arquivo sai do computador"} /></th>
                  <td><Texto mensagem={"Sim, por upload"} /></td>
                  <td><Texto mensagem={"Não"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"Quanto tempo fica fora"} /></th>
                  <td><Texto mensagem={"Até 24 horas, pela política deles"} /></td>
                  <td><Texto mensagem={"Nunca sai"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"Funciona sem internet"} /></th>
                  <td><Texto mensagem={"Não"} /></td>
                  <td><Texto mensagem={"Sim, depois de abrir a página"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"API para sistemas"} /></th>
                  <td><Texto mensagem={"Sim, é um ponto forte"} /></td>
                  <td><Texto mensagem={"Não: é feito para pessoas"} /></td>
                </tr>
              </tbody>
            </table>
          </div>
          <p>
            <strong><Texto mensagem={"Quando o CloudConvert faz mais sentido:"} /></strong><Texto mensagem={" formato que não está aqui (e-book, planilha, apresentação) e automação por API. "} /><strong><Texto mensagem={"Quando este faz mais sentido:"} /></strong><Texto mensagem={" arquivo sensível, arquivo grande sem esperar upload, e uso sem internet."} /></p>
        </section>
      }
      passos={{
        titulo: "Como converter aqui, em 3 passos",
        conversao: "mkv-para-mp4",
        itens: [
          <p key="1">
            <strong><Texto mensagem={"Abra a conversão."} /></strong><Texto mensagem={" MKV para MP4, WEBM para MP4, WAV para MP3, AVIF para JPG: cada uma tem página própria, pronta para usar."} /></p>,
          <p key="2">
            <strong><Texto mensagem={"Solte o arquivo."} /></strong><Texto mensagem={" Sem upload, a conversão começa na hora, no seu processador e na sua placa de vídeo."} /></p>,
          <p key="3">
            <strong><Texto mensagem={"Baixe o resultado."} /></strong><Texto mensagem={" Com a aba Network aberta (F12), dá para ver que nada sai durante a conversão."} /></p>,
        ],
        outras: ["webm-para-mp4", "wav-para-mp3", "avif-para-jpg", "comprimir-pdf", "mov-para-mp4"],
      }}
      planos={
        <p><Texto mensagem={"O grátis converte "} />{PRECOS.lote}<Texto mensagem={" arquivos por vez, vídeo até "} />{PRECOS.video}<Texto mensagem={" minutos e PDF até "} />{PRECOS.pdf}<Texto mensagem={" páginas, sem cadastro. O "} /><strong><Texto mensagem={"Pro"} /></strong><Texto mensagem={" custa "} />{PRECOS.pro}<Texto mensagem={" por "} />{PRECOS.diasDoPro}<Texto mensagem={" dias ou "} />{PRECOS.proAnual}<Texto mensagem={" por ano, sem renovação automática; o"} />{" "}
          <strong><Texto mensagem={"aplicativo"} /></strong><Texto mensagem={" é vitalício, por "} />{PRECOS.app}.
        </p>
      }
      faq={[
        {
          pergunta: "O CloudConvert é inseguro?",
          resposta:
            "Não é isso. É um serviço sério, com certificação e política de exclusão clara. A diferença é de arquitetura: lá o arquivo precisa sair do computador; aqui não.",
        },
        {
          pergunta: "Tem API?",
          resposta: "Não. Este conversor é para pessoas convertendo arquivos, não para integrar sistemas.",
        },
        {
          pergunta: "Converte documento do Office?",
          resposta: "Não. Aqui estão imagem, áudio, vídeo, PDF (inclusive PDF para Word, pelo plugin) e legenda.",
        },
        {
          pergunta: "Preciso criar conta?",
          resposta: "Não, nem para usar o Pro.",
        },
      ]}
    />
  );
}

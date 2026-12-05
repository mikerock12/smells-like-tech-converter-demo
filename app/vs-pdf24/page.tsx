import { Texto } from "@/app/IdiomaDoSite";
import Artigo, { PRECOS, metadadosDoArtigo } from "../Artigo";

export const metadata = metadadosDoArtigo("vs-pdf24");

export default function PaginaVsPdf24() {
  return (
    <Artigo
      slug="vs-pdf24"
      abertura={
        <>
          <p><Texto mensagem={"O PDF24 tem duas caras: o PDF24 Tools, que roda no site deles, e o PDF24 Creator, um programa gratuito para Windows. Se você quer mexer em PDF sem instalar uma suíte e sem mandar o arquivo para um servidor, existe um terceiro caminho: o navegador."} /></p>
        </>
      }
      risco={{
        titulo: "O que acontece com o PDF em cada um",
        corpo: (
          <>
            <p><Texto mensagem={"No "} /><strong><Texto mensagem={"PDF24 Tools"} /></strong><Texto mensagem={", o arquivo sobe para servidores na União Europeia. Segundo a política do próprio PDF24, os arquivos e os resultados costumam ser apagados cerca de uma hora depois. É um serviço alemão estabelecido, que segue a GDPR — mas, nessa hora, o PDF está fora do seu computador."} /></p>
            <p>
              O <strong><Texto mensagem={"PDF24 Creator"} /></strong><Texto mensagem={" é um programa para Windows. Se você pode instalar programas e quer uma suíte completa de PDF, é uma boa opção gratuita. No computador do trabalho, onde instalar nem sempre é permitido, o navegador resolve."} /></p>
            <p className="artigo__nota"><Texto mensagem={"Conferido em setembro de 2026 na página de privacidade do PDF24 (pdf24.org). Políticas mudam: vale conferir a versão atual."} /></p>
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
                  <th scope="col"><Texto mensagem={"PDF24 Tools (online)"} /></th>
                  <th scope="col">Smells Like Tech Converter</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <th scope="row"><Texto mensagem={"Precisa instalar"} /></th>
                  <td><Texto mensagem={"Não"} /></td>
                  <td><Texto mensagem={"Não"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"O PDF sai do computador"} /></th>
                  <td><Texto mensagem={"Sim, por upload"} /></td>
                  <td><Texto mensagem={"Não"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"Quanto tempo fica fora"} /></th>
                  <td><Texto mensagem={"Cerca de 1 hora, pela política deles"} /></td>
                  <td><Texto mensagem={"Nunca sai"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"Funciona sem internet"} /></th>
                  <td><Texto mensagem={"Não"} /></td>
                  <td><Texto mensagem={"Sim, depois de abrir a página"} /></td>
                </tr>
                <tr>
                  <th scope="row"><Texto mensagem={"Ferramentas de PDF"} /></th>
                  <td><Texto mensagem={"Muitas, inclusive editar, assinar e proteger"} /></td>
                  <td><Texto mensagem={"As do dia a dia: juntar, dividir, girar, comprimir, converter"} /></td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      }
      passos={{
        titulo: "Como mexer no PDF pelo navegador, em 3 passos",
        conversao: "juntar-pdf",
        itens: [
          <p key="1">
            <strong><Texto mensagem={"Abra a ferramenta:"} /></strong><Texto mensagem={" juntar, dividir, girar, comprimir, PDF para JPG ou imagens para PDF."} /></p>,
          <p key="2">
            <strong><Texto mensagem={"Solte os PDFs."} /></strong><Texto mensagem={" Para juntar, arraste para pôr na ordem antes. Nada é enviado: confira na aba Network (F12)."} /></p>,
          <p key="3">
            <strong><Texto mensagem={"Baixe o resultado."} /></strong><Texto mensagem={" Para PDF para Word editável, o plugin gratuito faz no seu computador."} /></p>,
        ],
        outras: ["comprimir-pdf", "dividir-pdf", "girar-pdf", "pdf-para-jpg", "imagens-para-pdf", "pdf-para-word"],
      }}
      planos={
        <p><Texto mensagem={"O grátis trabalha com PDF até "} />{PRECOS.pdf}<Texto mensagem={" páginas e "} />{PRECOS.lote}<Texto mensagem={" arquivos por vez, sem marca d'água. PDF maior, lote e PDF para Word ficam no "} /><strong><Texto mensagem={"Pro"} /></strong> ({PRECOS.pro}<Texto mensagem={" por "} />{PRECOS.diasDoPro}<Texto mensagem={" dias); o "} /><strong><Texto mensagem={"aplicativo"} /></strong> ({PRECOS.app}<Texto mensagem={", vitalício) faz tudo em fila, sem internet."} /></p>
      }
      faq={[
        {
          pergunta: "O PDF24 é seguro?",
          resposta:
            "É um serviço alemão estabelecido, que segue a GDPR e informa quando apaga os arquivos. A diferença é que, no online, o PDF sai do computador; aqui, não.",
        },
        {
          pergunta: "Faz tudo o que o PDF24 faz?",
          resposta:
            "Não. O PDF24 tem mais ferramentas de PDF, como editar, assinar e proteger com senha. Aqui estão as do dia a dia: juntar, dividir, girar, comprimir, PDF para imagem, texto e Word, e imagem para PDF.",
        },
        {
          pergunta: "Comprimir aqui estraga o texto?",
          resposta: "Não. A compressão mexe nas fotos e na estrutura do arquivo; o texto continua texto, selecionável e pesquisável.",
        },
        {
          pergunta: "Preciso instalar alguma coisa?",
          resposta: "Não, para as ferramentas de PDF no navegador. Só PDF para Word pede o plugin.",
        },
      ]}
    />
  );
}

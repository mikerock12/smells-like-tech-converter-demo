import { Texto } from "@/app/IdiomaDoSite";
import Artigo, { PRECOS, metadadosDoArtigo } from "../Artigo";

export const metadata = metadadosDoArtigo("heic-iphone");

export default function PaginaHeicIphone() {
  return (
    <Artigo
      slug="heic-iphone"
      abertura={
        <>
          <p><Texto mensagem={"Você passou as fotos do iPhone para o Windows e elas vieram em .HEIC — e o computador não abre, ou pede para instalar extensão. O caminho mais curto: converter HEIC para JPG aqui, no navegador, sem instalar nada e sem mandar as fotos para site nenhum."} /></p>
        </>
      }
      risco={{
        titulo: "Por que não mandar as fotos para um conversor online",
        corpo: (
          <>
            <p><Texto mensagem={"Foto de celular carrega mais do que a imagem: o lugar onde foi tirada, a data e o modelo do aparelho vão gravados dentro do arquivo. E o rolo da câmera costuma ter documento, criança, casa. Subir isso para um site desconhecido é entregar tudo junto, mesmo que ele prometa apagar depois."} /></p>
            <p><Texto mensagem={"Aqui a foto é lida e convertida no seu computador. E o JPG que sai não leva a localização nem os outros metadados da foto original."} /></p>
          </>
        ),
      }}
      extra={
        <section className="artigo__secao">
          <h2><Texto mensagem={"Por que o Windows não abre HEIC"} /></h2>
          <p><Texto mensagem={"HEIC guarda a imagem com o codec HEVC, o mesmo de vídeo. Para abrir no aplicativo Fotos, o Windows precisa de duas extensões da Microsoft Store: a de imagens HEIF e a de vídeo HEVC — esta, paga. Convertendo para JPG, a foto abre em qualquer lugar, sem extensão nenhuma."} /></p>
          <h3><Texto mensagem={"Para as próximas fotos"} /></h3>
          <ul>
            <li><Texto mensagem={"No iPhone, "} /><strong><Texto mensagem={"Ajustes → Câmera → Formatos → Mais Compatível"} /></strong><Texto mensagem={" faz a câmera salvar em JPG."} /></li>
            <li>
              <strong><Texto mensagem={"Ajustes → Fotos → Transferir para Mac ou PC → Automático"} /></strong><Texto mensagem={" converte na hora de passar as fotos pelo cabo."} /></li>
          </ul>
        </section>
      }
      passos={{
        titulo: "Como converter HEIC para JPG, em 3 passos",
        conversao: "heic-para-jpg",
        itens: [
          <p key="1">
            <strong><Texto mensagem={"Abra “HEIC para JPG”."} /></strong><Texto mensagem={" A página já vem com a saída em JPG."} /></p>,
          <p key="2">
            <strong><Texto mensagem={"Solte as fotos, várias de uma vez."} /></strong><Texto mensagem={" No Safari, o próprio navegador lê o HEIC; no Chrome, no Edge e no Firefox, o leitor de HEIC (cerca de 2 MB) entra na preparação offline e roda no seu computador."} /></p>,
          <p key="3">
            <strong><Texto mensagem={"Baixe os JPGs."} /></strong><Texto mensagem={" Com a aba Network aberta (F12), dá para ver que nenhuma foto sai durante a conversão."} /></p>,
        ],
        outras: ["heic-para-png", "imagens-para-pdf", "comprimir-imagem"],
      }}
      planos={
        <p><Texto mensagem={"No grátis são "} />{PRECOS.lote}<Texto mensagem={" fotos por vez — dá para converter em levas. Para o rolo inteiro de uma vez, o "} /><strong><Texto mensagem={"Pro"} /></strong> (
          {PRECOS.pro}<Texto mensagem={" por "} />{PRECOS.diasDoPro}<Texto mensagem={" dias) não tem limite de arquivos, e o "} /><strong><Texto mensagem={"aplicativo"} /></strong> ({PRECOS.app}<Texto mensagem={", vitalício) converte pastas inteiras."} /></p>
      }
      faq={[
        {
          pergunta: "Perde qualidade?",
          resposta:
            "O JPG comprime, mas na qualidade padrão a diferença não aparece a olho nu. Se precisar de zero perda, escolha PNG, que gera arquivo maior.",
        },
        {
          pergunta: "E a Live Photo?",
          resposta: "O HEIC traz a imagem principal, que é a que sai convertida. O vídeo curto da Live Photo vem em outro arquivo, .MOV.",
        },
        {
          pergunta: "Funciona no celular?",
          resposta: "Sim, no navegador do celular também.",
        },
        {
          pergunta: "Funciona sem internet?",
          resposta: "Sim, depois de aparecer “Pronto para converter sem internet” na oficina. O leitor de HEIC já entra na preparação, antes da primeira foto. Veja as condições no rodapé.",
        },
      ]}
    />
  );
}

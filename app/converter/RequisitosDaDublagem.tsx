import { Texto } from "@/app/IdiomaDoSite";

/** Uma linha por qualidade: onde roda, o que baixa, o que a máquina precisa ter e quanto demora. */
type Linha = { nome: string; baixa: string; memoria: string; placa: string; tempo: string };
type Lugar = { titulo: string; nota: string; aviso?: string; linhas: Linha[] };

const NAO_PRECISA = "Não precisa";

/** Tempos para 10 minutos de vídeo ou de áudio, com pessoas falando em cerca de 60% do tempo. */
const LUGARES: Lugar[] = [
  {
    titulo: "Computador com Windows (aplicativo ou plugin)",
    nota: "Windows 10 ou 11 de 64 bits. Tempos medidos num processador de 4 núcleos de 2015, sem placa de vídeo dedicada: um computador mais novo termina antes.",
    linhas: [
      { nome: "Rápida", baixa: "1,6 GB", memoria: "2,3 GB", placa: NAO_PRECISA, tempo: "cerca de 15 min" },
      { nome: "Mantém a voz", baixa: "3,6 GB", memoria: "3 GB", placa: "Não precisa; com uma dedicada fica mais rápido", tempo: "de 2 h a 3 h" },
      { nome: "Qualidade máxima", baixa: "6 GB", memoria: "5,6 GB", placa: "Dedicada, com 8 GB ou mais", tempo: "cerca de 1 h (estimativa)" },
      { nome: "Música cantada (experimental)", baixa: "11 GB, e 18 GB livres no disco", memoria: "12 GB", placa: "NVIDIA com 12 GB ou mais", tempo: "cerca de 5 min por música (estimativa)" },
    ],
  },
  {
    titulo: "Sua VPS ou o Google Colab (pelo aplicativo do Windows)",
    nota: "A máquina remota faz a parte pesada, e a internet precisa ficar ligada durante todo o trabalho. No Colab, o tempo é o da placa T4 e gasta créditos da sua conta Google. Cada vez que você liga a máquina, some uns 10 minutos: ela chega vazia e instala tudo de novo. Por isso, vale dublar vários arquivos de uma vez.",
    linhas: [
      { nome: "Mantém a voz", baixa: "30 MB no computador", memoria: "1,5 GB no computador", placa: "Na máquina remota: 6 GB ou mais", tempo: "cerca de 15 min" },
      { nome: "Qualidade máxima", baixa: "30 MB no computador", memoria: "1,5 GB no computador", placa: "Na máquina remota: 8 GB ou mais", tempo: "cerca de 20 min" },
      { nome: "Música cantada (experimental)", baixa: "Nada no computador", memoria: "1,5 GB no computador", placa: "Na máquina remota: NVIDIA com 12 GB ou mais", tempo: "cerca de 5 min por música" },
    ],
  },
  {
    titulo: "Celular Android",
    nota: "Precisa de um celular de alto desempenho: Android 9 ou mais novo, processador ARM de 64 bits com 4 núcleos de 2,2 GHz ou mais e 8 GB de memória (12 GB é o ideal). A placa de vídeo não é usada. O aplicativo mede o aparelho antes de gerar e, se ele não der conta, indica a versão para PC. Tempos estimados para um POCO X7 Pro de 12 GB.",
    linhas: [
      { nome: "Rápida", baixa: "2,5 GB", memoria: "2,3 GB, num celular com 6 GB ou mais", placa: NAO_PRECISA, tempo: "cerca de 25 min (estimativa)" },
      { nome: "Mantém a voz", baixa: "3,6 GB", memoria: "3 GB, num celular com 8 GB ou mais", placa: NAO_PRECISA, tempo: "de 3 h a 4 h (estimativa)" },
    ],
  },
  {
    titulo: "Navegador, sem instalar nada",
    nota: "Chrome ou Edge atualizados, num computador com 8 GB de memória ou mais. A aba precisa ficar aberta, mas pode ficar em segundo plano.",
    aviso: "Num vídeo com mais de 2 ou 3 minutos, a opção que mantém a voz fica muito mais rápida no aplicativo ou no plugin.",
    linhas: [
      { nome: "Rápida", baixa: "2,5 GB", memoria: "2,3 GB", placa: "Ajuda bastante (WebGPU)", tempo: "de 1 h a 1 h 40 min" },
      { nome: "Mantém a voz", baixa: "3,6 GB", memoria: "3 GB", placa: "Ajuda bastante (WebGPU)", tempo: "de 4 h a 5 h (estimativa)" },
    ],
  },
];

export default function RequisitosDaDublagem() {
  return (
    <section className="requisitos" aria-labelledby="requisitos-titulo">
      <h2 id="requisitos-titulo"><Texto mensagem="O que você precisa para dublar, e quanto demora" /></h2>
      <p><Texto mensagem="Os tempos são para 10 minutos de vídeo ou de áudio, já com os modelos baixados. O download acontece uma vez só. Antes de começar, a tela mostra o tempo estimado para o seu arquivo; durante o trabalho, a porcentagem e quanto falta." /></p>
      {LUGARES.map((lugar) => (
        <div key={lugar.titulo} className="requisitos__lugar">
          <h3><Texto mensagem={lugar.titulo} /></h3>
          <p><small><Texto mensagem={lugar.nota} />{lugar.aviso && <> <Texto mensagem={lugar.aviso} /></>}</small></p>
          <div className="requisitos__rolagem">
            <table>
              <thead><tr>
                <th scope="col"><Texto mensagem="Qualidade" /></th>
                <th scope="col"><Texto mensagem="Baixa uma vez" /></th>
                <th scope="col"><Texto mensagem="Memória livre" /></th>
                <th scope="col"><Texto mensagem="Placa de vídeo" /></th>
                <th scope="col"><Texto mensagem="Tempo estimado" /></th>
              </tr></thead>
              <tbody>{lugar.linhas.map((l) => (
                <tr key={l.nome}>
                  <th scope="row"><Texto mensagem={l.nome} /></th>
                  <td><span className="requisitos__rotulo"><Texto mensagem="Baixa uma vez" />: </span><Texto mensagem={l.baixa} /></td>
                  <td><span className="requisitos__rotulo"><Texto mensagem="Memória livre" />: </span><Texto mensagem={l.memoria} /></td>
                  <td><span className="requisitos__rotulo"><Texto mensagem="Placa de vídeo" />: </span><Texto mensagem={l.placa} /></td>
                  <td><span className="requisitos__rotulo"><Texto mensagem="Tempo estimado" />: </span><Texto mensagem={l.tempo} /></td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        </div>
      ))}
      <ul>
        <li><Texto mensagem="Internet: só para baixar os modelos. Depois, a dublagem no seu aparelho funciona sem internet." /></li>
        <li><Texto mensagem="Pode minimizar ou usar outros programas: o trabalho segue em segundo plano, avisa quando termina e, se for interrompido, continua de onde parou." /></li>
        <li><Texto mensagem="“Mantém a voz” dubla para português, inglês e espanhol. As outras qualidades dublam para os seis idiomas." /></li>
        <li><Texto mensagem="Na música cantada, a letra sai mais clara em português. Nos nossos testes, em espanhol parte dos versos se perdeu e, em hindi, árabe e chinês, pouco se entendeu." /></li>
      </ul>
    </section>
  );
}

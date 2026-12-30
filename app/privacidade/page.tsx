import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../SiteChrome";

export const metadata: Metadata = {
  alternates: { canonical: "/privacidade" },
  title: "Política de privacidade — Smells Like Tech Converter",
  description: "O que o site sabe sobre você (quase nada) e o que faz com isso.",
};

export default function PaginaDePrivacidade() {
  return (
    <>
      <SiteHeader page="outra" />
      <main className="plugin-page legal">
        <header className="plugin-page__topo">
          <p className="converter__eyebrow">Política de privacidade</p>
          <h1>
            Seus arquivos
            <br />
            <em>nunca chegam até nós.</em>
          </h1>
          <p className="plugin-page__lead">
            Esta política é curta porque a arquitetura do produto é curta: a conversão acontece no seu dispositivo, e
            não existe servidor recebendo mídia. O que sobra para explicar é a loja e o que o navegador guarda.
          </p>
        </header>

        <section className="plugin-page__secao">
          <h2 className="panel__title">1. Arquivos e conteúdo</h2>
          <p>
            Imagens, áudios, vídeos, PDFs, legendas e textos que você converte, edita, transcreve ou narra{" "}
            <strong>não são enviados para servidores nossos para processamento</strong>. O processamento
            acontece no seu navegador (WebAssembly e WebCodecs) ou, se você instalar o plugin ou o aplicativo, na sua
            própria máquina. Você pode conferir pela aba Rede do navegador ou desligando a internet: a conversão
            continua.
          </p>
          <p>
            <strong>Exceção opcional — SLT Cloud Sync:</strong> se você optar explicitamente por conectar sua conta
            Google na central <a className="converter__link" href="/cloud-sync">SLT Cloud</a>, seus projetos, mídias
            de projeto e preferências sincronizáveis são transferidos diretamente do seu dispositivo para a área
            privada de dados do aplicativo (<code>appDataFolder</code>) no <strong>seu próprio Google Drive</strong>,
            usando sua própria cota. Nenhum arquivo de mídia, timeline ou conteúdo de projeto é armazenado em
            servidores próprios ou em Firebase.
          </p>
          <p>
            <strong>Exceção opcional — motor remoto do aplicativo para Windows:</strong> se você conectar a{" "}
            <strong>sua própria VPS</strong> ou o <strong>Google Colab da sua conta</strong> e ligar “Rodar na minha
            VPS” (ou “no meu Colab”), o áudio que você mandar separar, restaurar ou transcrever vai do seu computador para essa
            máquina, por conexão SSH criptografada, e é apagado dela quando o trabalho termina, é cancelado ou a conexão
            cai. Nós não recebemos o áudio, o endereço da máquina nem a chave de acesso. O recurso começa desligado.
          </p>
          <p>
            A chave SSH é criada e guardada só no seu computador; o aplicativo não pede a senha da VPS. O login do Colab é
            feito na página do Google e guardado pelo programa oficial do Google (Colab CLI) no Gerenciador de Credenciais
            do Windows; o aplicativo mostra o e-mail da conta mascarado e não o envia a nós. Na VPS valem as regras do seu
            provedor, e no Colab as do Google. A máquina baixa os modelos de música do nosso site, como o aplicativo já
            faz, os de transcrição do Hugging Face e o motor de execução dos repositórios públicos oficiais (GitHub e PyPI).
          </p>
          <p>
            Duas coisas são baixadas sob demanda, e nenhuma leva o seu arquivo: no reconhecimento de texto (OCR), o
            pacote do idioma (alguns megabytes), de um repositório público; e, na primeira foto HEIC, o leitor de HEIC
            (cerca de 2 MB), do próprio site. A imagem em si não sai do seu computador.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">2. O que fica no seu navegador</h2>
          <p>
            Guardamos no armazenamento local do navegador: a sua chave de acesso, se você ativar uma; os contadores
            diários do plano grátis; os arquivos de idioma do OCR; e, se você entrar na conta, o e-mail dela, para
            preencher a compra, e a contagem de uso ainda não enviada (ver o item 5). Nada disso é enviado a nós. Limpar os dados do site apaga tudo.
          </p>
          <p>
            Para abrir e converter sem internet, o navegador também guarda uma cópia do próprio site: as páginas e os
            motores de conversão, nunca os seus arquivos. Quem instala o app no celular guarda os motores inteiros (alguns
            megabytes). Um arquivo compartilhado com o app (no Android, pelo menu Compartilhar) passa pelo armazenamento do
            próprio aparelho até abrir na oficina, e é apagado em seguida; ele não é enviado a nenhum servidor.
          </p>
          <p>
            O único cookie é o da sessão da conta, e ele só existe para quem entra nela. Quem usa o site sem conta não
            recebe cookie nenhum. Não há pixel de rastreamento nem ferramenta de análise de terceiros.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">3. Quantas pessoas visitam cada página</h2>
          <p>
            Para saber se uma página ajuda quem procura um conversor, o servidor soma as visitas de cada página por dia, junto com a origem
            da visita: o nome do buscador que mandou a pessoa (Google, Bing), ou um rótulo nosso no endereço (por exemplo, quem chegou pelo
            aviso de limite ou pelo QR code). A soma é feita no momento em que a página é entregue; o navegador não faz nenhuma requisição a
            mais para isso.
          </p>
          <p>
            <strong>Não guardamos endereço IP, cookie, identificador do navegador, nome de arquivo nem nada que permita saber quem visitou.</strong>{" "}
            Uma linha dessa conta diz só “a página X teve N visitas no dia D, vindas de O”. Na compra, o pedido registra também de onde ela
            partiu (a página de preços ou o aviso de limite), para sabermos se esse aviso é útil.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">4. A loja</h2>
          <p>
            Ao comprar, pedimos o seu e-mail — é para onde vai a chave — e criamos um pedido com número, produto, valor
            e data. O pagamento acontece no Mercado Pago, que nos informa apenas se foi aprovado; não vemos dados de
            cartão. Guardamos o pedido, a chave emitida e o e-mail para que você possa recuperar a chave e para cumprir
            obrigações fiscais. Se configurado, enviamos a chave por e-mail através de um provedor de envio.
          </p>
          <p>
            Base legal (LGPD): execução de contrato e cumprimento de obrigação legal. Você pode pedir a exclusão dos seus
            dados de pedido a qualquer momento pelo e-mail abaixo; os registros fiscais são mantidos pelo prazo exigido
            em lei.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">5. A conta</h2>
          <p>
            Para ativar compras unificadas no Android, confirmamos o e-mail com um código enviado pelo Resend.
            O Firebase Authentication autentica a sessão. O Firestore armazena o identificador da conta, o início
            do teste, os prazos e o registro da compra. A Google Play recebe um identificador pseudonimizado.
            Conferimos o token de compra com a Google e guardamos seu resumo para evitar cobranças creditadas
            em duplicidade. A licença do Windows usa um código aleatório da instalação. Nenhuma mídia é enviada
            para ativar o produto.
          </p>
          <p>
            A conta é opcional e serve para quem comprou encontrar as próprias chaves em qualquer navegador. Ela nasce
            quando você paga um pedido ou quando entra pela primeira vez com o código que mandamos ao seu e-mail. Não
            existe senha.
          </p>
          <p>
            Guardamos o e-mail, a data em que a conta foi criada e a do último acesso. Para cada navegador conectado, uma
            sessão com a data de validade, identificada por um resumo criptográfico do cookie, e não pelo cookie em si.
            O código de acesso fica guardado só como resumo e vale por 10 minutos. As compras e as chaves são as mesmas
            da loja, achadas pelo e-mail.
          </p>
          <p>
            <strong>Histórico de uso.</strong> Com a conta aberta, o site soma por dia quantos arquivos passaram por cada
            ferramenta e o tamanho total deles, para você acompanhar o seu uso em /conta. Nunca o nome, o conteúdo ou
            qualquer dado de dentro dos arquivos. A contagem fica no navegador e é enviada quando você sai da página, nunca
            durante a conversão; por isso, com a conta aberta, a aba Rede mostra esse envio ao fechar a página. O registro
            pode ser desligado e apagado em /conta a qualquer momento. Quem usa o site sem conta não gera registro nenhum.
          </p>
          <p>
            Base legal (LGPD): execução de contrato, para a conta e as compras; legítimo interesse, para o histórico de
            uso, que você pode desligar. “Sair” encerra a sessão daquele navegador. Para apagar esta conta, escreva para o
            e-mail abaixo. Ela é separada da conta do SLT Cloud Sync, que tem os próprios passos de exclusão na seção 8.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">6. O plugin e o aplicativo</h2>
          <p>
            Os dois rodam inteiramente no seu computador e não se conectam à internet, exceto quando você escolhe baixar
            um modelo de transcrição (do repositório público do modelo) ou quando o aplicativo verifica se há versão nova
            — uma consulta que não envia identificação alguma. Os registros de uso (logs) ficam na sua máquina e nunca
            contêm o conteúdo dos arquivos.
          </p>
          <p>
            Nos três apps, &quot;Denunciar conteúdo criado por IA&quot; envia somente quando você toca em enviar, e vai só o
            motivo escolhido, o app e a versão, a qualidade da dublagem e o idioma. Nenhum arquivo, texto ou identificação
            acompanha a denúncia, que chega por e-mail à nossa equipe.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">7. O app para Android</h2>
          <p>
            O app converte, transcreve, lê texto (OCR) e narra no próprio celular: nenhum arquivo, áudio ou texto seu sai
            do aparelho nesses recursos. No Android não há anúncios, e o app não envia estatísticas de uso nem relatórios de
            erro aos nossos servidores. A única exceção são os dados técnicos do Google ML Kit, descritos abaixo. Ele lê só os arquivos que
            você escolhe ou compartilha com ele e grava os resultados em Downloads/SmellsLikeTech. A chave da licença e a
            data do começo do teste ficam guardadas no próprio app e são apagadas quando ele é desinstalado.
          </p>
          <p>
            Google ML Kit. Para ler texto em imagens e separar objetos do fundo, o app Android usa o ML Kit, uma biblioteca
            do Google que funciona no próprio aparelho. As imagens que você usa nesses recursos são processadas no celular.
            Para manter e melhorar o funcionamento da biblioteca, o ML Kit envia ao Google dados técnicos: informações sobre
            o aparelho (como modelo, versão do sistema e idioma), nome e versão do app, identificadores do dispositivo e da
            instalação, e medidas de desempenho, configuração e códigos de erro. O envio é feito de forma criptografada
            (HTTPS), e o Google trata esses dados conforme a política de privacidade do Google, com finalidade de
            diagnóstico e análise do funcionamento.
          </p>
          <p>
            O app usa conexão para baixar modelos quando você pede, para compras e restauração pelo Google Play e para
            consultar catálogos online. Ao usar o Openverse, a pesquisa envia o termo digitado e a categoria ao serviço
            de catálogo, e os arquivos escolhidos são baixados da origem. Ao buscar GIFs e figurinhas, o termo é usado
            para consultar o catálogo correspondente, com o filtro de conteúdo do próprio catálogo ligado (GIFs e figurinhas
            só até a classificação PG; o Openverse sem conteúdo adulto). Os servidores acessados recebem dados técnicos da conexão,
            como o endereço IP. As gravações, os arquivos de entrada e os projetos não são enviados nesses fluxos.
          </p>
          <p>
            Quando o app é instalado pela Google Play, a compra é feita pelo Google Play, que trata o pagamento conforme a política de
            privacidade do Google. Não recebemos dados do seu cartão. O app confere no celular a assinatura do recibo que a Play Store entrega. Quando disponível, nosso servidor consulta na Google Play o estado da compra pelo token do recibo.
          </p>
          <p>Consulte também os <a href="/android/termos">Termos de Serviço do app Android</a>.</p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">8. SLT Cloud Sync, Google Drive e Uso Limitado (Limited Use)</h2>
          <p>
            O SLT Cloud Sync é 100% opcional (opt-in) e permite continuar projetos entre navegador, Windows e Android.
            Solicitamos apenas os escopos mínimos <code>openid</code>, <code>email</code> e{" "}
            <code>https://www.googleapis.com/auth/drive.appdata</code>. O aplicativo não lê nem altera arquivos
            pessoais visíveis do seu Google Drive, Gmail, Fotos ou outros serviços.
          </p>
          <p>
            <strong>Plano de controle e manutenção de 90 dias:</strong> nosso serviço de coordenação guarda apenas
            identificador opaco derivado do <code>sub</code>, metadados técnicos mínimos (IDs de revisões, hashes
            SHA-256, agenda da lixeira e sessões por resumo criptográfico) e o token de atualização OAuth cifrado com
            AES-256-GCM para executar a limpeza automática de itens na lixeira após 90 dias mesmo com os aplicativos
            fechados. Nomes de projetos, textos e mídias não são gravados nos logs nem no banco de controle.
          </p>
          <p>
            <strong>Google API Services User Data Policy (Limited Use):</strong> o uso e a transferência de informações
            recebidas das APIs do Google pelo Smells Like Tech Converter cumprem integralmente a{" "}
            <a className="converter__link" href="https://developers.google.com/terms/api-services-user-data-policy" target="_blank" rel="noreferrer noopener">
              Política de Dados do Usuário dos Serviços de API do Google
            </a>
            , incluindo os requisitos de Uso Limitado. Não utilizamos dados do Google para publicidade, venda a
            terceiros nem treinamento de modelos de inteligência artificial.
          </p>
          <p>
            <strong>Desconexão, exclusão e backups independentes:</strong> você pode sair de um dispositivo, revogar o
            acesso do Google Drive (em <a className="converter__link" href="/cloud-sync">/cloud-sync</a> ou em{" "}
            <a className="converter__link" href="https://myaccount.google.com/permissions" target="_blank" rel="noreferrer noopener">
              myaccount.google.com/permissions
            </a>
            ), apagar os dados do aplicativo na nuvem sem apagar seus projetos locais, ou exportar/importar backups
            portáveis <code>.sltbackup</code> sem nenhuma conta conectada. Base legal (LGPD): consentimento expresso
            e execução do serviço solicitado pelo titular.
          </p>
          <h3 className="panel__title" style={{ marginTop: "1.25rem", fontSize: "1.1rem" }}>
            Como apagar sua conta do SLT Cloud Sync
          </h3>
          <p>
            Você pode apagar sua conta do SLT Cloud Sync a qualquer momento, na web em{" "}
            <a className="converter__link" href="/cloud-sync">/cloud-sync</a> ou no aplicativo para Windows e Android.
          </p>
          <ol style={{ marginLeft: "1.25rem", display: "grid", gap: "0.35rem" }}>
            <li>Com a conta conectada, toque em &ldquo;Apagar minha conta do Cloud Sync&rdquo;.</li>
            <li>Leia o aviso e confirme.</li>
            <li>Digite o código de 8 caracteres que enviamos para o e-mail da sua conta Google.</li>
          </ol>
          <p>
            <strong>Prazo para desfazer:</strong> depois da confirmação, sua conta fica em exclusão pendente por 30 dias.
            Nesse período a sincronização fica pausada e você pode desfazer a exclusão em{" "}
            <a className="converter__link" href="/cloud-sync">/cloud-sync</a> ou no aplicativo. Passados os 30 dias, tudo
            é apagado definitivamente e não pode ser recuperado.
          </p>
          <p>
            <strong>O que é apagado:</strong> o identificador interno da sua conta, o token de acesso ao Google guardado
            cifrado, os dados técnicos de sincronização e os dados do aplicativo na área privada do seu Google Drive
            (projetos, mídias de projeto e preferências sincronizadas). Os projetos guardados no seu aparelho continuam
            lá. Nós não guardamos seu e-mail, nem nomes de projetos, textos ou mídias, no servidor do Cloud Sync.
          </p>
          <p>
            <strong>O que não é apagado:</strong> a conta da loja e os seus pedidos (seção 5), que têm exclusão própria.
            Os registros fiscais de compras seguem guardados pelo prazo exigido em lei.
          </p>
          <p>
            Se quiser, você também pode revogar o acesso do Smells Like Tech Converter em{" "}
            <a className="converter__link" href="https://myaccount.google.com/permissions" target="_blank" rel="noreferrer noopener">
              myaccount.google.com/permissions
            </a>
            . Antes de apagar, você pode usar os backups <code>.sltbackup</code> para guardar seus projetos fora da nuvem.
          </p>
        </section>

        <section className="plugin-page__secao">
          <h2 className="panel__title">9. Contato</h2>
          <p>
            Smells Like Tech Informática · CNPJ 30.054.253/0001-09 · Porto Alegre/RS.
            <br />
            Dúvidas e pedidos sobre dados: <a className="converter__link" href="mailto:converter@smellsliketech.com.br">converter@smellsliketech.com.br</a>.
          </p>
          <p>Última atualização: 24 de dezembro de 2026.</p>
        </section>
      </main>
      <SiteFooter />
    </>
  );
}

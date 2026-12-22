import { AtributosTraduzidos } from "@/app/IdiomaDoSite";
import { ARTIGOS } from "@/packages/conteudo/artigos.mjs";
import { SeletorDeIdioma, Texto } from "./IdiomaDoSite";

/**
 * Cabeçalho e rodapé compartilhados.
 *
 * Todas as páginas são o mesmo site: quem chega por qualquer porta precisa continuar
 * vendo a marca e ter caminho para as outras. O menu aponta para páginas, não para
 * âncoras, porque agora existem páginas de verdade para cada assunto.
 */

type Page = "home" | "converter" | "estudio" | "estudio-imagem" | "estudio-musical" | "ferramentas" | "precos" | "plugin" | "aplicativo" | "chave" | "conta" | "cloud" | "player" | "documento" | "outra";

const links: { href: string; rotulo: string; pagina: Page }[] = [
  { href: "/player", rotulo: "SLT Player", pagina: "player" },
  // Os três estúdios lado a lado, com o mesmo peso: cada um leva aos outros dois.
  { href: "/estudio", rotulo: "Estúdio de Vídeo", pagina: "estudio" },
  { href: "/editor/imagem", rotulo: "Estúdio de Imagem", pagina: "estudio-imagem" },
  { href: "/estudio/musica", rotulo: "Estúdio Musical", pagina: "estudio-musical" },
  { href: "/editor/documento", rotulo: "Documentos", pagina: "documento" },
  { href: "/ferramentas", rotulo: "Ferramentas", pagina: "ferramentas" },
  { href: "/cloud-sync", rotulo: "SLT Cloud", pagina: "cloud" },
  { href: "/precos", rotulo: "Preços", pagina: "precos" },
  { href: "/plugin", rotulo: "Plugin", pagina: "plugin" },
  { href: "/aplicativo", rotulo: "Aplicativo", pagina: "aplicativo" },
  { href: "/conta", rotulo: "Minha conta", pagina: "conta" },
];

export function SiteHeader({ page }: { page: Page }) {
  return (
    <header className="site-header">
      <AtributosTraduzidos atributos={["title"]}><a href="/" className="brand" title="Smells Like Tech Converter — início">
        <img className="brand-mark" src="/marca/icone-256.webp" alt="" width={46} height={46} />
        <span className="brand-copy">
          <strong>Smells Like Tech</strong>
          <small>Converter</small>
        </span>
      </a></AtributosTraduzidos>
      <AtributosTraduzidos atributos={["aria-label"]}><nav aria-label="Navegação principal">
        {links.map((link) => (
          <a key={link.href} href={link.href} aria-current={page === link.pagina ? "page" : undefined}>
            <Texto mensagem={link.rotulo} />
          </a>
        ))}
        <a href="/#privacidade"><Texto mensagem={"Privacidade"} /></a>
      </nav></AtributosTraduzidos>
      <div className="site-header-acoes">
        <SeletorDeIdioma />
        {page === "converter" || page === "estudio" || page === "estudio-imagem" || page === "estudio-musical" ? (
          <a className="header-cta header-cta--quiet" href="/">
            <span className="voltar-idioma" aria-hidden="true">←</span><Texto mensagem={" Início"} />
          </a>
        ) : (
          <a className="header-cta" href="/converter"><Texto mensagem={"Abrir a oficina"} /></a>
        )}
      </div>
    </header>
  );
}

/** Chamada para a página do aplicativo, usada onde o programa completo faz falta. */
export function LinkDoAplicativo({ texto = "Ver o aplicativo" }: { texto?: string }) {
  return (
    <a className="button button--primary" href="/aplicativo">
      {texto}
    </a>
  );
}

/** Chamada para a página do plugin, usada onde ele faz falta. */
export function LinkDoPlugin({ texto = "Baixar o plugin" }: { texto?: string }) {
  return (
    <a className="button button--primary" href="/plugin">
      {texto}
    </a>
  );
}

export function SiteFooter() {
  return (
    <footer>
      <div className="footer-brand">
        <div className="brand">
          <img className="brand-mark" src="/marca/icone-256.webp" alt="" width={46} height={46} loading="lazy" />
          <span className="brand-copy">
            <strong>Smells Like Tech</strong>
            <small><Texto mensagem={"Converter"} /></small>
          </span>
        </div>
        <p><Texto mensagem={"Conversões úteis, simples e privadas."} /></p>
        <AtributosTraduzidos atributos={["aria-label"]}><nav className="footer-links" aria-label="Rodapé">
          <a href="/ferramentas"><Texto mensagem={"Ferramentas"} /></a>
          <a href="/cloud-sync"><Texto mensagem={"SLT Cloud"} /></a>
          <a href="/precos"><Texto mensagem={"Preços"} /></a>
          <a href="/conta"><Texto mensagem={"Minha conta"} /></a>
          <a href="/chave"><Texto mensagem={"Ativar uma chave"} /></a>
          <a href="/instalar"><Texto mensagem={"Instalar no celular"} /></a>
          <a href="/android"><Texto mensagem={"App para Android"} /></a>
          <a href="/privacidade"><Texto mensagem={"Privacidade"} /></a>
          <a href="/termos"><Texto mensagem={"Termos"} /></a>
          <a href="/codigo-aberto"><Texto mensagem={"Código aberto"} /></a>
        </nav></AtributosTraduzidos>
        <AtributosTraduzidos atributos={["aria-label"]}><nav className="footer-links footer-links--guias" aria-label="Guias">
          {ARTIGOS.map((item) => (
            <a key={item.slug} href={`/${item.slug}`}>
              <Texto mensagem={item.titulo} />
            </a>
          ))}
        </nav></AtributosTraduzidos>
      </div>
      <div className="footer-credits">
        <p><Texto mensagem={"Criado por "} /><strong><Texto mensagem={"Maicon Nunes"} /></strong>
        </p>
        <p><Texto mensagem={"Smells Like Tech Informática · CNPJ 30.054.253/0001-09"} /></p>
        <p>
          <a href="https://www.smellsliketech.com.br" target="_blank" rel="noreferrer noopener"><Texto mensagem={"www.smellsliketech.com.br"} /></a>
        </p>
      </div>
      <div className="footer-offline" id="nota-offline">
        <p><strong><Texto mensagem={"* Segundo plano:"} /></strong><Texto mensagem={" no navegador, mantenha a aba aberta; o sistema pode suspender a página e os workers ao bloquear o aparelho ou deixar a aba em segundo plano, mesmo offline. Para tarefas longas use o app Android, Windows ou o plugin. No Windows, a conversão ativa evita suspensão automática por inatividade, sem impedir bloqueio da tela. Suspensão manual, desligamento, encerramento forçado e restrições do sistema podem interromper o processamento."} /></p>
        <p><strong><Texto mensagem={"* Uso sem internet:"} /></strong><Texto mensagem={" aguarde o aviso “Pronto para converter sem internet” na oficina. O site guarda os motores de imagem, áudio, vídeo, PDF, legendas e OCR (português, inglês e espanhol), inclusive os que você ainda não usou. A primeira preparação e as atualizações precisam de conexão para baixar esses recursos. Se o navegador não permitir o armazenamento, limpar ou remover o cache, será preciso prepará-lo novamente. Os formatos disponíveis continuam dependendo dos codecs do navegador."} /></p>
        <p><Texto mensagem={"Narração Kokoro-82M precisa preparar o modelo neste navegador uma vez com internet; confira o tamanho no botão de preparo. Depois funciona offline. Limpar os dados do site ou perder o cache exige preparar novamente. Windows e Android já incluem as vozes. Transcrição e PDF → Word no site usam o plugin Windows com os modelos previamente instalados; depois processam localmente. Baixar o plugin, o aplicativo ou modelos novos exige internet. Entrar na conta, receber códigos por e-mail, recuperar compras/chaves, pagar e consultar/sincronizar o histórico online precisam acessar os respectivos servidores. Uma chave já salva ou colada é verificada no aparelho, sem internet. Seus arquivos nunca são enviados para conversão."} /></p>
      </div>
      <small><Texto mensagem={"© 2026 Smells Like Tech"} /></small>
    </footer>
  );
}

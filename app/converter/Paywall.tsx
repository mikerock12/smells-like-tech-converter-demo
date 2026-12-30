"use client";

import { Texto } from "@/app/IdiomaDoSite";
import type { Ferramenta } from "@/packages/converter-core/catalogo.mjs";
import { formatarReais, produto } from "@/packages/converter-core/precos.mjs";

import type { Bloqueio } from "@/lib/converter/limites";

import BotaoDeCompra from "../precos/BotaoDeCompra";

/**
 * O que aparece quando o grátis bate no limite.
 *
 * Diz o que travou, lembra que a qualidade é a mesma e oferece as duas saídas — o Pro
 * por Pix, que libera a chave na hora, e o aplicativo vitalício. Sem "desbloqueie o
 * potencial", sem "seja Pro": a pessoa quer o arquivo convertido.
 *
 * A compra leva a origem ("limite:lote") e o caminho de volta, para a página de obrigado
 * trazer a pessoa de novo à conversão que parou.
 */
export default function Paywall({ bloqueio, ferramenta }: { bloqueio: Bloqueio; ferramenta?: Ferramenta }) {
  const mensal = produto("unificado-mensal")!;
  const app = produto("completo-vitalicio")!;
  const origem = `limite:${bloqueio.contador}`;
  // Sem ferramenta, o aviso é do estúdio.
  const soNoPro = ferramenta?.plano === "pro" && bloqueio.contador === "pesado";
  const recurso = bloqueio.recurso ?? (soNoPro ? ferramenta.titulo : null);

  return (
    <aside className="paywall" aria-live="polite">
      <h3 className="paywall__titulo">{(recurso ? <Texto mensagem={"{0} faz parte do Pro."} partes={[String(recurso)]} /> : <Texto mensagem={"O grátis chegou no volume. A qualidade não muda."} />)}</h3>
      <p className="paywall__motivo"><Texto mensagem={bloqueio.mensagem} /></p>
      {ferramenta ? (
        <p><Texto mensagem={"Você já converte no seu computador, sem upload. O Pro "} />{(recurso ? <Texto mensagem={"libera “{0}” e "} partes={[String(recurso)]} /> : "")}<Texto mensagem={"tira o teto: arquivo por vez, duração de vídeo, páginas de PDF, transcrição, narração, OCR e separação de faixas."} /></p>
      ) : (
        <p><Texto mensagem={"Você já monta tudo no seu computador, sem upload e sem marca d'água. O Pro tira o teto do estúdio: exportações por dia, duração do projeto e remoção de fundo também em vídeo."} /></p>
      )}
      <p className="paywall__preco">
        <strong>
          {formatarReais(mensal.centavos)}<Texto mensagem={" por "} />{mensal.dias}<Texto mensagem={" dias."} /></strong>{" "}<Texto mensagem={"Sem renovação automática. Pix libera a chave na hora."} /></p>
      <div className="paywall__acoes">
        <BotaoDeCompra produto={mensal.id} rotulo="Pagar com Pix" destaque origem={origem} voltarDepois />
        <a className="button button--ghost" href={`/aplicativo?origem=${encodeURIComponent(origem)}`}><Texto mensagem={"Ver o aplicativo vitalício ("} />{formatarReais(app.centavos)})
        </a>
      </div>
      <p className="paywall__nota">
        <a href={`/precos?origem=${encodeURIComponent(origem)}`}><Texto mensagem={"Comparar os planos"} /></a><Texto mensagem={" · Pix, cartão ou boleto, pelo Mercado Pago."} /></p>
    </aside>
  );
}

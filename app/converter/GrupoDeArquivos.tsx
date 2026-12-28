"use client";

import { Texto, AtributosTraduzidos, useTexto } from "@/app/IdiomaDoSite";
import { useMemo, useState } from "react";

import { lugarNaSaida } from "@/packages/converter-core/volume-igual.mjs";

import { formatBytes, type FormatId } from "@/packages/converter-core/index.mjs";
import { TIPOS, ferramentasPara, type Ferramenta, type TipoDeMidia } from "@/packages/converter-core/catalogo.mjs";

import { FERRAMENTAS_DE_LOTE } from "@/lib/converter/queue";
import { camposVisiveis, type Opcoes } from "@/lib/converter/ferramentas";
import type { Bloqueio, ItemParaConverter } from "@/lib/converter/limites";
import type { Apresentacao } from "@/lib/plugin/protocolo";

import CamposDeOpcoes from "./CamposDeOpcoes";
import OpcoesDaDublagem from "./OpcoesDaDublagem";
import OpcoesDasFaixas from "./OpcoesDasFaixas";
import OpcoesDoRestaurador from "./OpcoesDoRestaurador";
import Paywall from "./Paywall";
import PreviaDoTrecho from "./PreviaDoTrecho";

export interface Item extends ItemParaConverter {
  readonly id: string;
  /** Formato identificado pelo conteúdo, quando deu para saber. */
  readonly formato?: FormatId | null;
}

export interface Grupo {
  readonly id: string;
  readonly tipo: TipoDeMidia;
  readonly itens: readonly Item[];
  readonly ferramenta: string;
  readonly opcoes: Opcoes;
  /** Quando o navegador e o plugin fazem, a pessoa escolhe. */
  readonly peloPlugin: boolean;
  readonly aviso: string | null;
  /** O limite do grátis que travou esta conversão; mostra o aviso com o Pro. */
  readonly bloqueio: Bloqueio | null;
  readonly convertendo: boolean;
}

/**
 * Um cartão por tipo de arquivo. Cada cartão faz uma pergunta só: o que fazer com
 * estes arquivos. As opções aparecem embaixo, e o botão converte o grupo inteiro.
 */
export default function GrupoDeArquivos({
  grupo,
  plano,
  pluginLigado,
  operacoesDoPlugin,
  apresentacaoDoPlugin,
  onChange,
  onRemoveItem,
  onMoveItem,
  onConverter,
  onFechar,
}: {
  grupo: Grupo;
  plano: "gratis" | "pro";
  pluginLigado: boolean;
  operacoesDoPlugin: readonly { id: string; saidas: string[] }[];
  apresentacaoDoPlugin: Apresentacao | null;
  onChange: (mudanca: Partial<Grupo>) => void;
  onRemoveItem: (itemId: string) => void;
  onMoveItem: (itemId: string, direcao: -1 | 1) => void;
  onConverter: () => void;
  onFechar: () => void;
}) {
  const t = useTexto();
  const formatos = useMemo(() => grupo.itens.map((item) => item.formato ?? null), [grupo.itens]);
  const ferramentas = useMemo(() => ordenar(ferramentasPara(grupo.tipo, formatos)), [grupo.tipo, formatos]);
  const ferramenta = ferramentas.find((item) => item.id === grupo.ferramenta) ?? ferramentas[0];
  const tipo = TIPOS[grupo.tipo];
  const [todos, setTodos] = useState(false);
  const mostrados = todos ? grupo.itens : grupo.itens.slice(0, ITENS_A_VISTA);
  const escondidos = grupo.itens.length - mostrados.length;
  const pastas = [...new Set(grupo.itens.flatMap((item) => (item.origem?.pasta ? [item.origem.pasta] : [])))];
  const total = grupo.itens.reduce((soma, item) => soma + item.bytes, 0);
  const lote = FERRAMENTAS_DE_LOTE.has(ferramenta.id);
  const doDisco = grupo.itens.some((item) => item.caminho);
  const precisaDoPlugin = !ferramenta.navegador || doDisco;
  const podeEscolherOnde = ferramenta.navegador && ferramenta.plugin !== null && pluginLigado && !doDisco;
  const viaPlugin = precisaDoPlugin || (podeEscolherOnde && grupo.peloPlugin);
  const aceitaSaidaJxl = !viaPlugin || operacoesDoPlugin.some(o => o.id === ferramenta.plugin && o.saidas.includes("jxl"));
  const jxlIncompativel = viaPlugin && (
    (grupo.opcoes.formato === "jxl" && !aceitaSaidaJxl) ||
    (formatos.includes("jxl") && !operacoesDoPlugin.some(o => o.id === "image.convert" && o.saidas.includes("jxl")))
  );
  const bloqueado = precisaDoPlugin && !pluginLigado;
  const ehPro = ferramenta.plano === "pro";
  // A prévia do corte: só com início e fim na tela e o arquivo aberto no navegador.
  const amostra = grupo.itens[0]?.arquivo;
  const temCorte = camposVisiveis(ferramenta.id, grupo.opcoes).some((campo) => campo.id === "fim");
  const comPrevia = temCorte && amostra && (grupo.tipo === "video" || grupo.tipo === "audio") ? amostra : null;

  return (
    <section className={`grupo grupo--${grupo.tipo}`} aria-label={t(tipo.plural)}>
      <header className="grupo__topo">
        <div>
          <p className="grupo__tipo">
            {(grupo.itens.length === 1 ? <Texto mensagem={tipo.titulo} /> : `${grupo.itens.length} ${tipo.plural}`)}
            <small> · {formatBytes(total)}</small>
          </p>
        </div>
        <button type="button" className="button button--ghost" onClick={onFechar} aria-label={t("Remover {0}", t(tipo.plural))}><Texto mensagem={"Remover todos"} /></button>
      </header>

      <ul className="grupo__itens">
        {mostrados.map((item, indice) => (
          <li key={item.id} className="grupo__item">
            <span className="grupo__nome" title={item.origem?.dentro ?? item.nome}>
              {item.origem?.dentro ?? item.nome}
            </span>
            <small>
              {formatBytes(item.bytes)}
              {(item.caminho ? <Texto mensagem={" · do disco, pelo plugin"} /> : "")}
            </small>
            {lote && grupo.itens.length > 1 && (
              <span className="grupo__ordem">
                <AtributosTraduzidos atributos={["aria-label"]}><button type="button" onClick={() => onMoveItem(item.id, -1)} disabled={indice === 0} aria-label="Mover para cima">
                  ↑
                </button></AtributosTraduzidos>
                <AtributosTraduzidos atributos={["aria-label"]}><button type="button" onClick={() => onMoveItem(item.id, 1)} disabled={indice === grupo.itens.length - 1} aria-label="Mover para baixo">
                  ↓
                </button></AtributosTraduzidos>
              </span>
            )}
            <button type="button" className="grupo__tirar" onClick={() => onRemoveItem(item.id)} aria-label={t("Tirar {0}", item.nome)}>
              ×
            </button>
          </li>
        ))}
      </ul>
      {escondidos > 0 && <button type="button" className="button button--ghost grupo__mais" onClick={() => setTodos(true)}><Texto mensagem={"Mostrar mais {0} arquivos"} partes={[String(escondidos)]} /></button>}

      <div className="grupo__ferramenta">
        <label className="field field--wide">
          <span className="field__label"><Texto mensagem={"O que fazer"} /></span>
          <select
            value={ferramenta.id}
            onChange={(evento) => onChange({ ferramenta: evento.target.value, aviso: null })}
            disabled={grupo.convertendo}
          >
            {ferramentas.map((item) => (
              <option key={item.id} value={item.id}>
                <Texto mensagem={item.titulo} />
                {(item.navegador ? "" : <Texto mensagem={" — pelo plugin"} />)}
                {(item.plano === "pro" ? <Texto mensagem={" · Pro"} /> : "")}
              </option>
            ))}
          </select>
        </label>
        <p className="grupo__resumo"><Texto mensagem={ferramenta.resumo} /></p>
      </div>

      {comPrevia && (
        <PreviaDoTrecho
          key={`${comPrevia.name}-${comPrevia.size}-${comPrevia.lastModified}`}
          arquivo={comPrevia}
          video={grupo.tipo === "video"}
          opcoes={grupo.opcoes}
          onChange={(opcoes) => onChange({ opcoes })}
          disabled={grupo.convertendo}
        />
      )}

      <CamposDeOpcoes ferramentaId={ferramenta.id} opcoes={grupo.opcoes} onChange={(opcoes) => onChange({ opcoes })} disabled={grupo.convertendo} aceitaSaidaJxl={aceitaSaidaJxl} />
      {jxlIncompativel && <p role="status"><Texto mensagem={"O plugin conectado não aceita JPEG XL nesta operação. Use o navegador ou escolha um formato compatível."} /></p>}

      {(ferramenta.id === "audio.separar-faixas" || ferramenta.id === "video.voz") && (
        <OpcoesDasFaixas key={ferramenta.id} ferramentaId={ferramenta.id} opcoes={grupo.opcoes} onChange={(opcoes) => onChange({ opcoes })}
          disabled={grupo.convertendo} viaPlugin={viaPlugin} plugin={apresentacaoDoPlugin} />
      )}

      {(ferramenta.id === "video.dublar" || ferramenta.id === "audio.dublar") && (
        <OpcoesDaDublagem opcoes={grupo.opcoes} onChange={(opcoes) => onChange({ opcoes })} disabled={grupo.convertendo} arquivo={amostra} viaPlugin={viaPlugin} soAudio={ferramenta.id === "audio.dublar"} />
      )}

      {ferramenta.id === "audio.restaurar" && (
        <OpcoesDoRestaurador opcoes={grupo.opcoes} onChange={(opcoes) => onChange({ opcoes })} disabled={grupo.convertendo} arquivo={amostra} />
      )}

      {podeEscolherOnde && (
        <label className="field field--check grupo__onde">
          <input type="checkbox" checked={grupo.peloPlugin} onChange={(evento) => onChange({ peloPlugin: evento.target.checked })} disabled={grupo.convertendo} />
          <span>{(ferramenta.id === "audio.separar-faixas" || ferramenta.id === "video.voz" || ferramenta.id.endsWith(".dublar") ? <Texto mensagem={"Converter pelo plugin (usa os modelos instalados no Windows)"} /> : <Texto mensagem={"Converter pelo plugin (usa a placa de vídeo e o FFmpeg da sua máquina; melhor para arquivos grandes)"} />)}</span>
        </label>
      )}

      {pastas.length === 1 && !lote && (
        <p className="notice"><Texto mensagem={"No fim, baixe tudo de uma vez: os arquivos vêm na pasta “{0}”, com as mesmas subpastas."} partes={[lugarNaSaida(pastas[0], "", ferramenta.id === "audio.normalizar")]} /></p>
      )}

      {lote && grupo.itens.length < 2 && ferramenta.id === "pdf.juntar" && (
        <p className="notice"><Texto mensagem={"Para juntar, solte pelo menos dois PDFs neste cartão. A ordem da lista é a ordem do arquivo final."} /></p>
      )}

      {bloqueado && (
        <p className="notice">
          “<Texto mensagem={ferramenta.titulo} /><Texto mensagem={"” roda pelo plugin, que não está ligado neste computador."} />{" "}
          <a className="converter__link" href="/plugin"><Texto mensagem={"Instale o plugin"} /></a>{" "}<Texto mensagem={"(grátis, 64 MB) e volte aqui: a página reconhece sozinha."} /></p>
      )}

      {ehPro && plano !== "pro" && !bloqueado && ferramenta.limite === "pesado" && !grupo.bloqueio && (
        <p className="notice"><Texto mensagem={"Esta ferramenta faz parte do "} /><strong><Texto mensagem={"Pro"} /></strong>.{" "}
          <a className="converter__link" href="/precos?origem=ferramenta-pro"><Texto mensagem={"Ver os planos"} /></a>
          .
        </p>
      )}

      {grupo.bloqueio && <Paywall bloqueio={grupo.bloqueio} ferramenta={ferramenta} />}

      {grupo.aviso && <p className="notice notice--warning">{grupo.aviso}</p>}

      <div className="grupo__acoes">
        <button type="button" className="button button--primary" onClick={onConverter} disabled={grupo.convertendo || bloqueado || jxlIncompativel || (lote && ferramenta.id === "pdf.juntar" && grupo.itens.length < 2)}>
          {(grupo.convertendo ? <Texto mensagem={"Preparando…"} /> : `${ferramenta.acao} ${grupo.itens.length === 1 ? "" : `${grupo.itens.length} ${lote ? "em um" : "arquivos"}`}`.trim())}
        </button>
        <span className="grupo__onde-roda">{(viaPlugin ? <Texto mensagem={"pelo plugin, na sua máquina"} /> : <Texto mensagem={"no seu navegador"} />)}</span>
      </div>
    </section>
  );
}

/** Uma pasta com centenas de músicas não vira centenas de linhas de saída. */
const ITENS_A_VISTA = 12;

/** Navegador primeiro, depois plugin; dentro de cada, a ordem do catálogo. */
function ordenar(lista: Ferramenta[]): Ferramenta[] {
  return [...lista].sort((a, b) => Number(b.navegador) - Number(a.navegador));
}

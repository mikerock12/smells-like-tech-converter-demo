"use client";

import { useEffect, useRef, useState } from "react";

import { Texto } from "@/app/IdiomaDoSite";
import OpcoesDaDublagem from "@/app/converter/OpcoesDaDublagem";
import { opcoesPadrao, type Opcoes } from "@/lib/converter/ferramentas";
import { opcoesDoPlugin } from "@/lib/plugin/trabalhos";
import { conferirLimites } from "@/lib/converter/limites";
import type { PluginClient } from "@/lib/plugin/cliente";
import { Acompanhamento, type Andamento } from "@/lib/segundo-plano";
import { ferramenta as ferramentaPorId } from "@/packages/converter-core/catalogo.mjs";

import type { BloqueioDoEstudio } from "@/packages/converter-core/estudio-plano.mjs";

type Rodando = { arquivo: File; andamento: Andamento };

/**
 * A dublagem de um clipe enquanto o projeto continua aberto: vive na página do Estúdio, e não no cartão,
 * para seguir ao fechar o clipe ou trocar de aba do editor. Serve também ao Estúdio Musical, com áudio.
 */
export function useDublagemDeClipe(plano: "gratis" | "pro", aoTerminar: (original: File, dublado: File) => void, aoFalhar: (mensagem: string) => void, aoTravar: (b: BloqueioDoEstudio) => void) {
  const [rodando, setRodando] = useState<Rodando | null>(null);
  const cancelado = useRef(false);
  const retornos = useRef({ aoTerminar, aoFalhar, aoTravar });
  useEffect(() => { retornos.current = { aoTerminar, aoFalhar, aoTravar }; });
  useEffect(() => { cancelado.current = false; return () => { cancelado.current = true; }; }, []);

  const dublar = async (arquivo: File, opcoes: Opcoes, plugin?: PluginClient) => {
    if (rodando) return;
    const soAudio = arquivo.type.startsWith("audio/");
    const ferramenta = ferramentaPorId(soAudio ? "audio.dublar" : "video.dublar")!;
    const pedido: Opcoes = { ...opcoesPadrao(ferramenta.id, null), ...opcoes, formato: soAudio ? "wav" : /\.webm$/i.test(arquivo.name) ? "webm" : /\.mkv$/i.test(arquivo.name) ? "mkv" : "mp4" };
    const trava = await conferirLimites(plano, ferramenta, [{ nome: arquivo.name, bytes: arquivo.size, arquivo } as Parameters<typeof conferirLimites>[2][number]]);
    if (trava) { retornos.current.aoTravar(trava as BloqueioDoEstudio); return; }
    cancelado.current = false;
    const acompanhamento = new Acompanhamento(`Dublando ${arquivo.name}`, { onCancel: () => { cancelado.current = true; } });
    setRodando({ arquivo, andamento: acompanhamento.andamento });
    let fim: string | undefined;
    try {
      if (plugin) {
        retornos.current.aoTerminar(arquivo, await peloPlugin(plugin, arquivo, opcoesDoPlugin(ferramenta, pedido), () => cancelado.current,
          (etapa, fracao) => setRodando({ arquivo, andamento: acompanhamento.atualizar(etapa, fracao) })));
        fim = "Clipe dublado.";
        return;
      }
      const { dublar: executar } = await import("@/lib/converter/pagina/dublagem");
      const { saidas: [saida] } = await executar({
        jobId: `clipe-${crypto.randomUUID()}`, ferramenta: ferramenta.id,
        entradas: [{ nome: arquivo.name, formato: null, arquivo }],
        opcoes: pedido,
        progresso: (etapa, fracao, segundos) => setRodando({ arquivo, andamento: acompanhamento.atualizar(etapa, fracao, segundos) }),
        cancelado: () => cancelado.current,
      } as Parameters<typeof executar>[0]);
      retornos.current.aoTerminar(arquivo, new File([saida.bytes], saida.nome, { type: saida.mime }));
      fim = "Clipe dublado.";
    } catch (erro) {
      fim = cancelado.current ? "Dublagem cancelada." : "A dublagem parou.";
      if (!cancelado.current) retornos.current.aoFalhar(erro instanceof Error ? erro.message : fim);
    } finally { acompanhamento.terminar(fim); setRodando(null); }
  };
  return { rodando, dublar, cancelar: () => { cancelado.current = true; } };
}

/** O plugin do Windows dubla com os modelos dele e devolve o arquivo. */
async function peloPlugin(cliente: PluginClient, arquivo: File, opcoes: Record<string, unknown>, cancelado: () => boolean, andou: (etapa: string, fracao: number) => void): Promise<File> {
  andou("Enviando ao plugin", 0);
  const trabalho = await cliente.converterArquivo(arquivo, opcoes, `${arquivo.name.replace(/\.[^.]+$/, "")}-dublado`);
  const vigia = setInterval(() => { if (cancelado()) void cliente.cancelar(trabalho.id); }, 500);
  try {
    const final = await new Promise<typeof trabalho>((resolver, rejeitar) => {
      cliente.acompanhar(trabalho.id, (t) => {
        andou(t.mensagem ?? "Dublando no plugin", t.progresso ?? 0);
        if (!t.encerrado) return;
        if (t.erro || !t.arquivos.length) rejeitar(new Error(t.erro ?? "A dublagem parou."));
        else resolver(t);
      });
    });
    const pronto = final.arquivos[0];
    const resposta = await fetch(cliente.enderecoDoArquivo(final.id, pronto.indice, final.chaveDoArquivo), { headers: { "X-Smells-Like-Tech": "1" } });
    if (!resposta.ok) throw new Error("Não deu para receber a dublagem do plugin.");
    return new File([await resposta.blob()], pronto.nome, { type: arquivo.type });
  } finally { clearInterval(vigia); }
}

/** Botão e ajustes dentro do cartão do clipe. */
export function DublarClipe({ arquivo, ocupado, dublar }: { arquivo: File | undefined; ocupado: boolean; dublar: (arquivo: File, opcoes: Opcoes) => void }) {
  const [aberto, setAberto] = useState(false);
  const [opcoes, setOpcoes] = useState<Opcoes>({});
  if (!arquivo) return null;
  return (
    <>
      <button type="button" className="button" aria-expanded={aberto} onClick={() => setAberto(!aberto)}><Texto mensagem="Dublar este clipe para outro idioma" /></button>
      {aberto && (
        <>
          <OpcoesDaDublagem opcoes={opcoes} onChange={(nova) => setOpcoes((o) => ({ ...o, ...nova }))} disabled={ocupado} arquivo={arquivo} viaPlugin={false} />
          <button type="button" className="button button--primary" disabled={ocupado} onClick={() => { setAberto(false); dublar(arquivo, opcoes); }}><Texto mensagem="Dublar" /></button>
          <small><Texto mensagem="O clipe é trocado quando a dublagem ficar pronta. Desfazer volta ao áudio original." /></small>
        </>
      )}
    </>
  );
}

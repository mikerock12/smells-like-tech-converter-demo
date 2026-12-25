"use client";

import { useEffect, useRef, useState } from "react";

import { Andamento, Texto, useTexto } from "@/app/IdiomaDoSite";
import OpcoesDaDublagem from "@/app/converter/OpcoesDaDublagem";
import { useDublagemDeClipe } from "@/app/estudio/DublagemDoClipe";
import type { Opcoes } from "@/lib/converter/ferramentas";
import { reamostrar } from "@/lib/musica/separacao";
import { salvarMidia } from "@/lib/musica/armazenamento";
import { usePlugin } from "@/lib/plugin/usePlugin";
import { novaFaixa, type ProjetoMusical } from "@/packages/converter-core/musica.mjs";
import { codificarWav, lerWav } from "@/packages/converter-core/musica-master.mjs";
import { novoId, type Mudar } from "./CriacaoMusical";

type Pedido = { projeto: string; faixa: string; clipe: string; midia: string };

/**
 * Dublagem de um clipe do projeto. Mora na página, e não na aba: trocar de painel não a interrompe.
 * O resultado entra numa faixa nova, no mesmo lugar, e o clipe original fica mudo como referência.
 */
export function useDublagemMusical({ projeto, canaisDe, mudar, carregarMidia, plano }: {
  projeto: ProjetoMusical | null;
  canaisDe: (midia: string) => Float32Array[] | undefined;
  mudar: Mudar;
  carregarMidia: (projetoId: string, midiaId: string, canais?: Float32Array[]) => Promise<void>;
  plano: "gratis" | "pro";
}) {
  const [mensagem, setMensagem] = useState<string | null>(null);
  const pedido = useRef<Pedido | null>(null);
  const aberto = useRef(projeto);
  useEffect(() => { aberto.current = projeto; });

  const receber = async (dublado: File) => {
    const p = pedido.current!;
    const atual = aberto.current;
    if (atual?.id !== p.projeto || !atual.faixas.some((f) => f.clipes.some((c) => c.id === p.clipe))) {
      // O projeto foi fechado ou o clipe saiu dele: o resultado não se perde.
      const link = Object.assign(document.createElement("a"), { href: URL.createObjectURL(dublado), download: dublado.name });
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
      setMensagem("O clipe não está mais no projeto. O áudio dublado foi baixado.");
      return;
    }
    const wav = lerWav(new Uint8Array(await dublado.arrayBuffer()));
    const canais = wav.taxa === atual.taxa ? wav.canais : await reamostrar(wav.canais, wav.taxa, atual.taxa);
    if (canais.length === 1) canais.push(canais[0].slice());
    const midia = novoId("dublada");
    await salvarMidia(p.projeto, midia, canais, atual.taxa);
    await carregarMidia(p.projeto, midia, canais);
    mudar((q) => {
      const i = q.faixas.findIndex((f) => f.clipes.some((c) => c.id === p.clipe));
      const faixa = q.faixas[i];
      const clipe = faixa?.clipes.find((c) => c.id === p.clipe);
      if (!clipe) return q;
      return {
        ...q,
        midias: [...q.midias, { id: midia, nome: dublado.name, formato: "wav", taxa: q.taxa, canais: 2, quadros: canais[0].length, bits: 32, origem: p.midia }],
        faixas: [
          ...q.faixas.slice(0, i),
          { ...faixa, clipes: faixa.clipes.map((c) => (c.id === p.clipe ? { ...c, mudo: true } : c)) },
          { ...novaFaixa(novoId("faixa"), `dublada_${faixa.nome}`, i + 1), clipes: [{ ...clipe, id: novoId("clipe"), midia, nome: "Dublagem", duracao: Math.min(clipe.duracao, canais[0].length) }] },
          ...q.faixas.slice(i + 1),
        ],
      };
    });
    setMensagem("Dublagem pronta numa faixa nova. O clipe original ficou mudo como referência.");
  };
  const { rodando, dublar, cancelar } = useDublagemDeClipe(plano, (_, dublado) => { void receber(dublado).catch((e) => setMensagem(e instanceof Error ? e.message : String(e))); }, setMensagem, (b) => setMensagem(b.mensagem));

  const comecar = (faixa: string, clipe: string, midia: string, nome: string, opcoes: Opcoes, cliente?: Parameters<typeof dublar>[2]) => {
    const canais = projeto && canaisDe(midia);
    if (!projeto || !canais) { setMensagem("O áudio deste clipe ainda não carregou."); return; }
    setMensagem(null);
    pedido.current = { projeto: projeto.id, faixa, clipe, midia };
    const wav = codificarWav(canais, projeto.taxa, 24);
    void dublar(new File([wav.buffer as ArrayBuffer], `${nome.replace(/\.[^.]+$/, "") || "clipe"}.wav`, { type: "audio/wav" }), opcoes, cliente);
  };
  return { rodando, mensagem, comecar, cancelar };
}

export function PainelDeDublagem({ projeto, dublagem }: { projeto: ProjetoMusical; dublagem: ReturnType<typeof useDublagemMusical> }) {
  const t = useTexto();
  const clipes = projeto.faixas.flatMap((f) => f.clipes.filter((c) => !c.mudo).map((c) => ({ faixa: f, clipe: c })));
  const [escolhido, setEscolhido] = useState("");
  const [opcoes, setOpcoes] = useState<Opcoes>({});
  const [peloPlugin, setPeloPlugin] = useState(false);
  const plugin = usePlugin();
  const temPlugin = plugin.apresentacao?.operacoes.some((o) => o.id === "video.dub" && o.disponivel) ?? false;
  const usa = temPlugin && peloPlugin;
  const alvo = clipes.find((x) => x.clipe.id === escolhido) ?? clipes[0];
  const { rodando } = dublagem;
  return (
    <div className="musica__colunas">
      <section>
        <h3><Texto mensagem="Dublar para outro idioma (experimental)" /></h3>
        <p className="estudio__dica"><Texto mensagem="Feita para podcasts, entrevistas e narrações: traduz as falas e cria as vozes, com a trilha original. A dublagem entra numa faixa nova e o clipe original fica mudo." /></p>
        {!alvo && <p className="notice"><Texto mensagem="Importe ou grave um áudio para dublar." /></p>}
        {clipes.length > 0 && (
          <label className="musica__campo"><Texto mensagem="Clipe" />
            <select value={alvo?.clipe.id} disabled={!!rodando} onChange={(e) => setEscolhido(e.target.value)}>
              {clipes.map(({ faixa, clipe }) => <option key={clipe.id} value={clipe.id}>{`${faixa.nome} · ${clipe.nome ?? t("Clipe")}`}</option>)}
            </select>
          </label>
        )}
        {temPlugin && <label className="estudio__chave"><input type="checkbox" checked={peloPlugin} disabled={!!rodando} onChange={(e) => setPeloPlugin(e.target.checked)} /><Texto mensagem="Converter pelo plugin (usa os modelos instalados no Windows)" /></label>}
        {rodando ? (
          <div role="status">
            <p><Andamento mensagem={rodando.andamento.etapa} /> · <Andamento mensagem={rodando.andamento.texto} /></p>
            <progress max={1} value={rodando.andamento.fracao} />
            <button type="button" className="button button--ghost" onClick={dublagem.cancelar}><Texto mensagem="Cancelar a dublagem" /></button>
          </div>
        ) : alvo && <button type="button" className="button button--primary" onClick={() => dublagem.comecar(alvo.faixa.id, alvo.clipe.id, alvo.clipe.midia, alvo.clipe.nome ?? alvo.faixa.nome, opcoes, usa ? plugin.cliente : undefined)}><Texto mensagem="Dublar" /></button>}
        {dublagem.mensagem && <p role="status">{t(dublagem.mensagem)}</p>}
      </section>
      <section>
        <OpcoesDaDublagem opcoes={opcoes} onChange={(nova) => setOpcoes((o) => ({ ...o, ...nova }))} disabled={!!rodando} viaPlugin={usa} soAudio />
      </section>
    </div>
  );
}

"use client";

import { Texto } from "@/app/IdiomaDoSite";
import { PluginClient } from "@/lib/plugin/cliente";
import { AVISO_DE_MEMORIA } from "./avisos";
import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from "react";

import {
  MODELOS_DO_PACOTE, MODOS_DA_VOZ_NO_VIDEO, combinacoesProntas, configuracaoDoPacote, grupoDoVideo, modeloDoPacote,
  lerTratamentoDoPacote, nomeDoGrupo, problemasDoPacote, rotuloDaFaixaDoPacote, type GrupoDoPacote, type IdDoModeloDoPacote, type PedidoDoPacote, type TratamentoDoPacote,
} from "@/packages/converter-core/musica-pacote.mjs";
import { FORMATOS_DE_EXPORTACAO, PRESETS_DE_MASTER } from "@/packages/converter-core/musica-master.mjs";
import { AVISO_DA_SEPARACAO } from "@/packages/converter-core/musica-separacao.mjs";
import type { ProjetoMusical } from "@/packages/converter-core/musica.mjs";
import type { Opcoes } from "@/lib/converter/ferramentas";
import type { Apresentacao } from "@/lib/plugin/protocolo";
import especialistasRock from "@/packages/converter-core/musica-catalogo/roformer-especialistas-local.json";
import { apagarModelo, definirPlacaDeVideo, garantirModelo, modeloBaixado, temPlacaDeVideo, usarPlacaDeVideo, useRockLocalDisponivel } from "@/lib/musica/separacao";

const ROTULO_DUETO = `Duas vozes (Dry Paint) · ${Math.round(especialistasRock.dueto.bytes / 1e6)} MB`;
const ROTULO_GUITARRA = `Guitarra base e solo (Dry Paint) · ${Math.round(especialistasRock.guitarra.bytes / 1e6)} MB`;

// O editor de efeitos é o do estúdio musical; só carrega quando esta ferramenta aparece.
const EfeitosMusicais = lazy(() => import("@/app/estudio/musica/MixerMusical").then((m) => ({ default: m.EfeitosMusicais })));

const cliente = new PluginClient();

type Rascunho = Omit<PedidoDoPacote, "versao"> & { manter?: "voz" | "resto" };

function padrao(video: boolean): Rascunho {
  return video
    ? { modelo: "spleeter", grupos: [grupoDoVideo("spleeter", "resto")], configuracao: configuracaoDoPacote("spleeter"), formato: "mp4", master: "sem-alvo", manter: "resto" }
    : { modelo: "spleeter", grupos: combinacoesProntas("spleeter")[0].grupos, configuracao: configuracaoDoPacote("spleeter"), formato: "wav-24", master: "sem-alvo" };
}

function ler(texto: unknown, video: boolean): Rascunho {
  try {
    const r = JSON.parse(String(texto || "")) as Rascunho;
    if (modeloDoPacote(r.modelo) && Array.isArray(r.grupos) && r.configuracao?.faixas) return r;
  } catch { /* opções vazias: começa do padrão */ }
  return padrao(video);
}

/**
 * O que gerar e como soar, antes de separar: o modelo, os arquivos (cada um junta as faixas
 * que a pessoa marcar) e os ajustes de cada faixa — volume, pan, equalização e os mesmos
 * efeitos do estúdio musical. No vídeo, o que fica no áudio e os efeitos dele.
 */
export default function OpcoesDasFaixas({ ferramentaId, opcoes, onChange, disabled, viaPlugin, plugin }: {
  ferramentaId: string;
  opcoes: Opcoes;
  onChange: (opcoes: Opcoes) => void;
  disabled: boolean;
  viaPlugin: boolean;
  plugin: Apresentacao | null;
}) {
  const video = ferramentaId === "video.voz";
  const rascunho = useMemo(() => ler(opcoes.pacote, video), [opcoes.pacote, video]);
  const modelo = modeloDoPacote(rascunho.modelo)!;
  const [alvo, setAlvo] = useState(video ? "master" : "vozes");
  const rockLocal = useRockLocalDisponivel();
  const [instalados, setInstalados] = useState({ rock: false, dueto: false, guitarra: false, duetoExcluivel: false, guitarraExcluivel: false });
  const [operando, setOperando] = useState(false);
  const [progresso, setProgresso] = useState<number | null>(null);
  const [mensagemModelo, setMensagemModelo] = useState("");
  const controle = useRef<AbortController | null>(null);
  const pluginRock = plugin?.perfisDaSeparacaoMusical?.includes("rock-precision-v1") === true;
  const gerenciaPlugin = viaPlugin && pluginRock && plugin?.recursosDaSeparacaoMusical?.includes("gerencia-rock-precision") === true;
  const rockDisponivel = viaPlugin ? pluginRock : rockLocal;
  const guitarraDisponivel = viaPlugin && !gerenciaPlugin ? plugin?.recursosDaSeparacaoMusical?.includes("drypaint-guitarra") === true : instalados.guitarra;
  const conferirModelos = useCallback(async () => {
    if (gerenciaPlugin) {
      const estado = await cliente.modelosMusicais();
      return { rock: estado.rock === true, dueto: estado.dueto === true, guitarra: estado.guitarra === true, duetoExcluivel: estado.duetoExcluivel === true, guitarraExcluivel: estado.guitarraExcluivel === true };
    }
    if (viaPlugin || !rockLocal) return { rock: false, dueto: false, guitarra: false, duetoExcluivel: false, guitarraExcluivel: false };
    const [rock, dueto, guitarra] = await Promise.all([modeloBaixado("rock-precision-v1"), modeloBaixado("dueto"), modeloBaixado("guitarra")]);
    return { rock, dueto, guitarra, duetoExcluivel: dueto, guitarraExcluivel: guitarra };
  }, [gerenciaPlugin, viaPlugin, rockLocal]);
  useEffect(() => {
    let ativo = true;
    void conferirModelos().then((estado) => { if (ativo) setInstalados(estado); }).catch(() => undefined);
    return () => { ativo = false; controle.current?.abort(); };
  }, [conferirModelos]);
  async function alterarModelo(excluir: boolean, id: "rock-precision-v1" | "dueto" | "guitarra" = "rock-precision-v1") {
    if (excluir && !confirm("Excluir o modelo baixado? As faixas já criadas ficam no projeto.")) return;
    const operacao = new AbortController();
    controle.current = operacao;
    setOperando(true);
    setProgresso(excluir || gerenciaPlugin ? null : 0);
    setMensagemModelo(excluir ? "Excluindo modelo" : "Baixando modelo");
    try {
      if (gerenciaPlugin) await cliente.modelosMusicais(id, excluir ? "excluir" : "baixar", operacao.signal);
      else if (excluir) await apagarModelo(id);
      else await garantirModelo(setProgresso, operacao.signal, id);
      setInstalados(await conferirModelos());
      setMensagemModelo(excluir ? "Modelo excluído." : "Modelo baixado e verificado.");
    } catch (erro) {
      setMensagemModelo(operacao.signal.aborted ? "Operação cancelada." : erro instanceof Error ? erro.message : String(erro));
    } finally {
      controle.current = null;
      setProgresso(null);
      setOperando(false);
    }
  }
  const problemas = video ? [] : problemasDoPacote(modelo.id, rascunho.grupos);

  const gravar = (novo: Rascunho) => onChange({ ...opcoes, pacote: JSON.stringify(novo) });
  // Grava o padrão uma vez, para o pedido sair completo mesmo sem mexer em nada.
  useEffect(() => { if (!opcoes.pacote) gravar(rascunho); });

  const trocarModelo = (id: IdDoModeloDoPacote) => {
    const configuracao = configuracaoDoPacote(id);
    // Os ajustes das faixas que existem nos dois modelos continuam.
    configuracao.faixas = configuracao.faixas.map((f) => rascunho.configuracao.faixas.find((x) => x.id === f.id) ?? f);
    configuracao.master = rascunho.configuracao.master;
    const grupos = video ? [grupoDoVideo(id, rascunho.manter ?? "resto")] : modeloDoPacote(id)?.modo === "rock-precision-v1" || modelo.modo === "rock-precision-v1"
      ? combinacoesProntas(id)[0].grupos : rascunho.grupos
      .map((g) => ({ ...g, faixas: g.faixas.filter((f) => configuracao.faixas.some((x) => x.id === f)) }))
      .filter((g) => g.faixas.length > 0);
    gravar({ ...rascunho, modelo: id, configuracao, grupos: grupos.length ? grupos : combinacoesProntas(id)[0].grupos });
  };
  const mudarGrupos = (grupos: GrupoDoPacote[]) => gravar({ ...rascunho, grupos });
  const mudarProjeto = (f: (p: ProjetoMusical) => ProjetoMusical) => gravar({ ...rascunho, configuracao: f(rascunho.configuracao) });
  const alternar = (i: number, faixa: string) => {
    const grupo = rascunho.grupos[i];
    const faixas = grupo.faixas.includes(faixa) ? grupo.faixas.filter((f) => f !== faixa) : [...grupo.faixas, faixa];
    // O nome acompanha as faixas enquanto a pessoa não escreveu um nome próprio.
    const automatico = grupo.nome === nomeDoGrupo(grupo.faixas, modelo);
    mudarGrupos(rascunho.grupos.map((g, k) => (k === i ? { nome: automatico ? nomeDoGrupo(faixas, modelo) : g.nome, faixas } : g)));
  };

  return (
    <div className="faixas-do-pacote">
      <p className="notice"><Texto mensagem={"Recurso experimental: a separação por IA nunca é perfeita e pode levar vários minutos (o RoFormer, bem mais). Nada é enviado: o modelo é baixado uma vez e tudo roda neste aparelho."} /></p>

      <fieldset className="field field--wide" disabled={disabled}>
        <legend className="field__label"><Texto mensagem={"Modelo de separação"} /></legend>
        {MODELOS_DO_PACOTE.filter((m) => m.modo !== "rock-precision-v1" || rockDisponivel && (!video || m.id === "rock-precision-v1")).map((m) => (
          <label key={m.id} className="field field--check">
            <input type="radio" name={`modelo-${ferramentaId}`} checked={modelo.id === m.id}
              disabled={m.modo === "rock-precision-v1" && (!rockDisponivel || m.faixas.includes("guitarra_base") && !guitarraDisponivel)} onChange={() => trocarModelo(m.id)} />
            <span><strong><Texto mensagem={m.rotulo} /></strong> — <Texto mensagem={m.resumo} /></span>
          </label>
        ))}
      </fieldset>
      {!viaPlugin && !video && modelo.modo === "rock-precision-v1" && (
        <p className="notice notice--warning" role="note"><Texto mensagem={AVISO_DE_MEMORIA} /></p>
      )}
      {modelo.modo === "rock-precision-v1" && (gerenciaPlugin || !viaPlugin && rockLocal) && (
        <div className="field field--wide">
          <button type="button" className="button button--ghost" disabled={disabled || operando} onClick={() => void alterarModelo(instalados.rock)}>
            <Texto mensagem={instalados.rock ? "Excluir modelo baixado" : "Baixar e instalar Rock Precision"} />
          </button>
          {!video && (!instalados.dueto || instalados.duetoExcluivel) && <button type="button" className="button button--ghost" disabled={disabled || operando} onClick={() => void alterarModelo(instalados.dueto, "dueto")}>
            <Texto mensagem={instalados.dueto ? "Excluir {0}" : "Baixar {0}"} partes={[ROTULO_DUETO]} /></button>}
          {!video && (!instalados.guitarra || instalados.guitarraExcluivel) && <button type="button" className="button button--ghost" disabled={disabled || operando} onClick={() => void alterarModelo(instalados.guitarra, "guitarra")}>
            <Texto mensagem={instalados.guitarra ? "Excluir {0}" : "Baixar {0}"} partes={[ROTULO_GUITARRA]} /></button>}
          {operando && <button type="button" className="button button--ghost" onClick={() => controle.current?.abort()}><Texto mensagem="Cancelar" /></button>}
          {progresso !== null && <progress aria-label={mensagemModelo} value={progresso} max={1} />}
          {mensagemModelo && <small role="status"><Texto mensagem={mensagemModelo} /></small>}
          {!video && !guitarraDisponivel && <small><Texto mensagem="Baixe o modelo de guitarra base e solo para ativar esta divisão." /></small>}
          {!video && <small><Texto mensagem="Modelos Dry Paint por Dry Paint Dealer Undr, distribuídos com crédito ao autor." /> <a href="/modelos/drypaint-creditos.txt" target="_blank" rel="noopener"><Texto mensagem="Créditos e origem" /></a></small>}
        </div>
      )}

      <Tratamento modelo={modelo.id} tratamento={lerTratamentoDoPacote(rascunho.tratamento)} disabled={disabled}
        mudar={(t) => gravar({ ...rascunho, tratamento: t })} />

      {video ? (
        <fieldset className="field field--wide" disabled={disabled}>
          <legend className="field__label"><Texto mensagem={"O que fica no áudio do vídeo"} /></legend>
          {MODOS_DA_VOZ_NO_VIDEO.map((m) => (
            <label key={m.id} className="field field--check">
              <input type="radio" name={`manter-${ferramentaId}`} checked={(rascunho.manter ?? "resto") === m.id}
                onChange={() => gravar({ ...rascunho, manter: m.id, grupos: [grupoDoVideo(modelo.id, m.id)] })} />
              <span><Texto mensagem={m.rotulo} /></span>
            </label>
          ))}
        </fieldset>
      ) : (
        <div className="field field--wide">
          <label className="field">
            <span className="field__label"><Texto mensagem={"Começar de uma combinação pronta"} /></span>
            <select value="" disabled={disabled} onChange={(e) => { const c = combinacoesProntas(modelo.id).find((x) => x.id === e.target.value); if (c) mudarGrupos(c.grupos); }}>
              <option value=""><Texto mensagem={"Escolha…"} /></option>
              {combinacoesProntas(modelo.id).map((c) => <option key={c.id} value={c.id}><Texto mensagem={c.rotulo} /></option>)}
            </select>
          </label>
          <p className="field__label"><Texto mensagem={"Arquivos dentro do .zip ("} />{rascunho.grupos.length})</p>
          <ol className="faixas-do-pacote__arquivos">
            {rascunho.grupos.map((grupo, i) => (
              <li key={i} className="faixas-do-pacote__arquivo">
                <input type="text" aria-label={`Nome do arquivo ${i + 1}`} value={grupo.nome} disabled={disabled} maxLength={60}
                  onChange={(e) => mudarGrupos(rascunho.grupos.map((g, k) => (k === i ? { ...g, nome: e.target.value } : g)))} />
                <span className="faixas-do-pacote__marcas">
                  {modelo.faixas.map((f) => (
                    <label key={f} className="field--check">
                      <input type="checkbox" checked={grupo.faixas.includes(f)} disabled={disabled} onChange={() => alternar(i, f)} /> {rotuloDaFaixaDoPacote(f)}
                    </label>
                  ))}
                </span>
                <button type="button" className="button button--ghost" disabled={disabled || rascunho.grupos.length === 1} aria-label={`Tirar o arquivo ${grupo.nome}`}
                  onClick={() => mudarGrupos(rascunho.grupos.filter((_, k) => k !== i))}><Texto mensagem={"Tirar"} /></button>
              </li>
            ))}
          </ol>
          <button type="button" className="button" disabled={disabled || rascunho.grupos.length >= 12}
            onClick={() => mudarGrupos([...rascunho.grupos, { nome: `Arquivo ${rascunho.grupos.length + 1}`, faixas: [] }])}><Texto mensagem={"+ Arquivo"} /></button>
          {problemas.length > 0 && <ul className="notice notice--warning">{problemas.map((p) => <li key={p}>{p}</li>)}</ul>}
          <label className="field">
            <span className="field__label"><Texto mensagem={"Formato dos arquivos"} /></span>
            <select value={rascunho.formato} disabled={disabled} onChange={(e) => gravar({ ...rascunho, formato: e.target.value })}>
              {FORMATOS_DE_EXPORTACAO.filter((f) => ["wav-24", "wav-16", "mp3", "flac"].includes(f.id)).map((f) => <option key={f.id} value={f.id}><Texto mensagem={f.rotulo} /></option>)}
            </select>
          </label>
        </div>
      )}

      <label className="field">
        <span className="field__label"><Texto mensagem={"Volume final"} /></span>
        <select value={rascunho.master} disabled={disabled} onChange={(e) => gravar({ ...rascunho, master: e.target.value })}>
          {PRESETS_DE_MASTER.map((p) => <option key={p.id} value={p.id}><Texto mensagem={p.rotulo} /></option>)}
        </select>
      </label>

      <details className="field field--wide faixas-do-pacote__efeitos" open={false}>
        <summary>{(video ? <Texto mensagem={"Efeitos, equalização e plugins no áudio que fica"} /> : <Texto mensagem={"Efeitos, equalização e plugins de cada faixa"} />)}</summary>
        <p className="estudio__dica">{(video ? <Texto mensagem={"Escolha “Master” para aplicar no áudio inteiro que fica no vídeo, ou uma faixa para mexer só nela."} /> : <Texto mensagem={"Cada faixa leva os próprios efeitos para todos os arquivos em que entra. O Master vale para todos os arquivos."} />)}</p>
        {!disabled && (
          <Suspense fallback={<p className="estudio__dica"><Texto mensagem={"Carregando os efeitos…"} /></p>}>
            <EfeitosMusicais projeto={rascunho.configuracao} alvo={alvo} escolher={setAlvo} mudar={mudarProjeto} />
          </Suspense>
        )}
      </details>

      <p className="estudio__dica">{(modelo.id !== "spleeter" ? <Texto mensagem={"Pode haver vazamento entre as faixas. Comece por um trecho curto."} /> : AVISO_DA_SEPARACAO)}</p>
      <p className="estudio__dica"><Texto mensagem={"Separar músicas de outras pessoas não muda os direitos autorais delas: use em gravações suas ou que você tem direito de usar."} /></p>
    </div>
  );
}

/**
 * A mesma qualidade das faixas do estúdio musical, antes de misturar: refinar os agudos,
 * reduzir o ruído, restaurar por instrumento e acelerar.
 */
function Tratamento({ modelo, tratamento, disabled, mudar }: { modelo: IdDoModeloDoPacote; tratamento: TratamentoDoPacote; disabled: boolean; mudar: (t: TratamentoDoPacote) => void }) {
  const t = tratamento;
  const gpu = typeof window !== "undefined" && temPlacaDeVideo();
  return (
    <fieldset className="field field--wide" disabled={disabled}>
      <legend className="field__label"><Texto mensagem={"Qualidade das faixas (como no estúdio musical)"} /></legend>
      <label className="field field--check">
        <input type="checkbox" checked={t.refinarAgudos} onChange={(e) => mudar({ ...t, refinarAgudos: e.target.checked })} />
        <span><strong><Texto mensagem={"Refinar agudos (experimental)"} /></strong> — {(modelo !== "spleeter" ? <Texto mensagem={"refaz os agudos de cada faixa pela energia de todas: menos pratos e chiado vazando na voz."} /> : <Texto mensagem={"divide a oitava de cima pela energia da mistura."} />)}</span>
      </label>
      <label className="field field--check">
        <input type="checkbox" checked={t.reduzirRuido} onChange={(e) => mudar({ ...t, reduzirRuido: e.target.checked })} />
        <span><strong><Texto mensagem={"Reduzir ruído"} /></strong><Texto mensagem={" em cada faixa separada (chiado e ruído constante que a separação deixa)."} /></span>
      </label>
      <label className="field">
        <span className="field__label"><Texto mensagem={"Restauração por instrumento ("} />{t.restauracao}%)</span>
        <input type="range" min={0} max={100} value={t.restauracao} onChange={(e) => mudar({ ...t, restauracao: Number(e.target.value) })} />
      </label>
      {modelo === "spleeter" && gpu && (
        <label className="field field--check">
          <input type="checkbox" checked={t.aceleracao} onChange={(e) => { definirPlacaDeVideo(e.target.checked); mudar({ ...t, aceleracao: e.target.checked }); }} />
          <span><strong><Texto mensagem={"Aceleração de hardware"} /></strong><Texto mensagem={" — separar na placa de vídeo (WebGPU). Mesmo resultado; baixa 26 MB na primeira vez e volta ao processador se o navegador recusar."} /></span>
        </label>
      )}
      {modelo !== "spleeter" && <p className="estudio__dica"><Texto mensagem={"O RoFormer processa as faixas na CPU."} /></p>}
    </fieldset>
  );
}

/** Opção experimental: separar na placa de vídeo (WebGPU), com volta automática ao processador. */
export function PlacaDeVideo({ disabled }: { disabled: boolean }) {
  // Só aparece depois de a pessoa escolher um arquivo, no navegador: sem renderização no servidor.
  const [ligada, setLigada] = useState(() => typeof window !== "undefined" && usarPlacaDeVideo());
  if (!temPlacaDeVideo()) return null;
  return (
    <label className="field field--check">
      <input type="checkbox" checked={ligada} disabled={disabled} onChange={(e) => { definirPlacaDeVideo(e.target.checked); setLigada(e.target.checked); }} />
      <span><Texto mensagem={"Separar na placa de vídeo (WebGPU, experimental). Mesmo resultado; baixa 26 MB na primeira vez. Em placas integradas antigas pode ficar mais lento; se o navegador recusar, separa no processador."} /></span>
    </label>
  );
}

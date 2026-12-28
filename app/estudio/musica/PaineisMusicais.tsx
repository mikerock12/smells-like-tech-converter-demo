"use client";

import { Andamento, Texto, AtributosTraduzidos } from "@/app/IdiomaDoSite";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { offerPlayerFile } from "@/lib/player/handoff";

import { PASSOS_DA_MUSICA, nomeDaFaixaSeparada, novaFaixa, type ProjetoMusical } from "@/packages/converter-core/musica.mjs";
import type { FonteDeAudio } from "@/packages/converter-core/musica-mixer.mjs";
import { FORMATOS_DE_EXPORTACAO, PRESETS_DE_MASTER } from "@/packages/converter-core/musica-master.mjs";
import { AVISO_DA_SEPARACAO, MODELO_DE_SEPARACAO, MODOS_DE_SEPARACAO, reduzirRuido } from "@/packages/converter-core/musica-separacao.mjs";
import { MODELOS_DE_SEPARACAO, MODO_ROFORMER_EXPERIMENTAL, ROFORMER_COMPACTO } from "@/packages/converter-core/musica-modelos.mjs";
import { folhasRoFormer, modeloRoFormer, PERFIL_ROCK_PRECISION, ROFORMER_ROCK_PRECISION } from "@/packages/converter-core/roformer-manifesto.mjs";
import especialistasRock from "@/packages/converter-core/musica-catalogo/roformer-especialistas-local.json";
import { perfilDeRestauracaoDaFaixa } from "@/packages/converter-core/nativo.mjs";
import { apagarMidia, salvarMidia } from "@/lib/musica/armazenamento";
import { codificarWav, lerWav } from "@/packages/converter-core/musica-master.mjs";
import { usePlugin } from "@/lib/plugin/usePlugin";
import type { PedidoDeSeparacaoMusical, Trabalho } from "@/lib/plugin/protocolo";
import { exportarMusica, formatosDisponiveis, type Exportado } from "@/lib/musica/exportar";
import { MotorDaMusica, type ResultadoDaEntrada } from "@/lib/musica/motor";
import { consumirCota } from "@/lib/plano/contadores";
import { usePlano } from "@/lib/plano/usePlano";
import { limite } from "@/packages/converter-core/precos.mjs";
import { useAndamento } from "@/lib/segundo-plano";
import { ETAPAS_DO_RESTAURADOR, VERSAO_DO_RESTAURADOR, resumoDoDiagnostico, textoDoAviso } from "@/packages/converter-core/restaurador.mjs";
import { ganhoDeNivelamento, restaurarAudio } from "@/lib/musica/restaurador";
import { PlacaDeVideo } from "@/app/converter/OpcoesDasFaixas";
import { SeparadorNoNavegador, apagarModelo, garantirModelo, modeloBaixado, restaurarFaixa, useRockLocalDisponivel, type FaixaSeparada, type PerfilDeMascara } from "@/lib/musica/separacao";
import { novoId, type Mudar } from "./CriacaoMusical";
import { AjusteMusical } from "./AjusteMusical";

const ms = (quadros: number, taxa: number) => `${((quadros / taxa) * 1000).toFixed(1)} ms`;

export function PainelDeGravacao({ projeto, mudar, entrada, saidaEstimada, quadro, abrirEntrada, fecharEntrada, calibrar }: {
  projeto: ProjetoMusical;
  mudar: Mudar;
  entrada: ResultadoDaEntrada | null;
  saidaEstimada: number;
  quadro: number;
  abrirEntrada: (dispositivo: string | null, canais: number) => Promise<void>;
  fecharEntrada: () => void;
  calibrar: () => void;
}) {
  const [dispositivos, setDispositivos] = useState<MediaDeviceInfo[]>([]);
  const [dispositivo, setDispositivo] = useState<string>("");
  const [canais, setCanais] = useState(1);
  useEffect(() => {
    void MotorDaMusica.entradas().then(setDispositivos);
  }, [entrada]);
  const taxa = projeto.taxa;
  const estimada = entrada ? entrada.latenciaDeEntrada + saidaEstimada : null;
  return (
    <div className="musica__colunas">
      <section>
        <h3><Texto mensagem={"Entrada"} /></h3>
        <label className="musica__campo"><Texto mensagem={"Dispositivo"} /><select value={dispositivo} onChange={(e) => setDispositivo(e.target.value)}>
            <option value=""><Texto mensagem={"Padrão do sistema"} /></option>
            {dispositivos.map((d, i) => <option key={d.deviceId || i} value={d.deviceId}>{d.label || `Entrada ${i + 1}`}</option>)}
          </select>
        </label>
        <label className="musica__campo"><Texto mensagem={"Canais"} /><select value={canais} onChange={(e) => setCanais(Number(e.target.value))}><option value={1}><Texto mensagem={"Mono"} /></option><option value={2}><Texto mensagem={"Estéreo (se a entrada tiver)"} /></option></select>
        </label>
        <div className="musica__linha">
          <button type="button" className="button" onClick={() => void abrirEntrada(dispositivo || null, canais)}>{(entrada ? <Texto mensagem={"Trocar a entrada"} /> : <Texto mensagem={"Usar esta entrada"} />)}</button>
          {entrada && <button type="button" className="button button--ghost" onClick={fecharEntrada}><Texto mensagem={"Fechar o microfone"} /></button>}
        </div>
        {entrada && (
          <p className="estudio__dica">
            {entrada.dispositivo} · {(entrada.canais === 1 ? <Texto mensagem={"mono"} /> : <Texto mensagem={"{0} canais"} partes={[String(entrada.canais)]} />)} · {(entrada.semProcessamento ? <Texto mensagem={"sem processamento de voz (sinal limpo)"} /> : <Texto mensagem={"com algum processamento do navegador"} />)}
            {entrada.avisos.map((a) => <span key={a}><br />⚠ {a}</span>)}
          </p>
        )}
        <p className="estudio__dica"><Texto mensagem={"Use fones com fio ou uma interface de áudio USB. Com fone Bluetooth o atraso varia e a gravação sai fora do tempo. Sem fones, deixe o MON desligado para não dar microfonia. A gravação é sempre seca: os efeitos da faixa só tocam, não entram no arquivo gravado."} /></p>
      </section>
      <section>
        <h3><Texto mensagem={"Latência"} /></h3>
        <p className="estudio__dica">
          {(projeto.latencia.medida ? <Texto mensagem={"Medida: {0} de ida e volta."} partes={[String(ms(projeto.latencia.entrada + projeto.latencia.saida, taxa))]} /> : (estimada !== null ? <Texto mensagem={"Estimada pelo navegador: {0} (calibre para ficar exata)."} partes={[String(ms(estimada, taxa))]} /> : <Texto mensagem={"Abra a entrada para estimar."} />))}
          {" "}<Texto mensagem={"Cada tomada entra na linha do tempo já compensada."} /></p>
        <div className="musica__linha">
          <button type="button" className="button button--ghost" onClick={calibrar} disabled={!entrada}><Texto mensagem={"Calibrar com cliques"} /></button>
          {projeto.latencia.medida && <button type="button" className="button button--ghost" onClick={() => mudar((p) => ({ ...p, latencia: { entrada: 0, saida: 0, medida: false, ajuste: p.latencia.ajuste ?? 0 } }))}><Texto mensagem={"Voltar à estimativa"} /></button>}
        </div>
        <label className="musica__campo"><Texto mensagem={"Correção manual (ms)"} /><input type="number" step={0.5} value={(((projeto.latencia.ajuste ?? 0) / taxa) * 1000).toFixed(1)} onChange={(e) => mudar((p) => ({ ...p, latencia: { ...p.latencia, ajuste: Math.round((Number(e.target.value) / 1000) * taxa) } }), "ajuste")} />
        </label>
        <small className="estudio__dica"><Texto mensagem={"Positivo adianta a tomada; negativo atrasa. A calibração precisa ouvir os cliques: microfone perto do alto-falante ou cabo da saída para a entrada."} /></small>
      </section>
      <section>
        <h3><Texto mensagem={"Punch e metrônomo"} /></h3>
        <label className="estudio__chave"><input type="checkbox" checked={projeto.punch.ligado} onChange={(e) => mudar((p) => ({ ...p, punch: { ...p.punch, ligado: e.target.checked && p.punch.saida > p.punch.entrada } }))} disabled={!(projeto.punch.saida > projeto.punch.entrada)} /><Texto mensagem={" Gravar só entre a entrada e a saída do punch"} /></label>
        <button type="button" className="button button--ghost" onClick={() => mudar((p) => ({ ...p, punch: { ligado: p.loop.fim > p.loop.inicio, entrada: p.loop.inicio, saida: p.loop.fim } }))} disabled={!(projeto.loop.fim > projeto.loop.inicio)}><Texto mensagem={"Usar a região do loop como punch"} /></button>
        <div className="musica__campo"><Texto mensagem={"Volume do metrônomo (dB)"} /><AjusteMusical valor={projeto.metronomo.volumeDb} min={-40} max={6} passo={PASSOS_DA_MUSICA.metronomoDb} rotulo="volume do metrônomo" mudar={(v) => mudar((p) => ({ ...p, metronomo: { ...p.metronomo, volumeDb: v } }), "metro")} />
        </div>
        <label className="estudio__chave"><input type="checkbox" checked={projeto.metronomo.naExportacao} onChange={(e) => mudar((p) => ({ ...p, metronomo: { ...p.metronomo, naExportacao: e.target.checked } }))} /><Texto mensagem={" Metrônomo também na exportação"} /></label>
        <button type="button" className="button button--ghost" onClick={() => mudar((p) => ({ ...p, marcadores: [...p.marcadores, { id: novoId("marca"), quadro: Math.round(quadro), nome: `Marca ${p.marcadores.length + 1}` }] }))}><Texto mensagem={"+ Marcador no cursor"} /></button>
        <fieldset className="musica__campo"><legend><Texto mensagem={"Loop: início e fim (s)"} /></legend><span className="musica__linha">
            <AtributosTraduzidos atributos={["aria-label"]}><input type="number" min={0} step={0.1} value={(projeto.loop.inicio / taxa).toFixed(2)} onChange={(e) => mudar((p) => ({ ...p, loop: { ...p.loop, inicio: Math.max(0, Math.round(Number(e.target.value) * taxa)) } }), "loopi")} aria-label="Início do loop" /></AtributosTraduzidos>
            <AtributosTraduzidos atributos={["aria-label"]}><input type="number" min={0} step={0.1} value={(projeto.loop.fim / taxa).toFixed(2)} onChange={(e) => mudar((p) => ({ ...p, loop: { ...p.loop, fim: Math.max(0, Math.round(Number(e.target.value) * taxa)) } }), "loopf")} aria-label="Fim do loop" /></AtributosTraduzidos>
          </span>
        </fieldset>
      </section>
    </div>
  );
}

/** Redução de ruído de fundo, fora do tempo real: devolve os dois canais limpos. */
export function canaisSemRuido(canais: Float32Array[]): Float32Array[] {
  const n = canais[0].length;
  const saida = [new Float32Array(n), new Float32Array(n)];
  reduzirRuido({ comprimento: n, canais: canais.length, ler: (c, i, k, d) => d.set(canais[Math.min(c, canais.length - 1)].subarray(i, i + k)), emitir: (c, i, a, k) => saida[c].set(a.subarray(0, k), i) });
  return saida;
}

/**
 * Reduz o ruído de um clipe gravado (chiado, ventilador): grava a mídia limpa e troca o clipe
 * para ela. A original fica guardada; Desfazer volta.
 */
export async function reduzirRuidoDoClipe(projeto: ProjetoMusical, faixaId: string, clipeId: string, canaisDe: (midia: string) => Float32Array[] | undefined, carregarMidia: (projetoId: string, midiaId: string, canais?: Float32Array[]) => Promise<void>, mudar: Mudar): Promise<string> {
  const clipe = projeto.faixas.find((f) => f.id === faixaId)?.clipes.find((c) => c.id === clipeId);
  const canais = clipe ? canaisDe(clipe.midia) : undefined;
  if (!clipe || !canais) return "O áudio deste clipe ainda não carregou.";
  await new Promise((r) => setTimeout(r, 30));
  const saida = canaisSemRuido(canais);
  const midia = novoId("limpa");
  await salvarMidia(projeto.id, midia, saida, projeto.taxa);
  await carregarMidia(projeto.id, midia, saida);
  mudar((p) => ({
    ...p,
    midias: [...p.midias, { id: midia, nome: "Sem ruído.wav", formato: "wav", taxa: p.taxa, canais: 2, quadros: saida[0].length, bits: 32, origem: clipe.midia }],
    faixas: p.faixas.map((f) => (f.id === faixaId ? { ...f, clipes: f.clipes.map((c) => (c.id === clipeId ? { ...c, midia, nome: `${c.nome ?? "Clipe"} (sem ruído)` } : c)) } : f)),
  }));
  return "Ruído reduzido neste clipe. A gravação original continua guardada: Desfazer volta para ela.";
}

/**
 * Restaura o áudio de um clipe (experimental): diagnóstico, plano e reparo neste aparelho.
 * A versão restaurada vira uma mídia derivada, com o volume igualado ao do original, e o
 * menu da faixa alterna entre original e restaurada (A/B nivelado). Desfazer volta.
 */
export async function restaurarAudioDoClipe(projeto: ProjetoMusical, faixaId: string, clipeId: string, perfil: string, canaisDe: (midia: string) => Float32Array[] | undefined, carregarMidia: (projetoId: string, midiaId: string, canais?: Float32Array[]) => Promise<void>, mudar: Mudar, progresso: (etapa: string, fracao: number) => void): Promise<string> {
  const clipe = projeto.faixas.find((f) => f.id === faixaId)?.clipes.find((c) => c.id === clipeId);
  const canais = clipe ? canaisDe(clipe.midia) : undefined;
  if (!clipe || !canais) return "O áudio deste clipe ainda não carregou.";
  const intensidade = 35;
  // "lossy+ia": MP3/AAC com o reparo de compressão por IA (Apollo).
  const opcoes = perfil === "lossy+ia" ? { perfil: "lossy", intensidade, ia: true } : { perfil, intensidade };
  const pronto = await restaurarAudio(canais, projeto.taxa, opcoes, progresso);
  if (pronto.plano.semMudanca) return `${resumoDoDiagnostico(pronto.diagnostico)}. ${textoDoAviso(pronto.plano.avisos.at(-1) ?? "sem_defeitos_suficientes")}`;
  const ganho = ganhoDeNivelamento(canais, pronto.canais);
  const saida = pronto.canais.length === 1 ? [pronto.canais[0], pronto.canais[0].slice()] : pronto.canais;
  if (ganho !== 1) for (const c of saida) for (let i = 0; i < c.length; i += 1) c[i] *= ganho;
  const midia = novoId("restaurada");
  await salvarMidia(projeto.id, midia, saida, projeto.taxa);
  await carregarMidia(projeto.id, midia, saida);
  const origem = projeto.midias.find((m) => m.id === clipe.midia);
  mudar((p) => ({
    ...p,
    midias: [...p.midias, { id: midia, nome: `${(origem?.nome ?? "Clipe").replace(/\.[^.]+$/, "")} restaurada.wav`, formato: "wav", taxa: p.taxa, canais: 2, quadros: saida[0].length, bits: 32, origem: clipe.midia,
      restauracao: { intensidade, versao: VERSAO_DO_RESTAURADOR, tipo: "restaurador", perfil: pronto.plano.perfil } }],
    faixas: p.faixas.map((f) => (f.id === faixaId ? { ...f, clipes: f.clipes.map((c) => (c.id === clipeId ? { ...c, midia } : c)) } : f)),
  }));
  const etapas = pronto.plano.etapas.map((e) => ETAPAS_DO_RESTAURADOR.find((x) => x.id === e.id)?.rotulo ?? e.id).join(", ");
  return `Restaurado (${etapas}). ${resumoDoDiagnostico(pronto.diagnostico)}. Volume igualado ao original; o menu da faixa alterna original/restaurada e Desfazer volta.`;
}

type PerfilDaSeparacao = "legacy" | "maximum" | typeof PERFIL_ROCK_PRECISION;
const CHAVE_PERFIL_DA_SEPARACAO = "criacao-musical:perfil-separacao";

function lerPerfilDaSeparacao(): PerfilDaSeparacao {
  try {
    const perfil = localStorage.getItem(CHAVE_PERFIL_DA_SEPARACAO);
    if (perfil === "maximum" || perfil === PERFIL_ROCK_PRECISION) return perfil;
  } catch { /* armazenamento bloqueado */ }
  return "legacy";
}

function observarPerfilDaSeparacao(atualizar: () => void) {
  const mudanca = (evento: StorageEvent) => {
    if (evento.key === CHAVE_PERFIL_DA_SEPARACAO || evento.key === null) atualizar();
  };
  window.addEventListener("storage", mudanca);
  return () => window.removeEventListener("storage", mudanca);
}

export function PainelDeSeparacao({ projeto, canaisDe, mudar, carregarMidia }: {
  projeto: ProjetoMusical;
  canaisDe: (midia: string) => Float32Array[] | undefined;
  mudar: Mudar;
  carregarMidia: (projetoId: string, midiaId: string, canais?: Float32Array[]) => Promise<void>;
}) {
  const { pro } = usePlano();
  const clipes = projeto.faixas.flatMap((f) => f.clipes.filter((c) => !c.mudo).map((c) => ({ faixa: f, clipe: c })));
  const [escolhido, setEscolhido] = useState(clipes[0]?.clipe.id ?? "");
  const [modoEscolhido, setModo] = useState("4");
  const perfilSalvo = useSyncExternalStore<PerfilDaSeparacao>(observarPerfilDaSeparacao, lerPerfilDaSeparacao, () => "legacy");
  const [perfilDaSessao, setPerfil] = useState<PerfilDaSeparacao | null>(null);
  const perfilEscolhido = perfilDaSessao ?? perfilSalvo;
  const [bateria, setBateria] = useState(2);
  const [dividirVoz, setDividirVoz] = useState(false);
  const [dividirGuitarra, setDividirGuitarra] = useState(false);
  const [ocultarAusentes, setOcultarAusentes] = useState(true);
  const rockLocal = useRockLocalDisponivel();
  const [refinar, setRefinar] = useState(false);
  // "Refinar agudos": no Spleeter é a máscara refinada; no RoFormer, o refino de Wiener nos agudos.
  const mascara: PerfilDeMascara = refinar ? "refinada" : "classica";
  const [intensidade, setIntensidade] = useState(0);
  const [limpar, setLimpar] = useState(false);
  const [locais, setLocais] = useState([false, false, false, false, false]);
  const [noPlugin, setNoPlugin] = useState<Awaited<ReturnType<typeof plugin.cliente.modelosMusicais>>>({ legacy: false, maximum: false });
  const [andamento, setAndamento] = useAndamento("Separando faixas");
  const [mensagem, setMensagem] = useState<string | null>(null);
  const separador = useRef<SeparadorNoNavegador | null>(null);
  const plugin = usePlugin();
  const pluginDisponivel = plugin.apresentacao?.operacoes.some((o) => o.id === "music.separate" && o.disponivel) ?? false;
  const pluginRoFormer = pluginDisponivel && plugin.apresentacao?.perfisDaSeparacaoMusical?.includes("maximum") === true;
  const pluginRock = pluginDisponivel && plugin.apresentacao?.perfisDaSeparacaoMusical?.includes(PERFIL_ROCK_PRECISION) === true;
  const rock = perfilEscolhido === PERFIL_ROCK_PRECISION && (rockLocal || pluginRock);
  const roformer = perfilEscolhido === "maximum" || rock;
  const pluginSepara = pluginDisponivel && (roformer || mascara === "classica" ||
    plugin.apresentacao?.mascarasDaSeparacaoMusical?.includes(mascara) === true) &&
    (!(roformer && refinar) || plugin.apresentacao?.recursosDaSeparacaoMusical?.includes("refinar-agudos") === true);
  const [usarPlugin, setUsarPlugin] = useState(false);
  const delegar = rock ? pluginRock && (usarPlugin || !rockLocal) : usarPlugin && pluginSepara && (!roformer || pluginRoFormer);
  const podeDueto = delegar ? (noPlugin.dueto ?? (plugin.apresentacao?.recursosDaSeparacaoMusical?.includes("drypaint-dueto") === true)) : locais[3];
  const podeGuitarra = delegar ? (noPlugin.guitarra ?? (plugin.apresentacao?.recursosDaSeparacaoMusical?.includes("drypaint-guitarra") === true)) : locais[4];
  const guitarraSeparada = rock && podeGuitarra && dividirGuitarra;
  const vozDryPaint = rock && podeDueto && dividirVoz;
  const modos = rock ? [{ id: PERFIL_ROCK_PRECISION, rotulo: "Rock Precision", faixas: folhasRoFormer(ROFORMER_ROCK_PRECISION, dividirVoz, guitarraSeparada) }]
    : roformer ? [MODO_ROFORMER_EXPERIMENTAL] : MODOS_DE_SEPARACAO;
  const modo = rock ? PERFIL_ROCK_PRECISION : roformer ? "6" : modoEscolhido;
  const definicao = modos.find((m) => m.id === modo)!;
  const gerenciaPlugin = delegar && plugin.apresentacao?.gerenciaModelosMusicais === true &&
    (!rock || plugin.apresentacao.recursosDaSeparacaoMusical?.includes("gerencia-rock-precision") === true);
  const perfil = rock ? PERFIL_ROCK_PRECISION : roformer ? "maximum" : "legacy";
  const qual = rock ? PERFIL_ROCK_PRECISION : roformer;
  const baixado = gerenciaPlugin ? (rock ? noPlugin.rock : noPlugin[roformer ? "maximum" : "legacy"]) === true : delegar ? rock : locais[rock ? 2 : Number(roformer)];
  const dadosRock = modeloRoFormer(ROFORMER_ROCK_PRECISION, delegar ? "windows" : "compact");
  const modelo = rock ? dadosRock.id : roformer ? (delegar ? MODELOS_DE_SEPARACAO.maximum.onnxExperimental.id : ROFORMER_COMPACTO.id) : MODELO_DE_SEPARACAO.id;
  const cancelarNoPlugin = useRef<(() => void) | null>(null);
  const descarga = useRef<AbortController | null>(null);
  const modelosLocais = () => Promise.all([modeloBaixado(), modeloBaixado(true), modeloBaixado(PERFIL_ROCK_PRECISION), modeloBaixado("dueto"), modeloBaixado("guitarra")]);
  useEffect(() => {
    void modelosLocais().then(setLocais);
    return () => descarga.current?.abort();
  }, []);
  useEffect(() => {
    if (gerenciaPlugin) void plugin.cliente.modelosMusicais().then(setNoPlugin).catch(() => undefined);
  }, [gerenciaPlugin, plugin.cliente]);

  const atualizarModelo = async (excluir: boolean, especialista?: "dueto" | "guitarra") => {
    if (excluir && !confirm("Excluir o modelo baixado? As faixas já criadas ficam no projeto.")) return;
    const controle = new AbortController();
    descarga.current = controle;
    setMensagem(null);
    setAndamento({ etapa: excluir ? "Excluindo modelo" : "Baixando modelo", fracao: 0 });
    try {
      if (gerenciaPlugin) setNoPlugin(await plugin.cliente.modelosMusicais(especialista ?? perfil, excluir ? "excluir" : "baixar", controle.signal));
      else {
        if (excluir) await apagarModelo(especialista ?? qual);
        else await garantirModelo((fracao) => setAndamento({ etapa: "Baixando modelo", fracao }), controle.signal, especialista ?? qual);
        setLocais(await modelosLocais());
      }
      setMensagem(excluir ? "Modelo excluído." : "Modelo baixado e verificado.");
    } catch (erro) { setMensagem(controle.signal.aborted ? "Operação cancelada." : String(erro instanceof Error ? erro.message : erro)); }
    finally { descarga.current = null; setAndamento(null); }
  };

  /** O plugin do Windows separa com o ONNX nativo: manda o áudio (WAV), recebe uma faixa por arquivo. */
  const separarNoPlugin = async (canais: Float32Array[]) => {
    setAndamento({ etapa: "Enviando ao plugin", fracao: 0 });
    const wav = codificarWav(canais, projeto.taxa, 32);
    const arquivo = new File([wav.buffer as ArrayBuffer], "audio-para-separar.wav", { type: "audio/wav" });
    const pedido: PedidoDeSeparacaoMusical = { operation: "music.separate", Mode: modo, SampleRate: projeto.taxa,
      QualityProfile: rock ? PERFIL_ROCK_PRECISION : perfil, MaskProfile: roformer ? undefined : mascara,
      RefineHighs: roformer && refinar ? true : undefined, DrumRecovery: rock ? bateria : undefined,
      SplitLeadBacking: rock ? dividirVoz : undefined,
      SplitGuitar: guitarraSeparada || undefined, UseVocalDuet: vozDryPaint || undefined };
    const trabalho = await plugin.cliente.converterArquivo(arquivo, pedido, "faixas");
    const final = await new Promise<Trabalho>((resolver, rejeitar) => {
      const parar = plugin.cliente.acompanhar(trabalho.id, (t) => {
        setAndamento({ etapa: t.mensagem ?? "Separando no plugin", fracao: t.progresso ?? 0 });
        if (!t.encerrado) return;
        if (t.erro) rejeitar(new Error(t.erro));
        else resolver(t);
      });
      cancelarNoPlugin.current = () => { parar(); void plugin.cliente.cancelar(trabalho.id); rejeitar(new Error("Separação cancelada.")); };
    });
    if (final.arquivos.length !== definicao.faixas.length) throw new Error("O plugin devolveu uma quantidade inesperada de faixas.");
    const faixas: FaixaSeparada[] = [];
    for (const [i, f] of definicao.faixas.entries()) {
      const resposta = await fetch(plugin.cliente.enderecoDoArquivo(final.id, final.arquivos[i].indice, final.chaveDoArquivo), { headers: { "X-Smells-Like-Tech": "1" } });
      if (!resposta.ok) throw new Error("Não deu para receber as faixas do plugin.");
      faixas.push({ id: f.id, rotulo: f.rotulo, canais: lerWav(new Uint8Array(await resposta.arrayBuffer())).canais });
    }
    return faixas;
  };
  const alvo = clipes.find((x) => x.clipe.id === escolhido) ?? clipes[0];

  const separar = async () => {
    if (!alvo) return;
    const canais = canaisDe(alvo.clipe.midia);
    if (!canais) return;
    setMensagem(null);
    // A separação dentro do projeto conta no mesmo limite diário da ferramenta avulsa (QUO-03).
    if (!pro) {
      const teto = limite("gratis", "separacaoDuracao");
      if (teto !== null && canais[0].length / projeto.taxa > teto + 0.5) {
        setMensagem(`No grátis, a separação vai até ${teto} s por trecho. Corte o clipe ou use o Pro.`);
        return;
      }
      if (consumirCota("gratis", "separacao", 1) === "limite") {
        setMensagem(`As ${limite("gratis", "separacao")} separações de faixas de hoje já foram. Amanhã elas voltam; no Pro não há limite.`);
        return;
      }
    }
    const controle = new AbortController();
    descarga.current = controle;
    const criadasNoDisco: string[] = [];
    const guardar = async (midia: string, pcm: Float32Array[]) => {
      controle.signal.throwIfAborted();
      criadasNoDisco.push(midia);
      await salvarMidia(projeto.id, midia, pcm, projeto.taxa);
      await carregarMidia(projeto.id, midia, pcm);
    };
    let registrado = false;
    try {
      let faixas;
      if (delegar) faixas = await separarNoPlugin(canais);
      else {
        setAndamento({ etapa: "Conferindo o modelo", fracao: 0 });
        await garantirModelo((f) => setAndamento({ etapa: "Baixando o modelo", fracao: f }), controle.signal, qual);
        setLocais(await modelosLocais());
        separador.current = new SeparadorNoNavegador();
        faixas = await separador.current.separar(canais.map((c) => c.slice()), projeto.taxa, modo, (etapa, fracao) => setAndamento({ etapa, fracao }), roformer ? "classica" : mascara,
          { refinarAgudos: roformer && refinar, recuperarBateria: rock ? bateria : undefined, dividirVoz: rock ? dividirVoz : undefined,
            usarDueto: vozDryPaint, dividirGuitarra: guitarraSeparada });
      }
      const novas: { midia: string; bruta: string | null; rotulo: string; id: string; quadros: number; presenca?: FaixaSeparada["presenca"] }[] = [];
      for (const [k, faixa] of faixas.entries()) {
        const midia = novoId("stem");
        let bruta: string | null = null;
        if (rock && (limpar || intensidade > 0)) {
          bruta = novoId("stem-bruta");
          await guardar(bruta, faixa.canais);
        }
        if (limpar) {
          setAndamento({ etapa: `Reduzindo o ruído: ${faixa.rotulo}`, fracao: (k + 0.5) / faixas.length });
          await new Promise((r) => setTimeout(r, 30));
          faixa.canais = canaisSemRuido(faixa.canais);
        }
        if (intensidade > 0) {
          if (!bruta) {
            bruta = novoId("stem-bruta");
            await guardar(bruta, faixa.canais);
          }
          setAndamento({ etapa: `Restaurando ${faixa.rotulo}`, fracao: (k + 0.5) / faixas.length });
          const restaurada = await restaurarFaixa(faixa.canais, projeto.taxa, perfilDeRestauracaoDaFaixa(faixa.id), intensidade);
          faixa.canais = restaurada.canais;
        }
        setAndamento({ etapa: `Guardando ${faixa.rotulo}`, fracao: 1 });
        await guardar(midia, faixa.canais);
        novas.push({ midia, bruta, rotulo: faixa.rotulo, id: faixa.id, quadros: faixa.canais[0].length, presenca: faixa.presenca });
      }
      controle.signal.throwIfAborted();
      mudar((p) => {
        const origem = p.midias.find((m) => m.id === alvo.clipe.midia);
        const i = p.faixas.findIndex((f) => f.id === alvo.faixa.id);
        const criadas = novas.map((n, k) => ({ ...novaFaixa(novoId("faixa"), nomeDaFaixaSeparada(n.rotulo, alvo.faixa.nome), i + k + 1),
          ...(rock && ocultarAusentes && n.presenca === "likely_absent" ? { oculta: true } : {}),
          clipes: [{ ...alvo.clipe, id: novoId("clipe"), midia: n.midia, nome: n.rotulo }] }));
        return {
          ...p,
          midias: [...p.midias, ...novas.flatMap((n) => {
            const modeloDaFaixa = guitarraSeparada && (n.id === "guitarra_base" || n.id === "guitarra_solo") ? especialistasRock.guitarra.id
              : vozDryPaint && (n.id === "voz_principal" || n.id === "backing_vocal") ? especialistasRock.dueto.id : modelo;
            const metadados = { nome: `${n.rotulo}.wav`, formato: "wav", taxa: p.taxa, canais: 2, quadros: n.quadros, bits: 32, origem: origem?.id ?? null, instrumento: n.id, modelo: modeloDaFaixa, versaoDoModelo: "1" };
            return n.bruta ? [
              { ...metadados, id: n.bruta },
              { ...metadados, id: n.midia, origem: n.bruta, nome: `${n.rotulo}${intensidade > 0 ? " restaurada" : " com redução de ruído"}.wav`,
                ...(intensidade > 0 ? { restauracao: { intensidade, versao: 1 } } : {}) },
            ] : [{ ...metadados, id: n.midia }];
          })],
          // A original fica, muda, como referência.
          faixas: [...p.faixas.slice(0, i).concat(rock
            ? { ...p.faixas[i], clipes: p.faixas[i].clipes.map((c) => c.id === alvo.clipe.id ? { ...c, mudo: true } : c) }
            : { ...p.faixas[i], mudo: true }), ...criadas, ...p.faixas.slice(i + 1)],
          separacoes: [...p.separacoes, { id: novoId("sep"), midia: alvo.clipe.midia, modo, modelo, faixas: novas.map((n) => n.midia),
            perfilDeQualidade: rock ? PERFIL_ROCK_PRECISION : perfil, perfilDeMascara: roformer ? undefined : mascara,
            ...(rock ? { rockPrecision: { versao: 1, sha256: dadosRock.sha256, bateria, dividirVoz, dividirGuitarra: guitarraSeparada,
              presenca: Object.fromEntries(novas.flatMap((f) => f.presenca ? [[f.id, f.presenca]] : [])) } } : {}),
            ...(roformer && refinar ? { refinoDeAgudos: true } : {}) }],
        };
      });
      registrado = true;
      setMensagem(`Pronto: ${novas.length} faixas novas abaixo de “${alvo.faixa.nome}”. ${rock ? "O clipe original ficou mudo como referência." : "A faixa original ficou muda como referência."}${limpar ? " O ruído de fundo foi reduzido em cada uma." : ""}`);
    } catch (e) {
      setMensagem(controle.signal.aborted ? "Separação cancelada." : e instanceof Error ? e.message : String(e));
    } finally {
      if (!registrado) await Promise.allSettled(criadasNoDisco.map((id) => apagarMidia(projeto.id, id)));
      descarga.current = null;
      if (gerenciaPlugin) void plugin.cliente.modelosMusicais().then(setNoPlugin).catch(() => undefined);
      setAndamento(null);
      separador.current = null;
      cancelarNoPlugin.current = null;
    }
  };

  return (
    <div className="musica__colunas">
      <section>
        <h3><Texto mensagem={"Separar faixas por IA"} /></h3>
        <label className="musica__campo"><Texto mensagem={"Qualidade da separação"} /><select value={rock ? PERFIL_ROCK_PRECISION : perfil} disabled={!!andamento} onChange={(e) => {
            const id = e.target.value === PERFIL_ROCK_PRECISION ? PERFIL_ROCK_PRECISION : e.target.value === "maximum" ? "maximum" : "legacy";
            setPerfil(id);
            try { localStorage.setItem(CHAVE_PERFIL_DA_SEPARACAO, id); } catch { /* armazenamento bloqueado */ }
          }}>
            <option value="legacy"><Texto mensagem={"Rápido · 4 faixas (recomendado)"} /></option>
            <option value="maximum"><Texto mensagem={"Qualidade máxima · 6 faixas (experimental)"} /></option>
            <option value={PERFIL_ROCK_PRECISION} disabled={!rockLocal && !pluginRock}><Texto mensagem={"Rock · vozes e guitarras divididas"} /></option>
          </select>
        </label>
        {(rock ? pluginRock : pluginSepara && (!roformer || pluginRoFormer)) && <label className="estudio__chave"><input type="checkbox" checked={rock ? delegar : usarPlugin} disabled={!!andamento || rock && !rockLocal} onChange={(e) => setUsarPlugin(e.target.checked)} /><Texto mensagem={" Usar o plugin local do Windows"} /></label>}
        <p className="estudio__dica">{(rock ? <Texto mensagem={"{0} MB no disco para o RoFormer. Cada divisão habilitada acrescenta uma faixa. O processamento ocorre na CPU."} partes={[String(Math.round(dadosRock.bytes / 1e6))]} /> : (roformer ? <Texto mensagem={"{0} MB no disco. Separa guitarra e piano além de voz, bateria, baixo e resíduo. Pode melhorar voz e baixo. A qualidade da guitarra varia. Referência em CPU de PC: {1} para 8 s de áudio. O tempo e a RAM variam neste aparelho. Comece por um trecho curto."} partes={[String(delegar ? "357" : "97"), String(delegar ? "3,9 GiB de RAM e cerca de 5 min" : "2,9 GiB de RAM e cerca de 2 min")]} /> : <Texto mensagem={"78 MB no disco. Mais leve. Separa voz e instrumental ou quatro faixas, com guitarra e piano em Outros. Na bancada do PC, 8 s levaram cerca de 5 s e usaram cerca de 0,5 GiB de RAM."} />))}</p>
        <small className="estudio__dica"><Texto mensagem={"Motor {0}"} partes={[rock ? "Rock Precision (BS-RoFormer Mega 53)" : roformer ? "BS-RoFormer Mega 53" : "Spleeter"]} /></small>
        {(!delegar || gerenciaPlugin) && <div className="musica__linha">
          <span>{(baixado ? <Texto mensagem={"Modelo baixado"} /> : <Texto mensagem={"Disponível para baixar"} />)}</span>
          <button type="button" className="button button--ghost" disabled={!!andamento} onClick={() => void atualizarModelo(baixado)}>{(baixado ? <Texto mensagem={"Excluir modelo baixado"} /> : <Texto mensagem={rock ? "Baixar e instalar Rock Precision" : "Baixar modelo"} />)}</button>
        </div>}
        {rock && (!delegar || gerenciaPlugin) && <div className="musica__linha">
          {([["dueto", "Duas vozes (Dry Paint)", podeDueto, noPlugin.duetoExcluivel], ["guitarra", "Guitarra base e solo (Dry Paint)", podeGuitarra, noPlugin.guitarraExcluivel]] as const).map(([id, rotulo, instalado, excluivel]) =>
            instalado && delegar && !excluivel ? null : <button key={id} type="button" className="button button--ghost" disabled={!!andamento} onClick={() => void atualizarModelo(instalado, id)}>
              <Texto mensagem={instalado ? "Excluir {0}" : "Baixar {0}"} partes={[`${rotulo} · ${Math.round(especialistasRock[id].bytes / 1e6)} MB`]} /></button>)}
          <small><Texto mensagem="Modelos Dry Paint por Dry Paint Dealer Undr, distribuídos com crédito ao autor." /> <a href="/modelos/drypaint-creditos.txt" target="_blank" rel="noopener"><Texto mensagem="Créditos e origem" /></a></small>
        </div>}
        {clipes.length === 0 ? <p className="estudio__dica"><Texto mensagem={"Importe ou grave um áudio primeiro."} /></p> : (
          <>
            <fieldset className="musica__escolha">
              <legend><Texto mensagem={"1. Escolha o áudio"} /></legend>
              {clipes.map(({ faixa, clipe }) => (
                <label key={clipe.id} className={`musica__opcao${alvo?.clipe.id === clipe.id ? " musica__opcao--marcada" : ""}`} title={`${faixa.nome} — ${clipe.nome ?? "Clipe"}`} aria-label={`${faixa.nome}, ${clipe.nome ?? "Clipe"}`}>
                  <input type="radio" name="audio-para-separar" checked={alvo?.clipe.id === clipe.id} onChange={() => setEscolhido(clipe.id)} />
                  <span className="musica__opcao-texto">
                    <strong>{faixa.nome}</strong>
                    <small>{clipe.nome ?? "Clipe"} · {(clipe.duracao / projeto.taxa).toFixed(1)} s</small>
                  </span>
                </label>
              ))}
            </fieldset>
            {!roformer && !delegar && <PlacaDeVideo disabled={!!andamento} />}
            {rock && <details><summary><Texto mensagem={"Opções do Rock Precision"} /></summary>
              <label className="musica__campo"><Texto mensagem={"Recuperação de bateria"} /><select value={bateria} disabled={!!andamento} onChange={(e) => setBateria(Number(e.target.value))}>
                  {["Desligada", "Conservadora", "Equilibrada", "Máxima"].map((nome, i) => <option key={nome} value={i}>{nome}</option>)}
                </select>
              </label>
              <label className="estudio__chave"><input type="checkbox" checked={dividirVoz} disabled={!!andamento} onChange={(e) => setDividirVoz(e.target.checked)} /><Texto mensagem={" Separar primeira e segunda voz · "} />{(podeDueto ? "Dry Paint" : <Texto mensagem={"Mega 53"} />)}</label>
              <label className="estudio__chave"><input type="checkbox" checked={guitarraSeparada} disabled={!!andamento || !podeGuitarra} onChange={(e) => setDividirGuitarra(e.target.checked)} /><Texto mensagem={" Separar guitarra base e solo"} /></label>
              {!podeGuitarra && <small><Texto mensagem={"Baixe o modelo de guitarra base e solo para ativar esta divisão."} /></small>}
              {!delegar && <label className="estudio__chave"><input type="checkbox" checked={ocultarAusentes} disabled={!!andamento} onChange={(e) => setOcultarAusentes(e.target.checked)} /><Texto mensagem={" Ocultar faixas provavelmente ausentes"} /></label>}
            </details>}
            <label className="estudio__chave"><input type="checkbox" checked={refinar} disabled={!!andamento}
              onChange={(e) => setRefinar(e.target.checked)} /><Texto mensagem={" Refinar agudos (experimental)"} /></label>
            <small className="estudio__dica">{(roformer ? <Texto mensagem={"No RoFormer, refaz os agudos (acima de 8 kHz) de cada faixa pela energia de todas: menos pratos e chiado vazando na voz. A soma das faixas continua a música original."} /> : <Texto mensagem={"No Spleeter, divide a oitava de cima pela energia da mistura, em vez de repetir a média."} />)}</small>
            <label className="musica__campo"><Texto mensagem={"Restauração por instrumento ("} />{intensidade}%)
              <input type="range" min={0} max={100} value={intensidade} disabled={!!andamento} onChange={(e) => setIntensidade(Number(e.target.value))} />
            </label>
            <fieldset className="musica__escolha">
              <legend><Texto mensagem={"2. Em quantas faixas"} /></legend>
              {modos.map((m) => (
                <label key={m.id} className="estudio__chave"><input type="radio" name="modo-de-separacao" checked={modo === m.id} disabled={!!andamento} onChange={() => setModo(m.id)} /> {m.faixas.length}<Texto mensagem={" faixas: "} /><Texto mensagem={m.rotulo} /></label>
              ))}
              <small className="estudio__dica"><Texto mensagem={"As faixas novas entram com o nome do que são: "} />{definicao.faixas.map((f) => nomeDaFaixaSeparada(f.rotulo, "…")).join(", ")}.</small>
            </fieldset>
            <label className="estudio__chave"><input type="checkbox" role="switch" checked={limpar} onChange={(e) => setLimpar(e.target.checked)} /><Texto mensagem={" Reduzir ruído nas faixas separadas"} /></label>
            <small className="estudio__dica"><Texto mensagem={"Tira o chiado e o ruído constante que a separação costuma deixar em cada faixa (mais útil na voz). Deixe desligado se a música original já é limpa."} /></small>
            <div className="musica__linha">
              <button type="button" className="button" onClick={() => void separar()} disabled={!!andamento || rock && !baixado}><Texto mensagem={"Separar"} /></button>
            </div>
          </>
        )}
        {andamento && (
          <div className="estudio__andamento" aria-live="polite">
            <span><Texto mensagem={andamento.etapa} /> · <Andamento mensagem={andamento.texto} /></span>
            <progress max={1} value={andamento.fracao} />
            <button type="button" className="button button--ghost" onClick={() => { descarga.current?.abort(); separador.current?.cancelar(); cancelarNoPlugin.current?.(); }}><Texto mensagem={"Cancelar"} /></button>
          </div>
        )}
        {mensagem && <p className="musica__aviso" role="status"><Texto mensagem={mensagem} /></p>}
        <p className="estudio__dica">{(roformer ? <Texto mensagem={"Pode haver vazamento entre as faixas separadas. A faixa original fica no projeto para comparação."} /> : AVISO_DA_SEPARACAO)}</p>
        <p className="estudio__dica"><Texto mensagem={"Os pesos têm licença MIT. O áudio é processado neste aparelho."} /></p>
        <p className="estudio__dica"><Texto mensagem={"Separar músicas de outras pessoas não muda os direitos autorais delas: use em gravações suas ou que você tem direito de usar."} /></p>
      </section>
    </div>
  );
}

export function PainelDeExportacao({ projeto, fontes, faixaSelecionada }: { projeto: ProjetoMusical; fontes: () => Promise<Map<string, FonteDeAudio>>; faixaSelecionada: string | null }) {
  const router = useRouter();
  const [formatos, setFormatos] = useState<string[]>(["wav-24"]);
  const [formato, setFormato] = useState("wav-24");
  const [master, setMaster] = useState("sem-alvo");
  const [alcance, setAlcance] = useState<"projeto" | "loop">("projeto");
  const [alvo, setAlvo] = useState<"mix" | "faixas" | "uma">("mix");
  const [cauda, setCauda] = useState(true);
  const [andamento, setAndamento] = useAndamento("Exportando a música");
  const [resultados, setResultados] = useState<(Exportado & { url: string })[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const cancelado = useRef(false);
  useEffect(() => {
    void formatosDisponiveis(projeto.taxa).then(setFormatos);
  }, [projeto.taxa]);
  useEffect(() => () => resultados.forEach((r) => URL.revokeObjectURL(r.url)), [resultados]);
  const faixa = projeto.faixas.find((f) => f.id === faixaSelecionada);

  const exportar = async () => {
    setErro(null);
    cancelado.current = false;
    try {
      const prontos = await exportarMusica(projeto, await fontes(), { formato, master, alcance, cadaFaixa: alvo === "faixas", cauda, faixa: alvo === "uma" ? faixaSelecionada : null }, (etapa, fracao) => setAndamento({ etapa, fracao }), () => cancelado.current);
      setResultados(prontos.map((r) => ({ ...r, url: URL.createObjectURL(r.blob) })));
      if (prontos.length === 1) {
        const a = document.createElement("a");
        a.href = URL.createObjectURL(prontos[0].blob);
        a.download = prontos[0].nome;
        a.click();
      }
    } catch (e) {
      setErro(e instanceof DOMException && e.name === "AbortError" ? "Exportação cancelada." : e instanceof Error ? e.message : String(e));
    } finally {
      setAndamento(null);
    }
  };

  return (
    <div className="musica__colunas">
      <section>
        <h3><Texto mensagem={"Exportar"} /></h3>
        <label className="musica__campo"><Texto mensagem={"O quê"} /><select value={alvo} onChange={(e) => setAlvo(e.target.value as typeof alvo)}>
            <option value="mix"><Texto mensagem={"A mistura, com o master"} /></option>
            <option value="faixas"><Texto mensagem={"Cada faixa num arquivo (stems, sem o master)"} /></option>
            {faixa && <option value="uma"><Texto mensagem={"Só a faixa “"} />{faixa.nome}”</option>}
          </select>
        </label>
        <label className="musica__campo"><Texto mensagem={"Formato"} /><select value={formato} onChange={(e) => setFormato(e.target.value)}>{FORMATOS_DE_EXPORTACAO.map((f) => <option key={f.id} value={f.id} disabled={!formatos.includes(f.id)}><Texto mensagem={f.rotulo} />{(formatos.includes(f.id) ? "" : <Texto mensagem={" (este navegador não codifica; use o aplicativo ou o plugin)"} />)}</option>)}</select>
        </label>
        <label className="musica__campo"><Texto mensagem={"Master"} /><select value={master} onChange={(e) => setMaster(e.target.value)} disabled={alvo !== "mix"}>{PRESETS_DE_MASTER.map((p) => <option key={p.id} value={p.id}><Texto mensagem={p.rotulo} /></option>)}</select>
        </label>
        <label className="musica__campo"><Texto mensagem={"Trecho"} /><select value={alcance} onChange={(e) => setAlcance(e.target.value as typeof alcance)}><option value="projeto"><Texto mensagem={"O projeto inteiro"} /></option><option value="loop" disabled={!(projeto.loop.fim > projeto.loop.inicio)}><Texto mensagem={"Só a região do loop"} /></option></select>
        </label>
        <label className="estudio__chave"><input type="checkbox" checked={cauda} onChange={(e) => setCauda(e.target.checked)} /><Texto mensagem={" Incluir a cauda do reverb e do delay"} /></label>
        <div className="musica__linha">
          <button type="button" className="button" onClick={() => void exportar()} disabled={!!andamento}><Texto mensagem={"Exportar"} /></button>
          {andamento && <button type="button" className="button button--ghost" onClick={() => { cancelado.current = true; }}><Texto mensagem={"Cancelar"} /></button>}
        </div>
        {andamento && <div className="estudio__andamento" aria-live="polite"><span><Texto mensagem={andamento.etapa} /> · <Andamento mensagem={andamento.texto} /></span><progress max={1} value={andamento.fracao} /></div>}
        {erro && <p className="estudio__erro" role="alert"><Texto mensagem={erro} /></p>}
        <p className="estudio__dica"><Texto mensagem={"WAV de 16 e 24 bits leva dither; o float32 não. Nenhum alvo de volume é imposto: escolha o master pela finalidade e confira a medida."} /></p>
      </section>
      {resultados.length > 0 && (
        <section>
          <h3><Texto mensagem={"Arquivos"} /></h3>
          <ul className="musica__resultados">
            {resultados.map((r) => (
              <li key={r.url}>
                <a href={r.url} download={r.nome}>{r.nome}</a> · {(r.blob.size / 1024 / 1024).toFixed(1)}<Texto mensagem={" MB"} />{r.medidas && <small> · {(Number.isFinite(r.medidas.lufs) ? <Texto mensagem={"{0} LUFS"} partes={[String(r.medidas.lufs.toFixed(1))]} /> : <Texto mensagem={"silêncio"} />)}<Texto mensagem={" · pico real "} />{(Number.isFinite(r.medidas.realDb) ? <Texto mensagem={"{0} dBTP"} partes={[String(r.medidas.realDb.toFixed(1))]} /> : "—")}{(r.ganhoDb ? <Texto mensagem={" · ganho {0}{1} dB"} partes={[String(r.ganhoDb > 0 ? "+" : ""), String(r.ganhoDb.toFixed(1))]} /> : "")}</small>}
                {" "}
                <button type="button" className="button button--ghost" onClick={() => {
                  offerPlayerFile("player", new File([r.blob], r.nome, { type: r.blob.type || "audio/wav" }), { kind: "audio" });
                  router.push("/player");
                }}><Texto mensagem={"Abrir no SLT Player"} /></button>
              </li>
            ))}
          </ul>
        </section>
      )}
    </div>
  );
}

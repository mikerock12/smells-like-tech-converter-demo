"use client";

import { useEffect, useMemo, useState } from "react";

import { Texto, useTexto } from "@/app/IdiomaDoSite";
import DenunciarConteudoDeIa from "@/app/converter/DenunciarConteudoDeIa";
import type { Opcoes } from "@/lib/converter/ferramentas";
import { apagarModelos, faltaBaixar } from "@/lib/dublagem/arquivos";
import { IDIOMAS, MODELOS, chavesDe, estimar, falaEm, lerOpcoes, type Idioma, type ModeloDeDublagem, type OpcoesDaDublagem as Escolhas } from "@/lib/dublagem/catalogo";

const ORIGENS: [string, string][] = [["auto", "Detectar automaticamente"], ["pt", "Português"], ["en", "Inglês"], ["es", "Espanhol"], ["fr", "Francês"], ["de", "Alemão"], ["it", "Italiano"], ["ja", "Japonês"], ["zh", "Chinês"], ["hi", "Hindi"], ["ar", "Árabe"]];

async function duracaoDe(arquivo: Blob): Promise<number> {
  const { ALL_FORMATS, BlobSource, Input } = await import("mediabunny");
  const entrada = new Input({ source: new BlobSource(arquivo), formats: ALL_FORMATS });
  try { return await entrada.computeDuration(); } finally { entrada.dispose?.(); }
}

const tamanho = (bytes: number) => (bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1).replace(".", ",")} GB` : `${Math.round(bytes / 1e6)} MB`);
const tempo = (s: number) => (s < 60 ? `${Math.ceil(s)} s` : s < 3600 ? `${Math.ceil(s / 60)} min` : `${Math.floor(s / 3600)} h ${Math.round((s % 3600) / 60)} min`);

/**
 * Idioma, qualidade e ajustes da dublagem, com o que cada qualidade exige aqui: quanto baixa, quanta
 * memória usa e quanto deve demorar neste arquivo. O painel serve ao conversor, ao Player e ao Estúdio.
 */
export default function OpcoesDaDublagem({ opcoes, onChange, disabled, arquivo, viaPlugin, soAudio = false }: {
  opcoes: Opcoes;
  onChange: (opcoes: Opcoes) => void;
  disabled: boolean;
  arquivo?: Blob;
  viaPlugin: boolean;
  /** Sem vídeo não há segunda faixa nem legenda para guardar. */
  soAudio?: boolean;
}) {
  const t = useTexto();
  const escolhas = useMemo(() => lerOpcoes(opcoes.dublagem), [opcoes.dublagem]);
  const mudar = (mudanca: Partial<Escolhas>) => onChange({ ...opcoes, dublagem: JSON.stringify({ ...escolhas, ...mudanca }) });
  const [segundos, setSegundos] = useState(0);
  const [faltas, setFaltas] = useState<Record<string, number>>({});
  const [placa, setPlaca] = useState<boolean | null>(null);
  const [conferir, setConferir] = useState(0);

  useEffect(() => {
    let vivo = true;
    if (arquivo) void duracaoDe(arquivo).then((s) => { if (vivo) setSegundos(s); }).catch(() => undefined);
    return () => { vivo = false; };
  }, [arquivo]);
  useEffect(() => {
    let vivo = true;
    void Promise.all(MODELOS.map(async (m) => [m.id, await faltaBaixar(chavesDe(m, escolhas.idioma)).catch(() => 0)] as const)).then((pares) => { if (vivo) setFaltas(Object.fromEntries(pares)); });
    return () => { vivo = false; };
  }, [escolhas.idioma, conferir]);
  useEffect(() => {
    const gpu = (navigator as { gpu?: { requestAdapter(): Promise<unknown> } }).gpu;
    void (gpu ? gpu.requestAdapter().catch(() => null) : Promise.resolve(null)).then((a) => setPlaca(Boolean(a)));
  }, []);

  const modelos = MODELOS.filter((m) => m.id !== "canto" && m.locais.includes(viaPlugin ? "windows" : "web"));
  const exige = (m: ModeloDeDublagem) => !falaEm(m, escolhas.idioma)
    ? [m.tecnico, t("disponível em português, inglês e espanhol")]
    : viaPlugin
    ? [`${m.tecnico} · ${t("roda no aplicativo do Windows, que baixa os modelos uma vez")}`,
        `${t("Precisa de cerca de {0} de memória livre", tamanho(m.memoriaMb * 1e6))} · ${t(m.memoriaDeVideoMb ? "placa de vídeo dedicada com 8 GB ou mais" : "placa de vídeo não é obrigatória")}`]
    : [`${m.tecnico} · ${faltas[m.id] ? t("baixa {0} uma vez", tamanho(faltas[m.id])) : t("modelos já baixados")}`,
        `${t("Precisa de cerca de {0} de memória livre", tamanho(m.memoriaMb * 1e6))} · ${t("placa de vídeo não é obrigatória")}`,
        t(segundos ? "Tempo estimado para este arquivo: cerca de {0}" : "Tempo estimado: cerca de {0} para cada minuto", tempo(estimar(segundos || 60, m.id)))];

  return (
    <div className="dublagem">
      <label className="field field--wide">
        <span className="field__label"><Texto mensagem="Dublar para" /></span>
        <select value={escolhas.idioma} disabled={disabled} onChange={(e) => mudar({ idioma: e.target.value as Idioma })}>
          {IDIOMAS.map((i) => <option key={i.id} value={i.id}>{t(i.rotulo)}</option>)}
        </select>
      </label>
      <fieldset className="dublagem__qualidades" disabled={disabled}>
        <legend><Texto mensagem="Qualidade da dublagem" /></legend>
        {modelos.map((m) => (
          <label key={m.id} className="dublagem__qualidade">
            <input type="radio" name="qualidade-da-dublagem" checked={escolhas.modelo === m.id} disabled={!falaEm(m, escolhas.idioma)} onChange={() => mudar({ modelo: m.id })} />
            <span><strong>{t(m.rotulo)}</strong> — {t(m.resumo)}{exige(m).map((linha) => <small key={linha}>{linha}</small>)}</span>
          </label>
        ))}
        <p><small><Texto mensagem="Os tempos são estimativas: cada dublagem mede a velocidade desta máquina e a próxima previsão fica mais certa." /></small></p>
      </fieldset>
      {!viaPlugin && <p className="notice"><Texto mensagem="A Qualidade máxima (VoxCPM2) não cabe no navegador: ela roda no aplicativo do Windows, com a sua VPS ou o Colab." /></p>}
      <p><small><Texto mensagem="Para refazer uma música cantada em outro idioma (experimental, ACE-Step 1.5), use o aplicativo do Windows: ela roda numa placa NVIDIA de 12 GB, na sua VPS ou no Colab." /></small></p>
      {!viaPlugin && placa === false && <p className="notice notice--warning"><Texto mensagem="Este navegador não usa a placa de vídeo (WebGPU), e a dublagem vai demorar bem mais. No Chrome ou no Edge atualizados, ou no aplicativo, é mais rápido." /></p>}
      <details className="dublagem__mais">
        <summary><Texto mensagem="Mais ajustes da dublagem" /></summary>
        <label className="field"><span className="field__label"><Texto mensagem="Idioma falado no original" /></span>
          <select value={escolhas.origem} disabled={disabled} onChange={(e) => mudar({ origem: e.target.value })}>{ORIGENS.map(([id, nome]) => <option key={id} value={id}>{t(nome)}</option>)}</select></label>
        <label className="field"><span className="field__label"><Texto mensagem="Quantas pessoas falam (0 descobre sozinho)" /></span>
          <input type="number" min={0} max={20} value={escolhas.pessoas} disabled={disabled} onChange={(e) => mudar({ pessoas: Number(e.target.value) })} /></label>
        <label className="field"><span className="field__label">{t("Música e efeitos: {0}", `${escolhas.fundo}%`)}</span>
          <input type="range" min={0} max={200} step={5} value={escolhas.fundo} disabled={disabled} onChange={(e) => mudar({ fundo: Number(e.target.value) })} /></label>
        {!soAudio && <label className="field field--check"><input type="checkbox" checked={escolhas.manterOriginal} disabled={disabled} onChange={(e) => mudar({ manterOriginal: e.target.checked })} /><span><Texto mensagem="Guardar o áudio original como segunda faixa" /></span></label>}
        {!soAudio && <label className="field field--check"><input type="checkbox" checked={escolhas.legenda} disabled={disabled} onChange={(e) => mudar({ legenda: e.target.checked })} /><span><Texto mensagem="Acrescentar a tradução como legenda" /></span></label>}
        {!viaPlugin && <button type="button" className="button button--ghost" disabled={disabled} onClick={() => void apagarModelos(MODELOS.find((m) => m.id === escolhas.modelo)!, escolhas.idioma, true).then(() => setConferir((n) => n + 1))}><Texto mensagem="Apagar os modelos da dublagem deste navegador" /></button>}
        <p><small><Texto mensagem="Se o arquivo já tem legenda salva no SLT Player, ela é usada no lugar da transcrição." /></small></p>
      </details>
      {!viaPlugin && <p><small><Texto mensagem="Pode trocar de aba ou minimizar: o andamento aparece no título e nas notificações, e a página avisa quando terminar. Se ela fechar, abra o mesmo arquivo e a dublagem continua de onde parou." /></small></p>}
      <p><small><Texto mensagem="As vozes são criadas por IA. Use em gravações suas ou que você tem direito de usar, e não imite a voz de alguém sem autorização." /></small></p>
      <DenunciarConteudoDeIa modelo={escolhas.modelo} idioma={escolhas.idioma} />
    </div>
  );
}

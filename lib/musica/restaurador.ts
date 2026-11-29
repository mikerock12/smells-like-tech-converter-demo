"use client";

import { lerOpcoesDoRestaurador, saidaQuaseSilenciosa, type DiagnosticoDoAudio, type MedidaDoAudio, type PlanoDaRestauracao } from "@/packages/converter-core/restaurador.mjs";
import { APOLLO } from "@/packages/converter-core/apollo.mjs";

/**
 * Restaurar áudio com IA (experimental), no navegador: diagnóstico, medição, plano e a cadeia
 * do v4 rodam no núcleo nativo em WebAssembly, num worker, sem enviar nada. A entrada não muda
 * (é copiada). Com o reparo de compressão por IA ligado, o Apollo (ONNX, 74 MB, baixado uma
 * vez e conferido pelo SHA-256) roda entre as duas metades da cadeia, a 44,1 kHz; o áudio
 * volta à taxa original no fim.
 */

/** O plano pode chamar o Apollo? (a opção ligada ou a etapa dosada no Avançado). */
export function podeUsarApollo(opcoes: unknown): boolean {
  const o = lerOpcoesDoRestaurador(typeof opcoes === "string" ? opcoes : JSON.stringify(opcoes ?? {}));
  return o.perfil === "manual" ? (o.etapas.compressao ?? 0) > 0 : o.ia;
}

export type Restaurado = {
  canais: Float32Array[];
  diagnostico: DiagnosticoDoAudio;
  /** As medidas do resultado, já no volume final. */
  depois: DiagnosticoDoAudio;
  /** A medição da cadeia (BS.1770, banda, zumbido…) antes e depois; nula num núcleo antigo. */
  medida: MedidaDoAudio | null;
  medidaDepois: MedidaDoAudio | null;
  /** O ganho do volume final (dB), do relatório da cadeia. */
  ganhoFinalDb: number;
  plano: PlanoDaRestauracao;
  estatisticas: { estalos: number; recortes: number; reducaoDb: number; limitadorDb: number } | null;
  relatorioPre: Record<string, number> | null;
  relatorioPos: Record<string, number> | null;
  /** Quanto o Apollo levou neste aparelho (item 1: o tempo medido, não prometido). */
  tempoDoApollo: { segundos: number; rtf: number } | null;
};

export async function restaurarAudio(canais: Float32Array[], taxa: number, opcoes: unknown,
  progresso: (etapa: string, fracao: number) => void = () => {}, sinal?: AbortSignal): Promise<Restaurado> {
  const comApollo = podeUsarApollo(opcoes);
  let taxaDeTrabalho = taxa;
  let entrada: Float32Array[] = canais.map((c) => c.slice());
  if (comApollo) {
    const { garantirModelo, reamostrar } = await import("./separacao");
    await garantirModelo((f) => progresso("Baixando o modelo Apollo", f), sinal, "apollo");
    if (taxa !== APOLLO.taxa) { entrada = await reamostrar(entrada, taxa, APOLLO.taxa); taxaDeTrabalho = APOLLO.taxa; }
  }
  const { default: Fabrica } = await import("./separacao.worker?worker");
  const worker = new Fabrica({ name: "restaurador-de-audio" });
  let etapa = "Analisando a qualidade";
  try {
    const pronto = await new Promise<Restaurado>((resolver, rejeitar) => {
      const parar = () => { worker.postMessage({ tipo: "cancelar" }); rejeitar(new Error("Restauração cancelada.")); };
      sinal?.addEventListener("abort", parar, { once: true });
      worker.onmessage = (evento) => {
        const m = evento.data;
        if (m.tipo === "progresso") progresso(m.etapa ?? etapa, m.fracao ?? 0);
        else if (m.tipo === "diagnostico") etapa = m.plano?.semMudanca ? "Sem defeitos para tratar" : "Restaurando";
        else if (m.tipo === "restauradoAudio") resolver({ canais: m.canais, diagnostico: m.diagnostico, depois: m.depois, medida: m.medida, medidaDepois: m.medidaDepois, ganhoFinalDb: m.relatorioPos?.ganhoDb ?? 0,
          plano: m.plano, estatisticas: m.estatisticas, relatorioPre: m.relatorioPre, relatorioPos: m.relatorioPos, tempoDoApollo: m.tempoDoApollo });
        else if (m.tipo === "erro") rejeitar(new Error(m.mensagem));
      };
      worker.onerror = (e) => rejeitar(new Error(e.message || "A restauração parou com um erro."));
      worker.postMessage({ tipo: "restaurarAudio", canais: entrada, taxa: taxaDeTrabalho, opcoes }, entrada.map((c) => c.buffer));
    });
    if (taxaDeTrabalho !== taxa) {
      const { reamostrar } = await import("./separacao");
      const voltou = await reamostrar(pronto.canais, taxaDeTrabalho, taxa);
      // A conta da taxa arredonda para cima: corta na duração original.
      pronto.canais = voltou.map((c) => c.length > canais[0].length ? c.slice(0, canais[0].length) : c);
    }
    // O volume final já saiu da cadeia (−14 LUFS ou o da entrada, teto de −1 dBTP). Item 12:
    // nada de devolver um arquivo quase mudo no lugar do áudio.
    if (!pronto.plano.semMudanca && saidaQuaseSilenciosa(pronto.diagnostico.rmsDb, pronto.depois.rmsDb)) throw new Error("saida_quase_silenciosa");
    return pronto;
  } finally {
    worker.terminate();
  }
}

/** Só o diagnóstico e o plano (o botão "Analisar qualidade"), sem baixar nem processar. */
export async function diagnosticarAudio(canais: Float32Array[], taxa: number, opcoes: unknown): Promise<Pick<Restaurado, "diagnostico" | "plano" | "medida">> {
  const { default: Fabrica } = await import("./separacao.worker?worker");
  const worker = new Fabrica({ name: "diagnostico-de-audio" });
  const entrada = canais.map((c) => c.slice());
  try {
    return await new Promise((resolver, rejeitar) => {
      worker.onmessage = (evento) => {
        const m = evento.data;
        if (m.tipo === "diagnostico") resolver({ diagnostico: m.diagnostico, plano: m.plano, medida: m.medida ?? null });
        else if (m.tipo === "erro") rejeitar(new Error(m.mensagem));
      };
      worker.onerror = (e) => rejeitar(new Error(e.message || "O diagnóstico parou com um erro."));
      worker.postMessage({ tipo: "diagnosticarAudio", canais: entrada, taxa, opcoes }, entrada.map((c) => c.buffer));
    });
  } finally {
    worker.terminate();
  }
}

function picoDe(canais: Float32Array[]): number {
  let pico = 0;
  for (const c of canais) for (let i = 0; i < c.length; i += 1) { const a = Math.abs(c[i]); if (a > pico) pico = a; }
  return pico;
}

/** O pico máximo da saída (−1 dBFS). */
const TETO_DA_SAIDA = 10 ** (-1 / 20);

/**
 * Ganho que iguala o RMS do clipe restaurado ao do original (de −6 a +12 dB) sem passar de
 * −1 dBFS de pico: no Estúdio de Música o clipe restaurado fica no nível da faixa.
 */
export function ganhoDeNivelamento(original: Float32Array[], restaurado: Float32Array[]): number {
  const energia = (cs: Float32Array[]) => {
    let s = 0;
    let n = 0;
    for (const c of cs) { for (let i = 0; i < c.length; i += 3) s += c[i] * c[i]; n += Math.ceil(c.length / 3); }
    return n ? s / n : 0;
  };
  const a = energia(original);
  const b = energia(restaurado);
  if (!(a > 0) || !(b > 0)) return 1;
  const ganho = Math.min(4, Math.max(0.5, Math.sqrt(a / b)));
  const pico = picoDe(restaurado);
  return ganho > 1 && pico > 0 ? Math.max(1, Math.min(ganho, TETO_DA_SAIDA / pico)) : ganho;
}

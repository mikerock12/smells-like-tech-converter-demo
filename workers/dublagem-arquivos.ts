/// <reference lib="webworker" />
import { Sha256 } from "../lib/dublagem/sha256";

/**
 * Baixa um modelo grande direto para o OPFS, sem passar o arquivo inteiro pela memória. Continua de
 * onde parou (Range) e só marca como pronto (`<nome>.ok`) depois de conferir tamanho e SHA-256.
 */
type Pedido = { nome: string; url: string; bytes: number; sha256: string };
const PEDACO = 4 << 20;

self.onmessage = async ({ data }: MessageEvent<Pedido>) => {
  try {
    const pasta = await (await navigator.storage.getDirectory()).getDirectoryHandle("modelos", { create: true });
    const arquivo = await (await pasta.getFileHandle(data.nome, { create: true })).createSyncAccessHandle();
    try {
      let feito = arquivo.getSize();
      if (feito > data.bytes) { arquivo.truncate(0); feito = 0; }
      const soma = new Sha256();
      const bloco = new Uint8Array(PEDACO);
      for (let em = 0; em < feito;) {
        const lidos = arquivo.read(bloco.subarray(0, Math.min(PEDACO, feito - em)), { at: em });
        if (!lidos) throw new Error("O navegador não leu o modelo guardado.");
        soma.somar(bloco.subarray(0, lidos));
        em += lidos;
      }
      let avisado = 0;
      for (let tentativa = 0; feito < data.bytes; tentativa += 1) {
        try {
          const resposta = await fetch(data.url, feito ? { headers: { Range: `bytes=${feito}-` } } : undefined);
          if (!resposta.body || (feito ? resposta.status !== 206 : !resposta.ok)) throw new Error(`O servidor respondeu ${resposta.status}.`);
          const leitor = resposta.body.getReader();
          for (;;) {
            const { value, done } = await leitor.read();
            if (done) break;
            if (feito + value.length > data.bytes) { await leitor.cancel(); arquivo.truncate(0); throw new RangeError("O modelo baixado é maior que o esperado."); }
            arquivo.write(value, { at: feito });
            soma.somar(value);
            feito += value.length;
            tentativa = 0;
            if (feito - avisado > PEDACO) { avisado = feito; self.postMessage({ feito }); }
          }
        } catch (erro) {
          if (erro instanceof DOMException && erro.name === "QuotaExceededError") throw new Error("Não há espaço livre no navegador para guardar o modelo.");
          if (erro instanceof RangeError || tentativa >= 4) throw erro;
          await new Promise((resolver) => setTimeout(resolver, 1500 * (tentativa + 1)));
        }
      }
      arquivo.flush();
      if (soma.fim() !== data.sha256) { arquivo.truncate(0); throw new Error("O modelo baixado não confere e foi descartado. Tente de novo."); }
    } finally { arquivo.close(); }
    await pasta.getFileHandle(`${data.nome}.ok`, { create: true });
    self.postMessage({ pronto: true });
  } catch (erro) {
    self.postMessage({ erro: erro instanceof Error ? erro.message : "O download parou." });
  }
};

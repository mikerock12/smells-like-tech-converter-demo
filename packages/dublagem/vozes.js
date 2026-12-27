/* Vozes prontas da dublagem (Supertonic 3 e, em chinês, o Kokoro). Texto e som ficam neste worker. */
/* global createOfflineTts */
let motor;
let taxa = 0;
let ultima = '';
// O motor confere a extensão de alguns arquivos.
const EXTENSAO = { supertonic_unicode_indexer: '.bin', supertonic_voice: '.bin', supertonic_tts: '.json', kokoro_lexicon_us_en: '.txt', kokoro_lexicon_zh: '.txt', kokoro_phone_zh: '.fst', kokoro_date_zh: '.fst', kokoro_number_zh: '.fst' };

function gravar(nome, bytes) {
  const partes = nome.split('/');
  let pai = '/';
  for (const parte of partes.slice(0, -1)) {
    self.Module.FS_createPath(pai, parte, true, true);
    pai += parte + '/';
  }
  self.Module.FS_createDataFile(pai, partes.at(-1), new Uint8Array(bytes), true, false, true);
}

async function preparar({ chines, arquivos }) {
  const pronto = new Promise((resolver, rejeitar) => {
    self.Module = { onRuntimeInitialized: resolver, onAbort: rejeitar, locateFile: (nome) => '/motores/kokoro/' + nome, print: () => {}, printErr: (linha) => { ultima = String(linha).slice(0, 400); } };
  });
  importScripts('/motores/kokoro/sherpa-onnx-tts.js', '/motores/kokoro/sherpa-onnx-wasm-main-tts.js');
  await pronto;
  for (const [nome, bytes] of arquivos) gravar(nome + (EXTENSAO[nome] ?? ''), bytes);
  const modelo = chines
    ? { offlineTtsKokoroModelConfig: { model: '/model.onnx', voices: '/voices.bin', tokens: '/tokens.txt', dataDir: '/espeak-ng-data', lexicon: '/kokoro_lexicon_us_en.txt,/kokoro_lexicon_zh.txt' } }
    : { offlineTtsSupertonicModelConfig: { durationPredictor: '/supertonic_duration_predictor', textEncoder: '/supertonic_text_encoder', vectorEstimator: '/supertonic_vector_estimator',
        vocoder: '/supertonic_vocoder', ttsJson: '/supertonic_tts.json', unicodeIndexer: '/supertonic_unicode_indexer.bin', voiceStyle: '/supertonic_voice.bin' } };
  motor = createOfflineTts(self.Module, {
    offlineTtsModelConfig: { ...modelo, numThreads: 1, debug: 0, provider: 'cpu' },
    ruleFsts: chines ? '/kokoro_phone_zh.fst,/kokoro_date_zh.fst,/kokoro_number_zh.fst' : '',
    maxNumSentences: 1,
  });
  taxa = motor.sampleRate;
  if (!motor.handle || !(taxa > 0)) throw new Error('As vozes prontas não puderam ser abertas.');
}

self.onmessage = async ({ data }) => {
  try {
    if (data.tipo === 'preparar') {
      await preparar(data);
      self.postMessage({ tipo: 'pronto' });
      return;
    }
    const som = motor.generateWithConfig(data.texto, { sid: data.voz, speed: data.ritmo, numSteps: data.passos, silenceScale: 0.2, extra: { lang: data.idioma } });
    self.postMessage({ tipo: 'som', pcm: som.samples, taxa: som.sampleRate }, [som.samples.buffer]);
  } catch (erro) {
    self.postMessage({ tipo: 'erro', mensagem: `${erro instanceof Error ? erro.message : `A voz pronta falhou: ${erro?.name ? `${erro.name} ${erro.errno ?? erro.status ?? ""}` : String(erro).slice(0, 200)}`}${ultima ? ` (${ultima})` : ''}` });
  }
};

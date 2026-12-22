const maxInput = 16 * 1024 * 1024;
const maxOutput = 512 * 1024;
const wasm = "/motores/player/slt_player_document.wasm";

interface DocumentWasm extends WebAssembly.Exports {
  memory: WebAssembly.Memory;
  slt_player_abi(): number;
  slt_player_document_alloc(bytes: number): number;
  slt_player_document_free(address: number, bytes: number): void;
  slt_player_document_open(address: number, bytes: number): number;
  slt_player_document_bytes(document: number): number;
  slt_player_document_length(document: number): number;
  slt_player_document_drop(document: number): void;
}

async function openDocument(file: Blob) {
  if (!file.size || file.size > maxInput) throw new RangeError("Documento fora do limite.");
  const [bytes, response] = await Promise.all([file.arrayBuffer(), fetch(wasm)]);
  if (!response.ok) throw new Error("Leitor do Player indisponível.");
  const { instance } = await WebAssembly.instantiate(await response.arrayBuffer());
  const engine = instance.exports as DocumentWasm;
  if (engine.slt_player_abi() !== 1) throw new Error("ABI do Player incompatível.");
  const address = engine.slt_player_document_alloc(bytes.byteLength);
  if (!address) throw new Error("Memória insuficiente para a prévia.");
  let handle: number;
  try {
    new Uint8Array(engine.memory.buffer, address, bytes.byteLength).set(new Uint8Array(bytes));
    handle = engine.slt_player_document_open(address, bytes.byteLength);
  } finally {
    engine.slt_player_document_free(address, bytes.byteLength);
  }
  if (!handle) throw new Error("Documento inválido ou incompatível.");
  try {
    const length = engine.slt_player_document_length(handle);
    if (length <= 0 || length > maxOutput) throw new RangeError("Prévia fora do limite.");
    return new TextDecoder("utf-8", { fatal: true }).decode(new Uint8Array(
      engine.memory.buffer, engine.slt_player_document_bytes(handle), length,
    ));
  } finally {
    engine.slt_player_document_drop(handle);
  }
}

self.onmessage = async (event: MessageEvent<Blob>) => {
  try {
    self.postMessage({ text: await openDocument(event.data) });
  } catch {
    self.postMessage({ error: true });
  }
};

import catalogo from "@/packages/converter-core/idiomas/player.json";

import { base64DeBytes, bytesDeBase64 } from "./arquivos";
import { montarEditor, type ArquivoAberto, type PonteDoEditor } from "./editor";

/**
 * Entrada do editor de documentos dentro dos apps. O Windows o carrega numa WebView2 e conversa
 * por chrome.webview.postMessage; o Android, numa WebView com a interface "SltDocumentos". Os
 * arquivos passam em base64 e as respostas voltam por número de pedido.
 */
type Mensagem = { tipo: string; id?: number; ok?: boolean; erro?: string; nome?: string; dados?: string; texto?: string; idioma?: string };

type InterfaceAndroid = {
  enviar(json: string): void;
  arquivoInicial(): string;
  idioma(): string;
};

const janela = window as unknown as {
  SltDocumentos?: InterfaceAndroid;
  chrome?: { webview?: { postMessage(m: unknown): void; addEventListener(t: "message", f: (e: { data: unknown }) => void): void } };
  sltDocumentoResposta?: (json: string) => void;
};

const esperando = new Map<number, (m: Mensagem) => void>();
let proximo = 1;
const aoAbrir: { agora?: (a: ArquivoAberto) => void } = {};

function enviar(m: Mensagem) {
  if (janela.SltDocumentos) janela.SltDocumentos.enviar(JSON.stringify(m));
  else janela.chrome?.webview?.postMessage(m);
}

function pedir(m: Mensagem): Promise<Mensagem> {
  const id = proximo++;
  return new Promise((resolver) => { esperando.set(id, resolver); enviar({ ...m, id }); });
}

function receber(m: Mensagem) {
  if (m.tipo === "abrir" && m.dados !== undefined && m.nome) {
    aoAbrir.agora?.({ nome: m.nome, bytes: bytesDeBase64(m.dados), texto: m.texto });
    return;
  }
  if (m.id !== undefined) {
    const f = esperando.get(m.id);
    esperando.delete(m.id);
    f?.(m);
  }
}

janela.sltDocumentoResposta = (json) => receber(JSON.parse(json) as Mensagem);
janela.chrome?.webview?.addEventListener("message", (e) => receber((typeof e.data === "string" ? JSON.parse(e.data) : e.data) as Mensagem));

const idioma = janela.SltDocumentos?.idioma() || new URLSearchParams(location.search).get("idioma") || "pt-BR";
const mensagens = (catalogo as Record<string, Record<string, string>>)[idioma] ?? {};
const traduz = (s: string) => mensagens[s] ?? s;
document.documentElement.lang = idioma;
if (idioma === "ar") document.documentElement.dir = "rtl";
document.title = traduz("Editor de documentos");

const ponte: PonteDoEditor = {
  async salvar(nome, tipo, bytes) {
    const r = await pedir({ tipo: "salvar", nome, texto: tipo, dados: base64DeBytes(bytes) });
    if (r.erro === "cancelado") throw new DOMException("cancelado", "AbortError");
    if (!r.ok) throw new Error(r.erro || traduz("Não deu para salvar o arquivo."));
  },
  async abrir() {
    const r = await pedir({ tipo: "escolher" });
    if (!r.ok || r.dados === undefined || !r.nome) return null;
    return { nome: r.nome, bytes: bytesDeBase64(r.dados), texto: r.texto };
  },
  // O Android não imprime pela WebView: o app abre o serviço de impressão (que salva em PDF).
  imprimir: janela.SltDocumentos ? (html, titulo) => enviar({ tipo: "imprimir", texto: html, nome: titulo }) : undefined,
  aoMudar: (sujo) => enviar({ tipo: "mudou", ok: sujo }),
};

let inicial: ArquivoAberto | undefined;
const doAndroid = janela.SltDocumentos?.arquivoInicial();
if (doAndroid) {
  const m = JSON.parse(doAndroid) as Mensagem;
  if (m.nome && m.dados !== undefined) inicial = { nome: m.nome, bytes: bytesDeBase64(m.dados), texto: m.texto };
}

const raiz = document.getElementById("editor")!;
const controle = montarEditor(raiz, { ponte, traduz, arquivo: inicial });
aoAbrir.agora = (a) => controle.abrir(a);
// O Windows manda o arquivo depois que a página avisa que está pronta.
enviar({ tipo: "pronto" });

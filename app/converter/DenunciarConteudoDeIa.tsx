"use client";

import { useState } from "react";

import { Texto, useTexto } from "@/app/IdiomaDoSite";

const MOTIVOS = [["ofensivo", "Ofensivo ou discurso de ódio"], ["sexual", "Conteúdo sexual"], ["voz", "Imita a voz de alguém sem autorização"], ["golpe", "Golpe ou informação falsa"], ["outro", "Outro problema"]] as const;

/** Denúncia de voz ou fala criada por IA, sem sair da página. Igual nos três apps. */
export default function DenunciarConteudoDeIa({ modelo, idioma }: { modelo: string; idioma: string }) {
  const t = useTexto();
  const [motivo, setMotivo] = useState<string>(MOTIVOS[0][0]);
  const [estado, setEstado] = useState<"" | "enviando" | "enviada" | "falhou">("");
  const enviar = async () => {
    setEstado("enviando");
    const resposta = await fetch("/api/denuncia-ia", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ motivo, app: "site", versao: "1", modelo, idioma }) }).catch(() => null);
    setEstado(resposta?.ok ? "enviada" : "falhou");
  };
  return (
    <details>
      <summary><Texto mensagem="Denunciar conteúdo criado por IA" /></summary>
      <label className="field"><span className="field__label"><Texto mensagem="O que há de errado com a voz ou a fala criada?" /></span>
        <select value={motivo} onChange={(e) => { setMotivo(e.target.value); setEstado(""); }}>{MOTIVOS.map(([id, nome]) => <option key={id} value={id}>{t(nome)}</option>)}</select></label>
      <p><small><Texto mensagem="Vai só o motivo, a versão do app, a qualidade escolhida e o idioma. Nenhum arquivo, texto ou identificação é enviado." /></small></p>
      <button type="button" className="button button--ghost" disabled={estado === "enviando" || estado === "enviada"} onClick={() => void enviar()}><Texto mensagem="Enviar denúncia" /></button>
      <p role="status">{estado === "enviada" ? <Texto mensagem="Denúncia enviada. Vamos analisar. Para contar mais, escreva para converter@smellsliketech.com.br." /> : estado === "falhou" ? <Texto mensagem="Não foi possível enviar agora. Confira a internet e tente de novo." /> : null}</p>
    </details>
  );
}

"use client";

import { Texto, AtributosTraduzidos, useTexto } from "@/app/IdiomaDoSite";
import { useMemo, useState } from "react";

import { buscarFerramentas, FERRAMENTAS, rotulo } from "@/packages/converter-core/catalogo.mjs";

const normalizar = (s: string) => s.trim().normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase();

/** Caixa de busca do hub: filtra na hora, sem servidor, pelo catálogo inteiro. */
export default function BuscaDeFerramentas() {
  const [consulta, setConsulta] = useState("");
  const traduzir = useTexto();
  const resultados = useMemo(() => {
    const chave = normalizar(consulta);
    if (!chave) return [];
    const peloId = new Map(buscarFerramentas(consulta).map((f) => [f.id, f]));
    for (const f of FERRAMENTAS) {
      const titulo = traduzir(f.titulo);
      if (titulo !== f.titulo && normalizar(titulo).includes(chave)) peloId.set(f.id, f);
    }
    return [...peloId.values()].slice(0, 8);
  }, [consulta, traduzir]);

  return (
    <div className="busca">
      <label className="busca__campo">
        <span className="sr-only"><Texto mensagem={"Buscar ferramenta"} /></span>
        <AtributosTraduzidos atributos={["placeholder"]}><input
          type="search"
          value={consulta}
          onChange={(evento) => setConsulta(evento.target.value)}
          placeholder="O que você precisa fazer? Ex.: mp4 para mp3, juntar pdf, comprimir vídeo…"
          autoComplete="off"
        /></AtributosTraduzidos>
      </label>
      {consulta.trim() && (
        <ul className="busca__resultados" aria-live="polite">
          {resultados.length === 0 && <li className="busca__vazio"><Texto mensagem={"Nada com esse nome. Abra a oficina e solte o arquivo: ela mostra o que dá para fazer."} /></li>}
          {resultados.map((ferramenta) => (
            <li key={ferramenta.id}>
              <a href={`/converter/${ferramenta.slug}`}>
                <strong><Texto mensagem={ferramenta.titulo} /></strong>
                <small>
                  {(ferramenta.navegador ? <Texto mensagem={"no navegador"} /> : <Texto mensagem={"pelo plugin"} />)}<Texto mensagem={" · sai em "} />{ferramenta.saidas.map((saida) => rotulo(saida)).join(", ")}
                </small>
              </a>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

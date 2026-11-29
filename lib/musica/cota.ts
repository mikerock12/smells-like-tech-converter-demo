"use client";

import { conferirCriacaoMusical, semanaDeSaoPaulo } from "@/packages/converter-core/musica-plano.mjs";
import { abrirBanco, agoraQueNaoVolta, chavesDeUso, gravar, observarNoServidor } from "@/lib/plano/contadores";

function semanaAtual(): string {
  return semanaDeSaoPaulo(new Date(agoraQueNaoVolta()));
}

/** Reabrir o mesmo projeto mantém o mesmo identificador e não consome outra criação. */
export async function registrarCriacao(plano: "gratis" | "pro", projetoId: string) {
  await abrirBanco();
  const semana = semanaAtual();
  const prefixo = `slt.uso.musica-projetos.${semana}.`;
  const ids = new Set(chavesDeUso(prefixo).map((chave) => chave.slice(prefixo.length)));
  try {
    const legados: unknown = JSON.parse(localStorage.getItem(`slt.uso.musica.${semana}`) ?? "[]");
    if (Array.isArray(legados)) {
      for (const id of legados) {
        if (typeof id !== "string" || ids.has(id)) continue;
        gravar(prefixo + id, 1);
        ids.add(id);
      }
    }
  } catch {
    // As criações do IndexedDB continuam disponíveis.
  }
  const bloqueio = conferirCriacaoMusical(plano, { projetoId, criadosNaSemana: [...ids] });
  if (!bloqueio && !ids.has(projetoId)) {
    gravar(prefixo + projetoId, 1);
    if (plano === "gratis") observarNoServidor("musica", 1);
  }
  return bloqueio;
}

/**
 * Recalcula o "esperado" dos casos do estúdio (packages/converter-core/estudio-casos) a
 * partir da implementação de referência em JS. Rode depois de mudar uma regra de propósito
 * e revise o diff: o C# (Windows/plugin) e o Kotlin (Android) leem os mesmos arquivos e têm
 * de chegar ao mesmo resultado.
 *
 *   node scripts/estudio-casos.mjs
 */
import { readdir, readFile, writeFile } from "node:fs/promises";
import { esperadoDoCaso } from "../packages/converter-core/estudio-casos.mjs";

const pasta = new URL("../packages/converter-core/estudio-casos/", import.meta.url);
for (const nome of (await readdir(pasta)).filter((n) => n.endsWith(".json")).sort()) {
  const arquivo = new URL(nome, pasta);
  const caso = JSON.parse(await readFile(arquivo, "utf8"));
  caso.esperado = esperadoDoCaso(caso);
  await writeFile(arquivo, `${JSON.stringify(caso, null, 2)}\n`);
  console.log(`✓ ${nome}`);
}

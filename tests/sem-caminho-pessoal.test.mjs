import assert from "node:assert/strict";
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { arquivosComCaminhoPessoal } from "../scripts/sem-caminho-pessoal.mjs";

test("os motores do Player não levam a pasta de quem compilou", () => {
  const pasta = new URL("../public/motores/player/", import.meta.url);
  for (const nome of readdirSync(pasta).filter(n => n.endsWith(".wasm"))) {
    const texto = readFileSync(new URL(nome, pasta)).toString("latin1");
    assert.doesNotMatch(texto, /[\\/](Users|home)[\\/][^\\/]+[\\/]\.cargo/i, nome);
  }
});

test("a conferência acha a pasta do usuário em UTF-8 e UTF-16", () => {
  const pasta = mkdtempSync(join(tmpdir(), "slt-caminho-"));
  try {
    writeFileSync(join(pasta, "limpo.dll"), "cargo/registry/src");
    assert.deepEqual(arquivosComCaminhoPessoal(pasta), []);
    writeFileSync(join(pasta, "a.dll"), `x${homedir()}/.cargo`);
    writeFileSync(join(pasta, "b.dll"), Buffer.from(`${homedir()}/.cargo`, "utf16le"));
    assert.deepEqual(arquivosComCaminhoPessoal(pasta), [join(pasta, "a.dll"), join(pasta, "b.dll")]);
  } finally { rmSync(pasta, { recursive: true, force: true }); }
});

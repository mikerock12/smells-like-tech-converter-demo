import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { copyFileSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { conferirSemCaminhoPessoal } from "../sem-caminho-pessoal.mjs";

const root = fileURLToPath(new URL("../../", import.meta.url));
const source = join(root, "native", "slt-player");
const [platform, directory, ndk] = process.argv.slice(2);

// O Rust grava nas bibliotecas o caminho das dependências, com o nome do usuário do PC. A troca
// deixa só "cargo/registry/…". A variável codificada aceita espaços e vale mais que RUSTFLAGS.
const cargoHome = process.env.CARGO_HOME || join(homedir(), ".cargo");
const semCaminhoPessoal = [`--remap-path-prefix=${cargoHome}=cargo`];

function build(target, filename, destination, flags = [], features = []) {
  const env = { ...process.env, CARGO_ENCODED_RUSTFLAGS: [...semCaminhoPessoal, ...flags].join("\x1f") };
  const run = spawnSync("cargo", ["build", "--locked", "--release", "--target", target, ...features], { cwd: source, env, stdio: "inherit" });
  if (run.status !== 0) throw run.error ?? new Error(`Falha ao compilar o Player para ${target}`);
  mkdirSync(dirname(destination), { recursive: true });
  copyFileSync(join(source, "target", target, "release", filename), destination);
  conferirSemCaminhoPessoal(destination);
}

if (platform === "web") {
  const destination = resolve(directory ?? join(root, "public/motores/player/slt_player.wasm"));
  build("wasm32-unknown-unknown", "slt_player.wasm", destination);
  build("wasm32-unknown-unknown", "slt_player.wasm", join(dirname(destination), "slt_player_document.wasm"), [], ["--features", "documents"]);
  build("wasm32-unknown-unknown", "slt_player.wasm", join(dirname(destination), "slt_player_text.wasm"), [], ["--features", "text-tools"]);
  if (!directory) {
    const versao = createHash("sha256").update(readFileSync(join(root, "public/motores/player/slt_player_text.wasm"))).digest("hex").slice(0, 16);
    const codigo = join(root, "lib/player/text-tools.ts");
    writeFileSync(codigo, readFileSync(codigo, "utf8").replace(/slt_player_text\.wasm\?v=[0-9a-f]+/, `slt_player_text.wasm?v=${versao}`));
  }
} else if (platform === "windows" && directory) {
  build("x86_64-pc-windows-msvc", "slt_player.dll", resolve(directory, "slt_player.dll"), [], ["--features", "documents,text-tools"]);
} else if (platform === "android" && directory && ndk) {
  const prebuilt = join(ndk, "toolchains", "llvm", "prebuilt");
  const host = { win32: "windows-x86_64", darwin: "darwin-x86_64", linux: "linux-x86_64" }[process.platform];
  if (!host || !readdirSync(prebuilt).includes(host)) throw new Error("Toolchain do NDK não encontrada");
  const linker = join(prebuilt, host, "bin", process.platform === "win32" ? "clang.exe" : "clang");
  for (const [abi, target, triple] of [
    ["arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"],
    ["armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"],
    ["x86_64", "x86_64-linux-android", "x86_64-linux-android"],
  ]) {
    build(target, "libslt_player.so", resolve(directory, abi, "libslt_player.so"), [
      "-C", `linker=${linker}`, "-C", `link-arg=--target=${triple}28`, "-C", "link-arg=-Wl,-z,max-page-size=16384",
    ], ["--features", "documents,text-tools"]);
  }
} else {
  throw new Error("Uso: build.mjs web [arquivo] | windows <diretório> | android <diretório> <ndk>");
}

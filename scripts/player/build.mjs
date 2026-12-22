import { spawnSync } from "node:child_process";
import { copyFileSync, mkdirSync, readdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const source = join(root, "native", "slt-player");
const [platform, directory, ndk] = process.argv.slice(2);

function build(target, filename, destination, env = process.env, features = []) {
  const run = spawnSync("cargo", ["build", "--locked", "--release", "--target", target, ...features], { cwd: source, env, stdio: "inherit" });
  if (run.status !== 0) throw run.error ?? new Error(`Falha ao compilar o Player para ${target}`);
  mkdirSync(dirname(destination), { recursive: true });
  copyFileSync(join(source, "target", target, "release", filename), destination);
}

if (platform === "web") {
  const destination = resolve(directory ?? join(root, "public/motores/player/slt_player.wasm"));
  build("wasm32-unknown-unknown", "slt_player.wasm", destination);
  build("wasm32-unknown-unknown", "slt_player.wasm", join(dirname(destination), "slt_player_document.wasm"), process.env, ["--features", "documents"]);
  build("wasm32-unknown-unknown", "slt_player.wasm", join(dirname(destination), "slt_player_text.wasm"), process.env, ["--features", "text-tools"]);
} else if (platform === "windows" && directory) {
  build("x86_64-pc-windows-msvc", "slt_player.dll", resolve(directory, "slt_player.dll"), process.env, ["--features", "documents,text-tools"]);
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
    const key = `CARGO_TARGET_${target.toUpperCase().replaceAll("-", "_")}`;
    build(target, "libslt_player.so", resolve(directory, abi, "libslt_player.so"), {
      ...process.env,
      [`${key}_LINKER`]: linker,
      [`${key}_RUSTFLAGS`]: `-C link-arg=--target=${triple}28 -C link-arg=-Wl,-z,max-page-size=16384`,
    }, ["--features", "documents,text-tools"]);
  }
} else {
  throw new Error("Uso: build.mjs web [arquivo] | windows <diretório> | android <diretório> <ndk>");
}

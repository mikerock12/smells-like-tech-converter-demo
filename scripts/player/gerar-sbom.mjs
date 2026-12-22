/** Gera o inventário CycloneDX 1.5 dos binários de distribuição e do núcleo do Player. */
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const root = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, "$1")), "../..");
const outDir = path.join(root, "build", "player", "sbom");
fs.mkdirSync(outDir, { recursive: true });

function sha256IfExists(filePath) {
  if (!fs.existsSync(filePath)) return null;
  const hash = crypto.createHash("sha256");
  hash.update(fs.readFileSync(filePath));
  return { hash: hash.digest("hex"), sizeBytes: fs.statSync(filePath).size };
}

function parseCargoLock(lockPath, includeAndroidJni) {
  const raw = fs.readFileSync(lockPath, "utf8");
  const blocks = raw.split(/\r?\n\[\[package\]\]\r?\n/).slice(1);
  const packages = [];
  for (const block of blocks) {
    const name = block.match(/^name\s*=\s*"([^"]+)"/m)?.[1];
    const version = block.match(/^version\s*=\s*"([^"]+)"/m)?.[1];
    const source = block.match(/^source\s*=\s*"([^"]+)"/m)?.[1] ?? null;
    const checksum = block.match(/^checksum\s*=\s*"([^"]+)"/m)?.[1] ?? null;
    if (!name || !version) continue;
    if (name === "slt-player") continue;
    if (!includeAndroidJni && (name === "jni" || name === "jni-sys" || name === "cesu8" || name === "combine")) continue;
    const comp = {
      type: "library",
      name,
      version,
      purl: `pkg:cargo/${name}@${version}`,
    };
    if (checksum) comp.hashes = [{ alg: "SHA-256", content: checksum }];
    if (source) comp.externalReferences = [{ type: "distribution", url: source }];
    packages.push(comp);
  }
  return packages.sort((a, b) => a.name.localeCompare(b.name) || a.version.localeCompare(b.version));
}

function parseNpmLock(lockPath) {
  const data = JSON.parse(fs.readFileSync(lockPath, "utf8"));
  const seen = new Map();
  for (const [pkgPath, meta] of Object.entries(data.packages ?? {})) {
    if (!pkgPath || !pkgPath.startsWith("node_modules/")) continue;
    if (meta.dev) continue;
    const name = meta.name ?? pkgPath.replace(/^.*node_modules\//, "");
    const version = meta.version;
    if (!name || !version) continue;
    const key = `${name}@${version}`;
    if (seen.has(key)) continue;
    const comp = {
      type: "library",
      name,
      version,
      purl: `pkg:npm/${name.startsWith("@") ? name.replace("@", "%40") : name}@${version}`,
    };
    if (meta.license) comp.licenses = [{ license: { id: String(meta.license) } }];
    seen.set(key, comp);
  }
  return [...seen.values()].sort((a, b) => a.name.localeCompare(b.name));
}

function parseNugetAssets(assetsPath) {
  if (!fs.existsSync(assetsPath)) return [];
  const data = JSON.parse(fs.readFileSync(assetsPath, "utf8"));
  const comps = [];
  for (const [key, info] of Object.entries(data.libraries ?? {})) {
    if (info.type !== "package") continue;
    const [name, version] = key.split("/");
    if (!name || !version) continue;
    const comp = {
      type: "library",
      name,
      version,
      purl: `pkg:nuget/${name}@${version}`,
    };
    if (info.sha512) {
      comp.hashes = [{ alg: "SHA-512", content: Buffer.from(info.sha512, "base64").toString("hex") }];
    }
    comps.push(comp);
  }
  return comps.sort((a, b) => a.name.localeCompare(b.name));
}

function readTextAuto(filePath) {
  const buf = fs.readFileSync(filePath);
  if (buf.length >= 2 && buf[0] === 0xff && buf[1] === 0xfe) {
    return buf.slice(2).toString("utf16le");
  }
  return buf.toString("utf8");
}

function parseGradleDeps(depsLogPath) {
  if (!fs.existsSync(depsLogPath)) return [];
  const raw = readTextAuto(depsLogPath);
  const seen = new Map();
  const re = /[+\\]---\s+([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([^\s(]+)(?:\s+->\s+([^\s(]+))?/g;
  for (const match of raw.matchAll(re)) {
    const group = match[1];
    const artifact = match[2];
    const resolved = (match[4] ?? match[3]).replace(/\(\*\)$/, "");
    if (!resolved || resolved === "(*)") continue;
    const key = `${group}:${artifact}:${resolved}`;
    if (seen.has(key)) continue;
    seen.set(key, {
      type: "library",
      group,
      name: artifact,
      version: resolved,
      purl: `pkg:maven/${group}/${artifact}@${resolved}`,
    });
  }
  return [...seen.values()].sort((a, b) => `${a.group}:${a.name}`.localeCompare(`${b.group}:${b.name}`));
}

function makeBom({ componentName, componentType, binaryRelPath, version, properties = [], components = [] }) {
  const absPath = binaryRelPath ? path.join(root, binaryRelPath) : null;
  const fileInfo = absPath ? sha256IfExists(absPath) : null;
  const mainComp = {
    type: componentType,
    name: componentName,
    version,
    licenses: [{ license: { id: "GPL-3.0-or-later" } }],
    properties: [
      ...(binaryRelPath ? [{ name: "slt:artifactPath", value: binaryRelPath.replace(/\\/g, "/") }] : []),
      ...(fileInfo ? [{ name: "slt:artifactSizeBytes", value: String(fileInfo.sizeBytes) }] : []),
      ...properties,
    ],
  };
  if (fileInfo) {
    mainComp.hashes = [{ alg: "SHA-256", content: fileInfo.hash }];
  }
  return {
    bomFormat: "CycloneDX",
    specVersion: "1.5",
    serialNumber: `urn:uuid:${crypto.randomUUID()}`,
    version: 1,
    metadata: {
      timestamp: new Date().toISOString(),
      tools: [{ vendor: "Smells Like Tech", name: "gerar-sbom.mjs", version: "1.0.0" }],
      component: mainComp,
    },
    components,
  };
}

const cargoLock = path.join(root, "native", "slt-player", "Cargo.lock");
const rustCommon = parseCargoLock(cargoLock, false);
const rustAndroid = parseCargoLock(cargoLock, true);
const npmRuntime = parseNpmLock(path.join(root, "package-lock.json"));
const nugetDesktop = parseNugetAssets(
  path.join(root, "desktop", "src", "SmellsLikeTech.Converter.Desktop", "obj", "project.assets.json"),
);
const gradleAndroid = parseGradleDeps(path.join(root, "build", "player", "p14-gradle-deps.log"));

const versaoWindows = fs.readFileSync(path.join(root, "desktop/Directory.Build.props"), "utf8").match(/<Version>([^<]+)</)[1];
const gradle = fs.readFileSync(path.join(root, "android/app/build.gradle.kts"), "utf8");
const versaoAndroid = gradle.match(/versionName = "([^"]+)"/)[1];
const codigo = gradle.match(/versionCode = (\d+)/)[1];
if (!gradleAndroid.length || !nugetDesktop.length) throw new Error("Faltam dependências do build de distribuição.");
const targets = [
  {
    file: "slt-player-dll.cdx.json",
    bom: makeBom({
      componentName: "slt_player.dll",
      componentType: "library",
      binaryRelPath: "desktop/artifacts/app/slt_player.dll",
      version: "0.1.0",
      properties: [{ name: "slt:target", value: "x86_64-pc-windows-msvc" }],
      components: rustCommon,
    }),
  },
  {
    file: "slt-player-wasm.cdx.json",
    bom: makeBom({
      componentName: "slt_player.wasm",
      componentType: "library",
      binaryRelPath: "public/motores/player/slt_player.wasm",
      version: "0.1.0",
      properties: [
        { name: "slt:target", value: "wasm32-unknown-unknown" },
        { name: "slt:extraWasm", value: "slt_player_document.wasm,slt_player_text.wasm" },
      ],
      components: [...rustCommon, ...npmRuntime],
    }),
  },
  ...["arm64-v8a", "armeabi-v7a", "x86_64"].map((abi) => ({
    file: `slt-player-android-${abi}.cdx.json`,
    bom: makeBom({
      componentName: `libslt_player.so (${abi})`,
      componentType: "library",
      binaryRelPath: `android/app/build/intermediates/stripped_native_libs/siteRelease/stripSiteReleaseDebugSymbols/out/lib/${abi}/libslt_player.so`,
      version: "0.1.0",
      properties: [{ name: "slt:androidAbi", value: abi }],
      components: rustAndroid,
    }),
  })),
  ...["Converter", "Plugin"].map((produto) => ({
    file: `slt-${produto.toLowerCase()}-windows-installer.cdx.json`,
    bom: makeBom({
      componentName: `SmellsLikeTech${produto} (Windows x64)`,
      componentType: "application",
      binaryRelPath: `desktop/artifacts/installer/SmellsLikeTech${produto}Setup-${versaoWindows}.exe`,
      version: versaoWindows,
      components: produto === "Converter" ? [...nugetDesktop, ...rustCommon] :
        [...parseNugetAssets(path.join(root, "desktop/src/SmellsLikeTech.Converter.Bridge/obj/project.assets.json")), ...rustCommon],
    }),
  })),
  ...[["android", "apk"], ["play", "aab"]].map(([canal, tipo]) => ({
    file: `slt-converter-android-${tipo}.cdx.json`,
    bom: makeBom({
      componentName: `SmellsLikeTechConverter (Android ${tipo})`,
      componentType: "application",
      binaryRelPath: `android/artifacts/SmellsLikeTechConverter-${canal}-${versaoAndroid}.${tipo}`,
      version: versaoAndroid,
      properties: [{ name: "slt:versionCode", value: codigo }],
      components: [...(canal === "play" ? parseGradleDeps(path.join(root, "build/player/p14-play-deps.log")) : gradleAndroid), ...rustAndroid],
    }),
  })),
  ...["document", "text"].map((modulo) => ({
    file: `slt-player-${modulo}-wasm.cdx.json`,
    bom: makeBom({
      componentName: `slt_player_${modulo}.wasm`,
      componentType: "library",
      binaryRelPath: `public/motores/player/slt_player_${modulo}.wasm`,
      version: "0.1.0",
      components: rustCommon,
    }),
  })),
];

const summary = [];
for (const { file, bom } of targets) {
  if (!bom.metadata.component.hashes?.length || !bom.components.length) throw new Error(`Inventário incompleto em ${file}`);
  const dest = path.join(outDir, file);
  fs.writeFileSync(dest, JSON.stringify(bom, null, 2) + "\n", "utf8");
  summary.push({
    file,
    component: bom.metadata.component.name,
    componentsCount: bom.components.length,
    hasHash: Boolean(bom.metadata.component.hashes?.length),
  });
}

console.log(JSON.stringify(summary, null, 2));

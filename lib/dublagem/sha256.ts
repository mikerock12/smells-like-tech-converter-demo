/** SHA-256 em partes: o do navegador só aceita o arquivo inteiro na memória, e estes passam de 1 GB. */
const K = new Uint32Array(64);
const INICIO = new Uint32Array(8);
{
  let n = 0;
  for (let c = 2; n < 64; c += 1) {
    let primo = true;
    for (let d = 2; d * d <= c; d += 1) if (c % d === 0) { primo = false; break; }
    if (!primo) continue;
    const fracao = (x: number) => ((x - Math.floor(x)) * 0x100000000) >>> 0;
    if (n < 8) INICIO[n] = fracao(Math.sqrt(c));
    K[n] = fracao(Math.cbrt(c));
    n += 1;
  }
}

export class Sha256 {
  private readonly h = INICIO.slice();
  private readonly w = new Int32Array(64);
  private readonly resto = new Uint8Array(64);
  private sobra = 0;
  private total = 0;

  somar(dados: Uint8Array) {
    this.total += dados.length;
    let de = 0;
    if (this.sobra) {
      de = Math.min(64 - this.sobra, dados.length);
      this.resto.set(dados.subarray(0, de), this.sobra);
      this.sobra += de;
      if (this.sobra < 64) return;
      this.bloco(this.resto, 0);
      this.sobra = 0;
    }
    for (; de + 64 <= dados.length; de += 64) this.bloco(dados, de);
    this.resto.set(dados.subarray(de), 0);
    this.sobra = dados.length - de;
  }

  private bloco(b: Uint8Array, p: number) {
    const { w, h } = this;
    for (let i = 0; i < 16; i += 1, p += 4) w[i] = (b[p] << 24) | (b[p + 1] << 16) | (b[p + 2] << 8) | b[p + 3];
    for (let i = 16; i < 64; i += 1) {
      const x = w[i - 15], y = w[i - 2];
      const s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
      const s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) | 0;
    }
    let a = h[0] | 0, c1 = h[1] | 0, c2 = h[2] | 0, d = h[3] | 0, e = h[4] | 0, f = h[5] | 0, g = h[6] | 0, k = h[7] | 0;
    for (let i = 0; i < 64; i += 1) {
      const t1 = (k + (((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7))) + ((e & f) ^ (~e & g)) + K[i] + w[i]) | 0;
      const t2 = ((((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10))) + ((a & c1) ^ (a & c2) ^ (c1 & c2))) | 0;
      k = g; g = f; f = e; e = (d + t1) | 0; d = c2; c2 = c1; c1 = a; a = (t1 + t2) | 0;
    }
    h[0] += a; h[1] += c1; h[2] += c2; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += k;
  }

  fim(): string {
    const bits = this.total * 8;
    const cauda = new Uint8Array(((this.sobra < 56 ? 56 : 120) - this.sobra) + 8);
    cauda[0] = 0x80;
    const v = new DataView(cauda.buffer);
    v.setUint32(cauda.length - 8, Math.floor(bits / 0x100000000));
    v.setUint32(cauda.length - 4, bits >>> 0);
    this.somar(cauda);
    return [...this.h].map((x) => x.toString(16).padStart(8, "0")).join("");
  }
}

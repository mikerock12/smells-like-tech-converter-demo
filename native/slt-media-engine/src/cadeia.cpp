// Restaurador v4 (PLANO-RESTAURADOR.md, seções 4, 6 e 7): a cadeia que trabalha sobre o
// arquivo inteiro, na ordem fixa
//
//   DC/passa-altas 30 Hz → zumbido → recorte → ruído → [Apollo, no cliente] → autoEQ →
//   exciter → loudness (BS.1770) e limitador de pico verdadeiro.
//
// São três chamadas da ABI 1.5: a medição (o que o planejador v4 precisa saber), a etapa
// anterior ao Apollo e a posterior. O Apollo roda no cliente (ONNX) entre as duas, porque
// ele recria os agudos de tudo o que entra: ruído e zumbido saem antes, e o equilíbrio
// tonal e o volume vêm depois, quando a banda nova já existe.
//
// A cadeia inteira só mexe no que o diagnóstico pediu: cada etapa fica desligada em zero.
// Nada aqui é IA, e o que um microfone ruim nunca captou não volta.
#include "nucleo.h"

namespace slt {
namespace {

constexpr double QUASE_ZERO = 1e-20;
double dbDePotencia(double p) { return p > QUASE_ZERO ? 10.0 * logaritmo10(p) : -200.0; }
double dbDeAmplitude(double a) { return a > QUASE_ZERO ? 20.0 * logaritmo10(a) : -200.0; }
uint32_t potenciaDeDoisAte(uint32_t n) {
    uint32_t p = 1;
    while (p < n && p < (1u << 30)) p <<= 1;
    return p;
}

/** Os terços de oitava do autoEQ e a curva-alvo (packages/converter-core/restaurador-curva.json). */
constexpr uint32_t TERCOS = 25;
constexpr double TERCOS_HZ[TERCOS] = {63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000,
                                      2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000};
constexpr double ALVO_DB[TERCOS] = {13.3, 14.5, 8.5, 11.6, 9.5, 9.8, 10.8, 7.2, 8.4, 6.7, 5.2, 2.0, -1.7,
                                    -1.8, -4.6, -6.1, -6.8, -11.5, -15.6, -17.4, -20.1, -24.2, -28.2, -37.1, -43.5};

/** Leitura planar (mono: direito nulo) como média dos canais. */
inline double mono(const float* e, const float* d, size_t i) {
    return d != nullptr ? 0.5 * (static_cast<double>(e[i]) + d[i]) : static_cast<double>(e[i]);
}

/* ------------------------------------------------------------------ espectro médio (Welch) */

/**
 * Densidade espectral média (potência por banda da FFT) do sinal mono, com Hann e passo
 * de meia janela, ignorando quadros abaixo de −50 dBFS (silêncio não pesa no timbre).
 * `maximoDeQuadros` limita o custo: os quadros são escolhidos espalhados pelo arquivo.
 */
bool espectroMedio(const float* e, const float* d, size_t n, uint32_t janela, uint32_t maximoDeQuadros, Vetor<double>& saida) {
    if (!saida.criar(janela / 2 + 1)) return false;
    if (n < janela) return true;
    Fft fft;
    Vetor<double> re, im, w;
    if (!fft.criar(janela) || !re.criar(janela) || !im.criar(janela) || !w.criar(janela)) { fft.soltar(); return false; }
    for (uint32_t i = 0; i < janela; ++i) w[i] = 0.5 - 0.5 * cosseno(2 * PI * i / janela);
    const size_t passo = janela / 2;
    const size_t total = (n - janela) / passo + 1;
    const size_t salto = total > maximoDeQuadros ? (total + maximoDeQuadros - 1) / maximoDeQuadros : 1;
    const double silencio = potencia(10.0, -50.0 / 10.0);
    size_t usados = 0;
    for (size_t q = 0; q < total; q += salto) {
        const size_t inicio = q * passo;
        double energia = 0;
        for (uint32_t i = 0; i < janela; ++i) {
            const double x = mono(e, d, inicio + i);
            energia += x * x;
            re[i] = x * w[i];
            im[i] = 0;
        }
        if (energia / janela < silencio) continue;
        fft.transformar(re.dados, im.dados, -1);
        for (uint32_t b = 0; b <= janela / 2; ++b) saida[b] += re[b] * re[b] + im[b] * im[b];
        usados += 1;
    }
    if (usados > 0) for (size_t b = 0; b < saida.n; ++b) saida[b] /= static_cast<double>(usados);
    fft.soltar();
    re.soltar();
    im.soltar();
    w.soltar();
    return true;
}

/** Nível (dB) de cada terço: média da potência das bandas da FFT dentro dele. */
void niveisPorTerco(const Vetor<double>& psd, uint32_t janela, double taxa, double* niveis) {
    for (uint32_t t = 0; t < TERCOS; ++t) {
        const double de = TERCOS_HZ[t] * potencia(2.0, -1.0 / 6.0);
        const double ate = TERCOS_HZ[t] * potencia(2.0, 1.0 / 6.0);
        double soma = 0;
        uint32_t quantos = 0;
        for (uint32_t b = 1; b < psd.n; ++b) {
            const double f = b * taxa / janela;
            if (f >= de && f < ate) { soma += psd[b]; quantos += 1; }
        }
        niveis[t] = quantos > 0 && soma > 0 ? dbDePotencia(soma / quantos) : -200.0;
    }
}

/** Largura de banda: onde o espectro médio (suavizado) fica 50 dB abaixo do pico. */
double bandaMedida(const Vetor<double>& psd, uint32_t janela, double taxa, double* quedaNaBorda) {
    const size_t n = psd.n;
    Vetor<double> suave;
    if (!suave.criar(n)) return taxa / 2;
    const size_t raio = 4;
    for (size_t b = 0; b < n; ++b) {
        double s = 0;
        size_t c = 0;
        for (size_t k = b >= raio ? b - raio : 0; k <= b + raio && k < n; ++k) { s += psd[k]; c += 1; }
        suave[b] = s / static_cast<double>(c);
    }
    double pico = 0;
    for (size_t b = 1; b < n; ++b) if (suave[b] > pico) pico = suave[b];
    const double limiar = pico * potencia(10.0, -50.0 / 10.0);
    size_t ultima = 1;
    for (size_t b = 1; b < n; ++b) if (suave[b] > limiar) ultima = b;
    const double banda = static_cast<double>(ultima) * taxa / janela;
    // "Parede" (codec) × "rampa" (microfone, fita): quanto o espectro cai do trecho logo
    // abaixo da banda (0,8 a 0,95) até logo acima (1,05 a 1,25). O MP3 corta em parede:
    // 30 dB ou mais. Um microfone ruim desce aos poucos.
    if (quedaNaBorda != nullptr) {
        auto media = [&](double fDe, double fAte) {
            double s = 0;
            size_t c = 0;
            for (size_t b = 1; b < n; ++b) {
                const double f = static_cast<double>(b) * taxa / janela;
                if (f >= fDe && f < fAte) { s += suave[b]; c += 1; }
            }
            return c > 0 ? s / static_cast<double>(c) : 0.0;
        };
        const double abaixo = media(0.8 * banda, 0.95 * banda);
        const double acima = media(1.05 * banda, limitar(1.25 * banda, 1.06 * banda, taxa / 2));
        *quedaNaBorda = banda >= taxa / 2 * 0.97 ? 0.0 : dbDePotencia(abaixo) - dbDePotencia(acima > 0 ? acima : abaixo * 1e-6);
    }
    suave.soltar();
    return banda;
}

/* ------------------------------------------------------------------ zumbido */

struct Zumbido {
    double hz = 0;
    double proeminenciaDb = 0;
    double harmonicas[10] = {};  // proeminência de cada harmônica, dB
};

/**
 * Welch com resolução de ~0,5 Hz: para 50 e 60 Hz, a proeminência de cada harmônica sobre
 * a mediana dos vizinhos (±2 a ±6 Hz). A rede é a que tem a maior média das três
 * harmônicas mais fortes. O detector antigo errava a rede em gravação longa; este acertou
 * 60 Hz em todos os casos da bancada (PLANO-RESTAURADOR, item 4 da seção 6).
 */
Zumbido medirZumbido(const float* e, const float* d, size_t n, double taxa) {
    Zumbido z;
    const uint32_t janela = potenciaDeDoisAte(static_cast<uint32_t>(taxa / 0.5));
    Vetor<double> psd;
    if (n < janela || !espectroMedio(e, d, n, janela, 48, psd)) return z;
    const double resolucao = taxa / janela;
    auto potenciaEm = [&](double f) {
        const size_t b = static_cast<size_t>(f / resolucao + 0.5);
        double m = 0;
        for (size_t k = b >= 1 ? b - 1 : 0; k <= b + 1 && k < psd.n; ++k) if (psd[k] > m) m = psd[k];
        return m;
    };
    auto vizinhos = [&](double f) {
        double v[16];
        uint32_t c = 0;
        for (double delta = 2.0; delta <= 6.0 && c < 16; delta += 0.5) {
            if (f - delta > 0) v[c++] = potenciaEm(f - delta);
            if (c < 16) v[c++] = potenciaEm(f + delta);
        }
        for (uint32_t i = 1; i < c; ++i) for (uint32_t j = i; j > 0 && v[j - 1] > v[j]; --j) { const double t = v[j]; v[j] = v[j - 1]; v[j - 1] = t; }
        return c > 0 ? v[c / 2] : 0.0;
    };
    double melhor = -1e9;
    const double redes[2] = {50.0, 60.0};
    for (const double rede : redes) {
        double prom[10] = {};
        for (int k = 1; k <= 10; ++k) {
            const double f = rede * k;
            prom[k - 1] = f < taxa / 2 - 10 ? dbDePotencia(potenciaEm(f)) - dbDePotencia(vizinhos(f)) : 0.0;
        }
        double tres[3] = {-1e9, -1e9, -1e9};
        for (double p : prom) {
            if (p > tres[0]) { tres[2] = tres[1]; tres[1] = tres[0]; tres[0] = p; }
            else if (p > tres[1]) { tres[2] = tres[1]; tres[1] = p; }
            else if (p > tres[2]) tres[2] = p;
        }
        const double media = (tres[0] + tres[1] + tres[2]) / 3.0;
        if (media > melhor) {
            melhor = media;
            z.hz = rede;
            for (int k = 0; k < 10; ++k) z.harmonicas[k] = prom[k];
        }
    }
    z.proeminenciaDb = melhor > 0 ? melhor : 0;
    psd.soltar();
    return z;
}

/** Rejeita-faixa (Audio EQ Cookbook). */
void rejeita(Biquad& f, double taxa, double frequencia, double q) {
    const double w0 = 2 * PI * frequencia / taxa;
    const double alfa = seno(w0) / (2 * q);
    const double a0 = 1 + alfa;
    f.b0 = 1 / a0;
    f.b1 = -2 * cosseno(w0) / a0;
    f.b2 = 1 / a0;
    f.a1 = -2 * cosseno(w0) / a0;
    f.a2 = (1 - alfa) / a0;
}

/* ------------------------------------------------------------------ recorte */

/**
 * Natural spline cúbica por `m` pontos (x crescente) avaliada em `xs`: o trecho recortado é
 * refeito pelas 8 amostras boas de cada lado (PLANO-RESTAURADOR, passo 2).
 */
void spline(const double* x, const double* y, uint32_t m, const double* xs, double* ys, uint32_t q) {
    double h[32], alfa[32], l[32], mu[32], z[32], c[32], b[32], dd[32];
    for (uint32_t i = 0; i + 1 < m; ++i) h[i] = x[i + 1] - x[i];
    for (uint32_t i = 1; i + 1 < m; ++i) alfa[i] = 3 / h[i] * (y[i + 1] - y[i]) - 3 / h[i - 1] * (y[i] - y[i - 1]);
    l[0] = 1; mu[0] = 0; z[0] = 0;
    for (uint32_t i = 1; i + 1 < m; ++i) {
        l[i] = 2 * (x[i + 1] - x[i - 1]) - h[i - 1] * mu[i - 1];
        mu[i] = h[i] / l[i];
        z[i] = (alfa[i] - h[i - 1] * z[i - 1]) / l[i];
    }
    l[m - 1] = 1; z[m - 1] = 0; c[m - 1] = 0;
    for (uint32_t j = m - 1; j-- > 0;) {
        c[j] = z[j] - mu[j] * c[j + 1];
        b[j] = (y[j + 1] - y[j]) / h[j] - h[j] * (c[j + 1] + 2 * c[j]) / 3;
        dd[j] = (c[j + 1] - c[j]) / (3 * h[j]);
    }
    for (uint32_t k = 0; k < q; ++k) {
        uint32_t j = 0;
        while (j + 2 < m && xs[k] > x[j + 1]) j += 1;
        const double t = xs[k] - x[j];
        ys[k] = y[j] + b[j] * t + c[j] * t * t + dd[j] * t * t * t;
    }
}

/** Refaz os trechos recortados de um canal; devolve quantos trechos. */
uint32_t desrecortar(float* x, size_t n) {
    double pico = 0;
    for (size_t i = 0; i < n; ++i) if (absoluto(x[i]) > pico) pico = absoluto(x[i]);
    if (pico <= 0) return 0;
    const double limiar = 0.985 * pico;
    uint32_t reparados = 0;
    size_t i = 8;
    while (i + 8 < n) {
        if (absoluto(x[i]) < limiar) { i += 1; continue; }
        size_t fim = i;
        while (fim < n && absoluto(x[fim]) >= limiar) fim += 1;
        const size_t comprimento = fim - i;
        if (comprimento >= 2 && comprimento <= 200 && fim + 8 <= n) {
            double px[16], py[16], qx[200], qy[200];
            for (uint32_t k = 0; k < 8; ++k) {
                px[k] = static_cast<double>(i - 8 + k);
                py[k] = x[i - 8 + k];
                px[8 + k] = static_cast<double>(fim + k);
                py[8 + k] = x[fim + k];
            }
            for (size_t k = 0; k < comprimento; ++k) qx[k] = static_cast<double>(i + k);
            spline(px, py, 16, qx, qy, static_cast<uint32_t>(comprimento));
            // O topo refeito só pode subir acima do platô, na direção do recorte (e até 2×).
            const double sinal = x[i] >= 0 ? 1.0 : -1.0;
            for (size_t k = 0; k < comprimento; ++k) {
                double v = qy[k];
                if (v * sinal < absoluto(x[i + k])) v = x[i + k];
                x[i + k] = static_cast<float>(limitar(v, -2.0 * pico, 2.0 * pico));
            }
            reparados += 1;
        }
        i = fim + 1;
    }
    return reparados;
}

/* ------------------------------------------------------------------ ruído */

/** k-ésimo menor (seleção rápida, no lugar). */
double selecionar(double* v, size_t n, size_t k) {
    size_t de = 0, ate = n - 1;
    while (de < ate) {
        const double pivo = v[(de + ate) / 2];
        size_t i = de, j = ate;
        while (i <= j) {
            while (v[i] < pivo) i += 1;
            while (v[j] > pivo) { if (j == 0) break; j -= 1; }
            if (i <= j) { const double t = v[i]; v[i] = v[j]; v[j] = t; i += 1; if (j == 0) break; j -= 1; }
        }
        if (k <= j) ate = j;
        else if (k >= i) de = i;
        else break;
    }
    return v[k];
}

/**
 * Subtração espectral (PLANO-RESTAURADOR, passo 2): STFT 2048/512, piso de ruído = 8º
 * percentil da magnitude de cada banda, ganho mínimo −12 dB, ganho suavizado em 5 quadros ×
 * 3 bandas. Devolve a redução média aplicada (dB, ≤ 0).
 */
double tirarRuido(float* x, size_t n, double dose, double ganhoMinimoDb) {
    constexpr uint32_t N = 2048, H = 512, B = N / 2 + 1;
    if (n < N * 2 || dose <= 0) return 0;
    Fft fft;
    // A saída é somada num anel de 4N amostras e volta para `x` assim que fica pronta: a
    // memória extra não cresce com a duração (no navegador, o arquivo inteiro já ocupa muito).
    constexpr uint32_t ANEL = 4 * N;
    Vetor<double> w, re, im, saida, piso, amostra;
    Vetor<float> magnitudes;
    const size_t quadros = (n + N) / H + 1;
    const size_t maximo = 3000;
    const size_t salto = quadros > maximo ? (quadros + maximo - 1) / maximo : 1;
    const size_t amostrados = (quadros + salto - 1) / salto;
    if (!fft.criar(N) || !w.criar(N) || !re.criar(N) || !im.criar(N) || !saida.criar(ANEL) || !piso.criar(B) ||
        !amostra.criar(amostrados) || !magnitudes.criar(amostrados * B)) {
        fft.soltar(); w.soltar(); re.soltar(); im.soltar(); saida.soltar(); piso.soltar(); amostra.soltar(); magnitudes.soltar();
        return 0;
    }
    for (uint32_t i = 0; i < N; ++i) w[i] = 0.5 - 0.5 * cosseno(2 * PI * i / N);
    auto ler = [&](int64_t i) { return i >= 0 && static_cast<size_t>(i) < n ? static_cast<double>(x[i]) : 0.0; };
    auto analisar = [&](size_t q) {
        const int64_t inicio = static_cast<int64_t>(q * H) - static_cast<int64_t>(N);
        for (uint32_t i = 0; i < N; ++i) { re[i] = ler(inicio + i) * w[i]; im[i] = 0; }
        fft.transformar(re.dados, im.dados, -1);
    };
    // 1) O piso: 8º percentil da magnitude por banda, nos quadros amostrados.
    size_t a = 0;
    for (size_t q = 0; q < quadros && a < amostrados; q += salto, ++a) {
        analisar(q);
        for (uint32_t b = 0; b < B; ++b) magnitudes[a * B + b] = static_cast<float>(hipotenusa(re[b], im[b]));
    }
    for (uint32_t b = 0; b < B; ++b) {
        for (size_t k = 0; k < a; ++k) amostra[k] = magnitudes[k * B + b];
        piso[b] = a > 0 ? selecionar(amostra.dados, a, a * 8 / 100) : 0;
    }
    magnitudes.soltar();
    amostra.soltar();
    // 2) Ganho por quadro e banda, com uma janela de 5 quadros guardada para suavizar.
    const double gmin = dbParaLinear(ganhoMinimoDb);
    Vetor<double> esp[5], ganho[5];
    for (int k = 0; k < 5; ++k) { esp[k].criar(2 * B); ganho[k].criar(B); }
    double somaDb = 0;
    size_t contados = 0;
    // Hann na análise e na síntese com passo N/4: a soma dos quadrados vale 1,5.
    const double normal = 1.0 / (1.5 * N);
    auto sintetizar = [&](size_t q, const Vetor<double>& espectro, const double* g) {
        for (uint32_t b = 0; b < B; ++b) {
            re[b] = espectro[2 * b] * g[b];
            im[b] = espectro[2 * b + 1] * g[b];
        }
        for (uint32_t b = 1; b < N / 2; ++b) { re[N - b] = re[b]; im[N - b] = -im[b]; }
        fft.transformar(re.dados, im.dados, 1);
        // Posição p = índice em x + N (o quadro q cobre x[qH − N, qH)).
        for (uint32_t i = 0; i < N; ++i) saida[(q * H + i) % ANEL] += re[i] * w[i] * normal;
    };
    size_t escrito = 0;
    auto devolver = [&](size_t ate) {
        for (; escrito < ate && escrito < n; ++escrito) {
            double& v = saida[(escrito + N) % ANEL];
            x[escrito] = static_cast<float>(v);
            v = 0;
        }
    };
    double suavizado[B];
    for (size_t q = 0; q < quadros + 2; ++q) {
        const int slot = static_cast<int>(q % 5);
        if (q < quadros) {
            analisar(q);
            for (uint32_t b = 0; b < B; ++b) {
                esp[slot][2 * b] = re[b];
                esp[slot][2 * b + 1] = im[b];
                // O 8º percentil de uma magnitude de Rayleigh é 0,408σ; a potência média do
                // ruído é 2σ² ≈ 12 × p8². Subtração em potência, com fator 2 × dose (show 0,6,
                // fita 1,0).
                const double p = re[b] * re[b] + im[b] * im[b];
                const double sobra = p > QUASE_ZERO ? 1.0 - 2.0 * dose * 12.0 * piso[b] * piso[b] / p : 0.0;
                ganho[slot][b] = sobra > gmin * gmin ? raiz(sobra) : gmin;
            }
        }
        if (q < 2) continue;
        const size_t alvo = q - 2;
        if (alvo >= quadros) continue;
        const int centro = static_cast<int>(alvo % 5);
        for (uint32_t b = 0; b < B; ++b) {
            double s = 0;
            int c = 0;
            for (size_t t = alvo >= 2 ? alvo - 2 : 0; t <= alvo + 2 && t < quadros; ++t) {
                const int sl = static_cast<int>(t % 5);
                for (int db = -1; db <= 1; ++db) {
                    const int64_t bb = static_cast<int64_t>(b) + db;
                    if (bb < 0 || bb >= B) continue;
                    s += ganho[sl][static_cast<size_t>(bb)];
                    c += 1;
                }
            }
            suavizado[b] = s / c;
            somaDb += dbDeAmplitude(suavizado[b]);
            contados += 1;
        }
        sintetizar(alvo, esp[centro], suavizado);
        // Nenhum quadro depois de `alvo` toca em x antes de (alvo + 1)H − N: isso já é final, e
        // a próxima análise (quadro q + 1) só lê dali para a frente.
        const size_t pronto = (alvo + 1) * H;
        if (pronto > N) devolver(pronto - N);
    }
    devolver(n);
    for (int k = 0; k < 5; ++k) { esp[k].soltar(); ganho[k].soltar(); }
    fft.soltar(); w.soltar(); re.soltar(); im.soltar(); saida.soltar(); piso.soltar();
    return contados > 0 ? somaDb / static_cast<double>(contados) : 0;
}

/* ------------------------------------------------------------------ loudness (BS.1770-4) */

/** Pré-filtro K (prateleira + passa-altas RLB) com os coeficientes recalculados para a taxa. */
void filtroK(double taxa, Biquad& prateleira, Biquad& rlb) {
    // Prateleira alta de +4 dB em ~1681 Hz e passa-altas de ~38 Hz (ITU-R BS.1770-4, Anexo 1).
    double f0 = 1681.974450955533, g = 3.999843853973347, q = 0.7071752369554196;
    double k = 2 * PI * f0 / taxa;
    k = seno(k / 2) / cosseno(k / 2);  // tan(w/2)
    const double vh = potencia(10.0, g / 20.0), vb = potencia(vh, 0.4996667741545416);
    double a0 = 1 + k / q + k * k;
    prateleira.b0 = (vh + vb * k / q + k * k) / a0;
    prateleira.b1 = 2 * (k * k - vh) / a0;
    prateleira.b2 = (vh - vb * k / q + k * k) / a0;
    prateleira.a1 = 2 * (k * k - 1) / a0;
    prateleira.a2 = (1 - k / q + k * k) / a0;
    f0 = 38.13547087602444;
    q = 0.5003270373238773;
    k = 2 * PI * f0 / taxa;
    k = seno(k / 2) / cosseno(k / 2);
    a0 = 1 + k / q + k * k;
    rlb.b0 = 1;
    rlb.b1 = -2;
    rlb.b2 = 1;
    rlb.a1 = 2 * (k * k - 1) / a0;
    rlb.a2 = (1 - k / q + k * k) / a0;
}

/** Loudness integrado (LUFS), com as portas absoluta (−70) e relativa (−10). */
double loudness(const float* e, const float* d, size_t n, double taxa) {
    Biquad pk, rk;
    filtroK(taxa, pk, rk);
    const size_t bloco = static_cast<size_t>(0.4 * taxa), passo = bloco / 4;
    if (n < bloco || passo == 0) return -200.0;
    const size_t blocos = (n - bloco) / passo + 1;
    Vetor<double> parcial, energia;
    const size_t partes = n / passo + 1;
    if (!parcial.criar(partes) || !energia.criar(blocos)) return -200.0;
    const int canais = d != nullptr ? 2 : 1;
    for (int c = 0; c < canais; ++c) {
        const float* x = c == 0 ? e : d;
        for (size_t i = 0; i < n; ++i) {
            const double y = rk.processar(pk.processar(x[i], c), c);
            parcial[i / passo] += y * y;
        }
    }
    for (size_t b = 0; b < blocos; ++b) {
        double s = 0;
        for (size_t k = 0; k < 4; ++k) s += parcial[b + k];
        energia[b] = s / static_cast<double>(bloco);
    }
    auto lufs = [](double z) { return -0.691 + dbDePotencia(z); };
    double soma = 0;
    size_t c1 = 0;
    for (size_t b = 0; b < blocos; ++b) if (lufs(energia[b]) > -70) { soma += energia[b]; c1 += 1; }
    if (c1 == 0) { parcial.soltar(); energia.soltar(); return -200.0; }
    const double relativo = lufs(soma / static_cast<double>(c1)) - 10;
    soma = 0;
    size_t c2 = 0;
    for (size_t b = 0; b < blocos; ++b) if (lufs(energia[b]) > -70 && lufs(energia[b]) > relativo) { soma += energia[b]; c2 += 1; }
    parcial.soltar();
    energia.soltar();
    return c2 > 0 ? lufs(soma / static_cast<double>(c2)) : -200.0;
}

/** Pico verdadeiro (4× por interpolação de Lanczos de 8 lóbulos) de um canal, linear. */
double picoVerdadeiro(const float* x, size_t n) {
    double pico = 0;
    double kern[3][16];
    for (int fase = 1; fase <= 3; ++fase) {
        for (int k = 0; k < 16; ++k) {
            const double t = (k - 7) - fase / 4.0;
            const double pt = PI * t;
            kern[fase - 1][k] = absoluto(t) < 1e-9 ? 1.0 : (seno(pt) / pt) * (seno(pt / 8) / (pt / 8));
        }
    }
    for (size_t i = 0; i < n; ++i) {
        const double a = absoluto(x[i]);
        if (a > pico) pico = a;
        if (i < 8 || i + 9 >= n) continue;
        for (int fase = 0; fase < 3; ++fase) {
            double s = 0;
            for (int k = 0; k < 16; ++k) s += kern[fase][k] * x[i - 7 + k];
            if (absoluto(s) > pico) pico = absoluto(s);
        }
    }
    return pico;
}

/* ------------------------------------------------------------------ autoEQ (FIR de fase linear) */

constexpr uint32_t TAPS = 4097;

/**
 * Correção por terço: (alvo − atual) × dose, de −8 a +9 dB, nunca subindo acima de 0,9 × a
 * banda medida (não há o que subir), no máximo +3 dB abaixo de 45 Hz, suavizada com
 * [¼ ½ ¼]. Devolve a maior correção absoluta.
 */
double correcaoDoEq(const double* atual, double dose, double banda, double* correcao) {
    double bruta[TERCOS];
    for (uint32_t t = 0; t < TERCOS; ++t) {
        if (atual[t] < -150) { bruta[t] = 0; continue; }
        double c = (ALVO_DB[t] - atual[t]) * dose;
        c = limitar(c, -8.0, 9.0);
        if (TERCOS_HZ[t] > 0.9 * banda && c > 0) c = 0;
        if (TERCOS_HZ[t] < 45 && c > 3) c = 3;
        bruta[t] = c;
    }
    double maior = 0;
    for (uint32_t t = 0; t < TERCOS; ++t) {
        const double antes = t > 0 ? bruta[t - 1] : bruta[t];
        const double depois = t + 1 < TERCOS ? bruta[t + 1] : bruta[t];
        correcao[t] = 0.25 * antes + 0.5 * bruta[t] + 0.25 * depois;
        if (TERCOS_HZ[t] > 0.9 * banda && correcao[t] > 0) correcao[t] = 0;
        if (absoluto(correcao[t]) > maior) maior = absoluto(correcao[t]);
    }
    return maior;
}

/** Ganho (linear) na frequência f, interpolado entre os terços em escala logarítmica. */
double ganhoNaFrequencia(const double* correcao, double f) {
    if (f <= TERCOS_HZ[0]) return dbParaLinear(f < 45 ? (correcao[0] < 3 ? correcao[0] : 3) : correcao[0]);
    if (f >= TERCOS_HZ[TERCOS - 1]) return dbParaLinear(correcao[TERCOS - 1]);
    uint32_t t = 0;
    while (t + 1 < TERCOS && TERCOS_HZ[t + 1] < f) t += 1;
    const double l0 = logaritmo10(TERCOS_HZ[t]), l1 = logaritmo10(TERCOS_HZ[t + 1]);
    const double u = (logaritmo10(f) - l0) / (l1 - l0);
    return dbParaLinear(correcao[t] + u * (correcao[t + 1] - correcao[t]));
}

/**
 * Aplica o FIR de fase linear de 4097 coeficientes (amostragem em frequência numa grade de
 * 8192, IFFT, janela de Hann) por sobreposição e soma em blocos de 8192, sem atraso na saída.
 */
bool aplicarFir(float* x, size_t n, const double* correcao, double taxa) {
    constexpr uint32_t GRADE = 8192, BLOCO = 8192, FFT_N = 16384;
    Fft fft;
    // `saida` acumula y[inicio, inicio + FFT_N) e devolve cada bloco a `x` quando fica pronto.
    Vetor<double> re, im, h, hr, hi, saida;
    if (!fft.criar(FFT_N) || !re.criar(FFT_N) || !im.criar(FFT_N) || !h.criar(TAPS) || !hr.criar(FFT_N) || !hi.criar(FFT_N) ||
        !saida.criar(FFT_N)) {
        fft.soltar(); re.soltar(); im.soltar(); h.soltar(); hr.soltar(); hi.soltar(); saida.soltar();
        return false;
    }
    // Resposta desejada (real e simétrica: fase zero), IFFT na grade de 8192 → núcleo.
    Fft pequeno;
    Vetor<double> gr, gi;
    if (!pequeno.criar(GRADE) || !gr.criar(GRADE) || !gi.criar(GRADE)) {
        pequeno.soltar(); gr.soltar(); gi.soltar();
        fft.soltar(); re.soltar(); im.soltar(); h.soltar(); hr.soltar(); hi.soltar(); saida.soltar();
        return false;
    }
    for (uint32_t b = 0; b <= GRADE / 2; ++b) {
        gr[b] = ganhoNaFrequencia(correcao, b * taxa / GRADE);
        if (b > 0 && b < GRADE / 2) gr[GRADE - b] = gr[b];
    }
    pequeno.transformar(gr.dados, gi.dados, 1);
    const int32_t meio = static_cast<int32_t>(TAPS / 2);
    for (int32_t k = -meio; k <= meio; ++k) {
        const uint32_t idx = static_cast<uint32_t>((k + static_cast<int32_t>(GRADE)) % static_cast<int32_t>(GRADE));
        const double janela = 0.5 + 0.5 * cosseno(PI * k / (meio + 1));
        h[static_cast<size_t>(k + meio)] = gr[idx] / GRADE * janela;
    }
    pequeno.soltar(); gr.soltar(); gi.soltar();
    for (uint32_t k = 0; k < TAPS; ++k) hr[k] = h[k];
    fft.transformar(hr.dados, hi.dados, -1);
    const size_t atraso = static_cast<size_t>(meio);
    for (size_t inicio = 0; inicio < n + atraso; inicio += BLOCO) {
        for (uint32_t i = 0; i < FFT_N; ++i) { re[i] = 0; im[i] = 0; }
        for (uint32_t i = 0; i < BLOCO && inicio + i < n; ++i) re[i] = x[inicio + i];
        fft.transformar(re.dados, im.dados, -1);
        for (uint32_t b = 0; b < FFT_N; ++b) {
            const double r = re[b] * hr[b] - im[b] * hi[b];
            const double i2 = re[b] * hi[b] + im[b] * hr[b];
            re[b] = r;
            im[b] = i2;
        }
        fft.transformar(re.dados, im.dados, 1);
        for (uint32_t i = 0; i < FFT_N; ++i) saida[i] += re[i] / FFT_N;
        // y[inicio, inicio + BLOCO) já recebeu tudo; o núcleo atrasa `meio` amostras, então
        // x[j − meio] = y[j]. O próximo bloco só lê x a partir de inicio + BLOCO.
        for (uint32_t k = 0; k < BLOCO; ++k) {
            const size_t j = inicio + k;
            if (j >= atraso && j - atraso < n) x[j - atraso] = static_cast<float>(saida[k]);
        }
        for (uint32_t k = 0; k < FFT_N - BLOCO; ++k) saida[k] = saida[k + BLOCO];
        for (uint32_t k = FFT_N - BLOCO; k < FFT_N; ++k) saida[k] = 0;
    }
    fft.soltar(); re.soltar(); im.soltar(); h.soltar(); hr.soltar(); hi.soltar(); saida.soltar();
    return true;
}

/* ------------------------------------------------------------------ exciter */

/** Só entre 7 e 13 kHz de banda: harmônicos da oitava de cima, −22 dB (PLANO, passo 2). */
void excitar(float* x, size_t n, double taxa, double banda) {
    Biquad hp1, lp, hp2a, hp2b;
    hp1.passaAlta(taxa, banda / 2, 0.7071);
    // Passa-baixas em `banda`, pelo mesmo cookbook (passa-altas trocado).
    {
        const double w0 = 2 * PI * banda / taxa, alfa = seno(w0) / (2 * 0.7071), a0 = 1 + alfa;
        lp.b0 = (1 - cosseno(w0)) / 2 / a0;
        lp.b1 = (1 - cosseno(w0)) / a0;
        lp.b2 = lp.b0;
        lp.a1 = -2 * cosseno(w0) / a0;
        lp.a2 = (1 - alfa) / a0;
    }
    hp2a.passaAlta(taxa, banda, 0.7071);
    hp2b.passaAlta(taxa, banda, 0.7071);
    const double mistura = dbParaLinear(-22.0), drive = 4.0;
    for (size_t i = 0; i < n; ++i) {
        const double faixa = lp.processar(hp1.processar(x[i], 0), 0);
        const double saturado = tangenteH(drive * faixa) / drive;
        const double harmonicos = hp2b.processar(hp2a.processar(saturado, 0), 0);
        x[i] = static_cast<float>(x[i] + mistura * harmonicos);
    }
}

/* ------------------------------------------------------------------ limitador */

/**
 * Limitador com antecipação de 5 ms e liberação de 80 ms, igual nos dois canais (a imagem
 * estéreo não anda). Devolve a maior redução (dB, ≤ 0).
 */
double limitarPico(float* e, float* d, size_t n, double taxa, double teto) {
    const size_t ahead = static_cast<size_t>(0.005 * taxa) + 1;
    const double liberacao = exponencial(-1.0 / (0.080 * taxa));
    // Fila monótona do mínimo nos próximos `ahead` quadros, num anel do tamanho da janela:
    // a memória não cresce com a duração. Os valores ficam guardados (a amostra muda depois).
    auto necessario = [&](size_t k) {
        const double a = d != nullptr ? (absoluto(e[k]) > absoluto(d[k]) ? absoluto(e[k]) : absoluto(d[k])) : absoluto(e[k]);
        return a > teto ? teto / a : 1.0;
    };
    const size_t capacidade = ahead + 2;
    Vetor<size_t> indices;
    Vetor<double> valores;
    if (!indices.criar(capacidade) || !valores.criar(capacidade)) { indices.soltar(); valores.soltar(); return 0; }
    size_t cabeca = 0, cauda = 0;  // contadores crescentes; posição no anel = contador % capacidade
    double ganho = 1, menor = 1;
    // O ganho desce em ~1 ms (a antecipação é de 5 ms: chega antes do pico) e volta em 80 ms.
    const double ataque = exponencial(-1.0 / (0.001 * taxa));
    for (size_t j = 0; j < n + ahead - 1; ++j) {
        if (j < n) {
            const double v = necessario(j);
            while (cauda > cabeca && valores[(cauda - 1) % capacidade] >= v) cauda -= 1;
            indices[cauda % capacidade] = j;
            valores[cauda % capacidade] = v;
            cauda += 1;
        }
        if (j + 1 < ahead) continue;
        const size_t i = j + 1 - ahead;
        if (i >= n) break;
        while (indices[cabeca % capacidade] < i) cabeca += 1;
        const double alvo = valores[cabeca % capacidade];
        const double aqui = necessario(i);
        ganho = alvo < ganho ? alvo + (ganho - alvo) * ataque : alvo + (ganho - alvo) * liberacao;
        if (ganho > aqui) ganho = aqui;
        e[i] = static_cast<float>(e[i] * ganho);
        if (d != nullptr) d[i] = static_cast<float>(d[i] * ganho);
        if (ganho < menor) menor = ganho;
    }
    indices.soltar();
    valores.soltar();
    return dbDeAmplitude(menor);
}

}  // namespace
}  // namespace slt

using namespace slt;

extern "C" {

SLT_API slt_result slt_audio_measure(uint32_t sample_rate, const float* left, const float* right, uint32_t frame_count, float* values, uint32_t capacity) {
    if (sample_rate < 8000 || sample_rate > 384000 || left == nullptr || values == nullptr || capacity == 0 || frame_count == 0) return SLT_ERROR_INVALID_ARGUMENT;
    const double taxa = sample_rate;
    const size_t n = frame_count;
    float r[SLT_MEASURE_FIELDS] = {};
    r[SLT_MEASURE_LOUDNESS_LUFS] = static_cast<float>(loudness(left, right, n, taxa));
    double tp = picoVerdadeiro(left, n);
    if (right != nullptr) { const double t2 = picoVerdadeiro(right, n); if (t2 > tp) tp = t2; }
    r[SLT_MEASURE_TRUE_PEAK_DB] = static_cast<float>(dbDeAmplitude(tp));
    uint32_t acima = 0;
    for (size_t i = 0; i < n; ++i) {
        if (absoluto(left[i]) > 1.0) acima += 1;
        if (right != nullptr && absoluto(right[i]) > 1.0) acima += 1;
    }
    r[SLT_MEASURE_OVERS] = static_cast<float>(acima);
    Vetor<double> psd;
    constexpr uint32_t J = 8192;
    if (espectroMedio(left, right, n, J, 4000, psd)) {
        double queda = 0;
        r[SLT_MEASURE_BANDWIDTH_HZ] = static_cast<float>(bandaMedida(psd, J, taxa, &queda));
        r[SLT_MEASURE_BAND_EDGE_DROP_DB] = static_cast<float>(queda);
        double niveis[TERCOS];
        niveisPorTerco(psd, J, taxa, niveis);
        double ref = 0;
        int c = 0;
        for (uint32_t t = 9; t <= 15; ++t) if (niveis[t] > -150) { ref += niveis[t]; c += 1; }
        ref = c > 0 ? ref / c : 0;
        for (uint32_t t = 0; t < TERCOS; ++t) r[SLT_MEASURE_THIRD_FIRST + t] = static_cast<float>(niveis[t] > -150 ? niveis[t] - ref : -200.0);
        psd.soltar();
    }
    const Zumbido z = medirZumbido(left, right, n, taxa);
    r[SLT_MEASURE_HUM_HZ] = static_cast<float>(z.hz);
    r[SLT_MEASURE_HUM_DB] = static_cast<float>(z.proeminenciaDb);
    // Plateia: na faixa de 300 Hz a 3 kHz, quanto os dois canais deixam de andar juntos.
    // Show gravado na plateia tem palmas e vozes espalhadas (correlação baixa); estúdio e
    // celular mono, não.
    if (right != nullptr) {
        Biquad a1, a2, b1, b2;
        a1.passaAlta(taxa, 300, 0.7071); b1.passaAlta(taxa, 300, 0.7071);
        a2.passaBanda(taxa, 1000, 0.5); b2.passaBanda(taxa, 1000, 0.5);
        double sll = 0, srr = 0, slr = 0;
        for (size_t i = 0; i < n; ++i) {
            const double l = a2.processar(a1.processar(left[i], 0), 0);
            const double rr = b2.processar(b1.processar(right[i], 0), 0);
            sll += l * l; srr += rr * rr; slr += l * rr;
        }
        r[SLT_MEASURE_CROWD] = static_cast<float>(sll > 0 && srr > 0 ? limitar(1.0 - slr / raiz(sll * srr), 0.0, 1.0) : 0.0);
    }
    for (uint32_t i = 0; i < capacity && i < SLT_MEASURE_FIELDS; ++i) values[i] = r[i];
    return SLT_OK;
}

SLT_API slt_result slt_audio_chain_pre(uint32_t sample_rate, float* left, float* right, uint32_t frame_count, const float* params, uint32_t param_count, float* report, uint32_t report_capacity) {
    if (sample_rate < 8000 || sample_rate > 384000 || left == nullptr || frame_count == 0 || params == nullptr || param_count < SLT_CHAIN_PRE_PARAMS) return SLT_ERROR_INVALID_ARGUMENT;
    const double taxa = sample_rate;
    const size_t n = frame_count;
    const int canais = right != nullptr ? 2 : 1;
    float r[SLT_CHAIN_PRE_REPORT] = {};
    // DC e passa-altas (2ª ordem, Butterworth).
    if (params[SLT_CHAIN_HPF_HZ] >= 10) {
        for (int c = 0; c < canais; ++c) {
            float* x = c == 0 ? left : right;
            Biquad hp;
            hp.passaAlta(taxa, params[SLT_CHAIN_HPF_HZ], 0.7071);
            for (size_t i = 0; i < n; ++i) x[i] = static_cast<float>(hp.processar(x[i], 0));
        }
    }
    // Zumbido: rejeita-faixa em cada harmônica com proeminência acima de 3 dB.
    if (params[SLT_CHAIN_DEHUM] > 0) {
        Zumbido z = medirZumbido(left, right, n, taxa);
        if (params[SLT_CHAIN_HUM_HZ] == 50.0f || params[SLT_CHAIN_HUM_HZ] == 60.0f) z.hz = params[SLT_CHAIN_HUM_HZ];
        r[SLT_CHAIN_REPORT_HUM_HZ] = static_cast<float>(z.hz);
        r[SLT_CHAIN_REPORT_HUM_BEFORE_DB] = static_cast<float>(z.proeminenciaDb);
        uint32_t filtros = 0;
        if (z.hz > 0) {
            for (int k = 1; k <= 10; ++k) {
                const double f = z.hz * k;
                if (f >= taxa / 2 - 50 || z.harmonicas[k - 1] <= 3) continue;
                for (int c = 0; c < canais; ++c) {
                    float* x = c == 0 ? left : right;
                    Biquad notch;
                    rejeita(notch, taxa, f, k == 1 ? 25 : 35);
                    for (size_t i = 0; i < n; ++i) x[i] = static_cast<float>(notch.processar(x[i], 0));
                }
                filtros += 1;
            }
        }
        r[SLT_CHAIN_REPORT_HUM_NOTCHES] = static_cast<float>(filtros);
        r[SLT_CHAIN_REPORT_HUM_AFTER_DB] = static_cast<float>(filtros > 0 ? medirZumbido(left, right, n, taxa).proeminenciaDb : z.proeminenciaDb);
    }
    if (params[SLT_CHAIN_DECLIP] > 0) {
        uint32_t reparados = desrecortar(left, n);
        if (right != nullptr) reparados += desrecortar(right, n);
        r[SLT_CHAIN_REPORT_CLIPS] = static_cast<float>(reparados);
    }
    if (params[SLT_CHAIN_NOISE] > 0) {
        const double gmin = params[SLT_CHAIN_NOISE_FLOOR_DB] < 0 ? params[SLT_CHAIN_NOISE_FLOOR_DB] : -12.0;
        double soma = tirarRuido(left, n, limitar(params[SLT_CHAIN_NOISE], 0.0, 1.0), gmin);
        if (right != nullptr) soma = 0.5 * (soma + tirarRuido(right, n, limitar(params[SLT_CHAIN_NOISE], 0.0, 1.0), gmin));
        r[SLT_CHAIN_REPORT_NOISE_DB] = static_cast<float>(soma);
    }
    if (report != nullptr) for (uint32_t i = 0; i < report_capacity && i < SLT_CHAIN_PRE_REPORT; ++i) report[i] = r[i];
    return SLT_OK;
}

SLT_API slt_result slt_audio_chain_post(uint32_t sample_rate, float* left, float* right, uint32_t frame_count, const float* params, uint32_t param_count, float* report, uint32_t report_capacity) {
    if (sample_rate < 8000 || sample_rate > 384000 || left == nullptr || frame_count == 0 || params == nullptr || param_count < SLT_CHAIN_POST_PARAMS) return SLT_ERROR_INVALID_ARGUMENT;
    const double taxa = sample_rate;
    const size_t n = frame_count;
    const int canais = right != nullptr ? 2 : 1;
    float r[SLT_CHAIN_POST_REPORT] = {};
    constexpr uint32_t J = 8192;
    double banda = params[SLT_CHAIN_BAND_HZ];
    if (banda <= 0 || params[SLT_CHAIN_EQ] > 0) {
        Vetor<double> psd;
        if (espectroMedio(left, right, n, J, 4000, psd)) {
            const double medida = bandaMedida(psd, J, taxa, nullptr);
            if (banda <= 0) banda = medida;
            if (params[SLT_CHAIN_EQ] > 0) {
                double niveis[TERCOS], correcao[TERCOS];
                niveisPorTerco(psd, J, taxa, niveis);
                double ref = 0;
                int c = 0;
                for (uint32_t t = 9; t <= 15; ++t) if (niveis[t] > -150) { ref += niveis[t]; c += 1; }
                ref = c > 0 ? ref / c : 0;
                for (uint32_t t = 0; t < TERCOS; ++t) niveis[t] = niveis[t] > -150 ? niveis[t] - ref : -200.0;
                r[SLT_CHAIN_REPORT_EQ_MAX_DB] = static_cast<float>(correcaoDoEq(niveis, limitar(params[SLT_CHAIN_EQ], 0.0, 1.0), banda, correcao));
                if (r[SLT_CHAIN_REPORT_EQ_MAX_DB] >= 0.1f) {
                    for (int k = 0; k < canais; ++k) aplicarFir(k == 0 ? left : right, n, correcao, taxa);
                }
            }
            psd.soltar();
        }
    }
    r[SLT_CHAIN_REPORT_BANDWIDTH_HZ] = static_cast<float>(banda);
    // Exciter só entre 7 e 13 kHz de banda: abaixo inventa agudo sobre microfone ruim (o CU
    // cai no iPhone, item da seção 2), acima já não precisa.
    if (params[SLT_CHAIN_EXCITER] > 0 && banda >= 7000 && banda < 13000 && banda < taxa / 2 - 500) {
        for (int k = 0; k < canais; ++k) excitar(k == 0 ? left : right, n, taxa, banda);
        r[SLT_CHAIN_REPORT_EXCITER] = 1;
    }
    const double antes = loudness(left, right, n, taxa);
    r[SLT_CHAIN_REPORT_LUFS_BEFORE] = static_cast<float>(antes);
    const double alvo = params[SLT_CHAIN_TARGET_LUFS];
    double ganhoDb = 0;
    if (alvo < 0 && antes > -70) ganhoDb = limitar(alvo - antes, -30.0, 30.0);
    if (ganhoDb != 0) {
        const double g = dbParaLinear(ganhoDb);
        for (size_t i = 0; i < n; ++i) { left[i] = static_cast<float>(left[i] * g); if (right != nullptr) right[i] = static_cast<float>(right[i] * g); }
    }
    r[SLT_CHAIN_REPORT_GAIN_DB] = static_cast<float>(ganhoDb);
    // Teto em pico verdadeiro: o limitador trabalha 0,5 dB abaixo e repete enquanto o
    // pico verdadeiro passar do pedido (até 4 vezes).
    const double tetoDb = params[SLT_CHAIN_CEILING_DBTP] < 0 ? params[SLT_CHAIN_CEILING_DBTP] : -1.0;
    double reducao = 0;
    for (int tentativa = 0; tentativa < 4; ++tentativa) {
        double tp = picoVerdadeiro(left, n);
        if (right != nullptr) { const double t2 = picoVerdadeiro(right, n); if (t2 > tp) tp = t2; }
        if (dbDeAmplitude(tp) <= tetoDb + 0.05) break;
        const double feito = limitarPico(left, right, n, taxa, dbParaLinear(tetoDb - 0.5 - 0.5 * tentativa));
        if (feito < reducao) reducao = feito;
    }
    r[SLT_CHAIN_REPORT_LIMITER_DB] = static_cast<float>(reducao);
    double tp = picoVerdadeiro(left, n);
    if (right != nullptr) { const double t2 = picoVerdadeiro(right, n); if (t2 > tp) tp = t2; }
    r[SLT_CHAIN_REPORT_TRUE_PEAK_DB] = static_cast<float>(dbDeAmplitude(tp));
    r[SLT_CHAIN_REPORT_LUFS_AFTER] = static_cast<float>(loudness(left, right, n, taxa));
    if (report != nullptr) for (uint32_t i = 0; i < report_capacity && i < SLT_CHAIN_POST_REPORT; ++i) report[i] = r[i];
    return SLT_OK;
}

}  // extern "C"

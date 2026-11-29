// Preenchimento de áreas da imagem (remover objeto, mancha, fio, poeira): o método de Telea
// (2004), "An Image Inpainting Technique Based on the Fast Marching Method". A borda da área
// marcada avança para dentro pela ordem da distância (marcha rápida, equação eikonal), e cada
// pixel novo é a média ponderada dos já conhecidos num raio, com o gradiente de cada um. O peso
// junta direção (normal da frente), distância e nível, como no artigo. É o método que o OpenCV
// oferece como alternativa no inpaint; aqui ele é escrito do zero, sem dependência, para o
// núcleo rodar igual no Windows, no Android e no navegador (WebAssembly).
#include "nucleo.h"
#include "plataforma.h"

namespace {

using slt::Vetor;

constexpr uint8_t CONHECIDO = 0;
constexpr uint8_t FAIXA = 1;
constexpr uint8_t DENTRO = 2;
constexpr float LONGE = 1.0e6f;

/** Fila de prioridade (heap mínimo) de pixels pela distância; entradas velhas são puladas. */
struct Fila {
    Vetor<float> chave;
    Vetor<uint32_t> pixel;
    size_t n = 0;

    bool criar(size_t capacidade) { return chave.criar(capacidade) && pixel.criar(capacidade); }
    void soltar() { chave.soltar(); pixel.soltar(); }

    bool por(float t, uint32_t p) {
        if (n >= chave.n) return false;
        size_t i = n++;
        while (i > 0) {
            const size_t pai = (i - 1) / 2;
            if (chave[pai] <= t) break;
            chave[i] = chave[pai];
            pixel[i] = pixel[pai];
            i = pai;
        }
        chave[i] = t;
        pixel[i] = p;
        return true;
    }

    uint32_t tirar() {
        const uint32_t topo = pixel[0];
        n -= 1;
        const float t = chave[n];
        const uint32_t p = pixel[n];
        size_t i = 0;
        for (;;) {
            size_t filho = 2 * i + 1;
            if (filho >= n) break;
            if (filho + 1 < n && chave[filho + 1] < chave[filho]) filho += 1;
            if (chave[filho] >= t) break;
            chave[i] = chave[filho];
            pixel[i] = pixel[filho];
            i = filho;
        }
        if (n > 0) {
            chave[i] = t;
            pixel[i] = p;
        }
        return topo;
    }
};

struct Preenchimento {
    uint8_t* rgba = nullptr;
    uint32_t largura = 0;
    uint32_t altura = 0;
    int raio = 5;
    Vetor<uint8_t> estado;
    Vetor<float> t;

    uint8_t estadoEm(int x, int y) const {
        if (x < 0 || y < 0 || x >= static_cast<int>(largura) || y >= static_cast<int>(altura)) return DENTRO;
        return estado[static_cast<size_t>(y) * largura + x];
    }
    float tEm(int x, int y) const { return t[static_cast<size_t>(y) * largura + x]; }

    /** Solução da eikonal com dois vizinhos (a mesma do artigo e do OpenCV). */
    double resolver(int x1, int y1, int x2, int y2) const {
        const bool fora1 = estadoEm(x1, y1) != DENTRO;
        const bool fora2 = estadoEm(x2, y2) != DENTRO;
        const double a = fora1 ? tEm(x1, y1) : LONGE;
        const double b = fora2 ? tEm(x2, y2) : LONGE;
        if (fora1 && fora2) {
            const double d = a - b;
            if (slt::absoluto(d) >= 1.0) return 1.0 + (a < b ? a : b);
            return (a + b + slt::raiz(2.0 - d * d)) * 0.5;
        }
        if (fora1) return 1.0 + a;
        if (fora2) return 1.0 + b;
        return LONGE;
    }

    double distancia(int x, int y) const {
        double d = resolver(x - 1, y, x, y - 1);
        double e = resolver(x + 1, y, x, y - 1);
        if (e < d) d = e;
        e = resolver(x - 1, y, x, y + 1);
        if (e < d) d = e;
        e = resolver(x + 1, y, x, y + 1);
        if (e < d) d = e;
        return d;
    }

    /** Gradiente de um canal (diferença central entre vizinhos conhecidos; zero sem eles). */
    double gradiente(int x, int y, int dx, int dy, int canal) const {
        const bool frente = estadoEm(x + dx, y + dy) != DENTRO;
        const bool tras = estadoEm(x - dx, y - dy) != DENTRO;
        auto valor = [&](int px, int py) { return static_cast<double>(rgba[(static_cast<size_t>(py) * largura + px) * 4 + canal]); };
        if (frente && tras) return (valor(x + dx, y + dy) - valor(x - dx, y - dy)) * 0.5;
        if (frente) return valor(x + dx, y + dy) - valor(x, y);
        if (tras) return valor(x, y) - valor(x - dx, y - dy);
        return 0.0;
    }

    double gradienteT(int x, int y, int dx, int dy) const {
        const bool frente = estadoEm(x + dx, y + dy) != DENTRO;
        const bool tras = estadoEm(x - dx, y - dy) != DENTRO;
        const double aqui = tEm(x, y);
        if (frente && tras) return (tEm(x + dx, y + dy) - tEm(x - dx, y - dy)) * 0.5;
        if (frente) return tEm(x + dx, y + dy) - aqui;
        if (tras) return aqui - tEm(x - dx, y - dy);
        return 0.0;
    }

    /** A cor do pixel novo pelos conhecidos no raio (Telea, equações 3 a 7). */
    void pintar(int x, int y) {
        const double gtx = gradienteT(x, y, 1, 0);
        const double gty = gradienteT(x, y, 0, 1);
        const double taqui = tEm(x, y);
        double soma[4] = {0, 0, 0, 0};
        double pesos = 0;
        for (int ky = y - raio; ky <= y + raio; ky += 1) {
            if (ky < 0 || ky >= static_cast<int>(altura)) continue;
            for (int kx = x - raio; kx <= x + raio; kx += 1) {
                if (kx < 0 || kx >= static_cast<int>(largura)) continue;
                if (estado[static_cast<size_t>(ky) * largura + kx] == DENTRO) continue;
                const double rx = x - kx;
                const double ry = y - ky;
                const double r2 = rx * rx + ry * ry;
                if (r2 == 0 || r2 > static_cast<double>(raio) * raio) continue;
                const double r = slt::raiz(r2);
                double direcao = (rx * gtx + ry * gty) / r;
                if (slt::absoluto(direcao) <= 0.01) direcao = 1e-6;
                const double peso = slt::absoluto(direcao) / r2 / (1.0 + slt::absoluto(tEm(kx, ky) - taqui));
                for (int c = 0; c < 4; c += 1) {
                    const double v = rgba[(static_cast<size_t>(ky) * largura + kx) * 4 + c];
                    soma[c] += peso * (v + gradiente(kx, ky, 1, 0, c) * rx + gradiente(kx, ky, 0, 1, c) * ry);
                }
                pesos += peso;
            }
        }
        if (pesos <= 0) return;
        uint8_t* destino = rgba + (static_cast<size_t>(y) * largura + x) * 4;
        for (int c = 0; c < 4; c += 1) destino[c] = static_cast<uint8_t>(slt::limitar(slt::piso(soma[c] / pesos + 0.5), 0, 255));
    }
};

}  // namespace

extern "C" slt_result slt_image_inpaint(uint8_t* rgba, uint32_t width, uint32_t height, const uint8_t* mask, uint32_t radius) {
    if (rgba == nullptr || mask == nullptr || width == 0 || height == 0 || radius == 0 || radius > 64) return SLT_ERROR_INVALID_ARGUMENT;
    if (static_cast<uint64_t>(width) * height > 64ull * 1024 * 1024) return SLT_ERROR_INVALID_ARGUMENT;
    const size_t n = static_cast<size_t>(width) * height;
    Preenchimento p;
    p.rgba = rgba;
    p.largura = width;
    p.altura = height;
    p.raio = static_cast<int>(radius);
    Fila fila;
    // Cada pixel entra na fila ao virar faixa; os da borda inicial também. 2n basta com folga.
    if (!p.estado.criar(n) || !p.t.criar(n) || !fila.criar(2 * n + 8)) {
        p.estado.soltar();
        p.t.soltar();
        fila.soltar();
        return SLT_ERROR_OUT_OF_MEMORY;
    }
    size_t marcados = 0;
    for (size_t i = 0; i < n; i += 1) {
        const bool dentro = mask[i] != 0;
        p.estado[i] = dentro ? DENTRO : CONHECIDO;
        p.t[i] = dentro ? LONGE : 0.0f;
        marcados += dentro ? 1 : 0;
    }
    // A faixa inicial: conhecidos vizinhos (4) de algum pixel marcado.
    for (uint32_t y = 0; y < height; y += 1)
        for (uint32_t x = 0; x < width; x += 1) {
            const size_t i = static_cast<size_t>(y) * width + x;
            if (p.estado[i] != CONHECIDO) continue;
            const bool borda = (x > 0 && mask[i - 1]) || (x + 1 < width && mask[i + 1]) || (y > 0 && mask[i - width]) || (y + 1 < height && mask[i + width]);
            if (!borda) continue;
            p.estado[i] = FAIXA;
            fila.por(0.0f, static_cast<uint32_t>(i));
        }
    if (marcados > 0 && fila.n == 0) {
        // Tudo marcado: não há de onde tirar cor.
        p.estado.soltar();
        p.t.soltar();
        fila.soltar();
        return SLT_ERROR_INVALID_ARGUMENT;
    }
    while (fila.n > 0) {
        const uint32_t atual = fila.tirar();
        if (p.estado[atual] == CONHECIDO) continue;
        p.estado[atual] = CONHECIDO;
        const int x = static_cast<int>(atual % width);
        const int y = static_cast<int>(atual / width);
        const int vizinhos[4][2] = {{x - 1, y}, {x + 1, y}, {x, y - 1}, {x, y + 1}};
        for (const auto& v : vizinhos) {
            const int vx = v[0];
            const int vy = v[1];
            if (vx < 0 || vy < 0 || vx >= static_cast<int>(width) || vy >= static_cast<int>(height)) continue;
            const size_t j = static_cast<size_t>(vy) * width + vx;
            if (p.estado[j] != DENTRO) continue;
            p.t[j] = static_cast<float>(p.distancia(vx, vy));
            p.pintar(vx, vy);
            p.estado[j] = FAIXA;
            if (!fila.por(p.t[j], static_cast<uint32_t>(j))) break;
        }
    }
    p.estado.soltar();
    p.t.soltar();
    fila.soltar();
    return SLT_OK;
}

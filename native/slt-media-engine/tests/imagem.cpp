// Preenchimento de áreas da imagem (ABI 1.6), pela ABI pública: o buraco numa rampa suave sai
// quase igual ao original, a borda entre duas cores continua no lugar, o que está fora da
// máscara não muda, e os argumentos ruins são recusados.
#include <stdio.h>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <vector>

#include "slt_media_api.h"

namespace {

int falhas = 0;

void conferir(bool ok, const char* oque, double valor = NAN) {
    if (!ok) {
        if (std::isnan(valor)) printf("FALHOU: %s\n", oque);
        else printf("FALHOU: %s (%.3f)\n", oque, valor);
        falhas += 1;
    }
}

struct Imagem {
    uint32_t w, h;
    std::vector<uint8_t> rgba;
    std::vector<uint8_t> mascara;
    Imagem(uint32_t largura, uint32_t altura) : w(largura), h(altura), rgba(size_t(largura) * altura * 4), mascara(size_t(largura) * altura) {}
    uint8_t* px(uint32_t x, uint32_t y) { return &rgba[(size_t(y) * w + x) * 4]; }
    void buraco(uint32_t x0, uint32_t y0, uint32_t x1, uint32_t y1) {
        for (uint32_t y = y0; y < y1; ++y)
            for (uint32_t x = x0; x < x1; ++x) mascara[size_t(y) * w + x] = 1;
    }
};

void rampa() {
    Imagem im(64, 48);
    for (uint32_t y = 0; y < im.h; ++y)
        for (uint32_t x = 0; x < im.w; ++x) {
            uint8_t* p = im.px(x, y);
            p[0] = uint8_t(40 + 2 * x);
            p[1] = uint8_t(30 + 3 * y);
            p[2] = 200;
            p[3] = 255;
        }
    const auto original = im.rgba;
    im.buraco(24, 16, 36, 28);
    // Suja o buraco: o resultado não pode depender do que havia ali.
    for (size_t i = 0; i < im.mascara.size(); ++i)
        if (im.mascara[i]) im.rgba[i * 4] = im.rgba[i * 4 + 1] = im.rgba[i * 4 + 2] = 0;
    conferir(slt_image_inpaint(im.rgba.data(), im.w, im.h, im.mascara.data(), 5) == SLT_OK, "rampa: preencheu");
    double erro = 0;
    int dentro = 0;
    bool foraIgual = true;
    for (size_t i = 0; i < im.mascara.size(); ++i) {
        for (int c = 0; c < 4; ++c) {
            const int d = std::abs(int(im.rgba[i * 4 + c]) - int(original[i * 4 + c]));
            if (im.mascara[i]) erro += d;
            else if (d != 0) foraIgual = false;
        }
        dentro += im.mascara[i];
    }
    erro /= dentro * 4.0;
    conferir(erro < 3.0, "rampa: erro médio no buraco", erro);
    conferir(foraIgual, "rampa: fora da máscara não muda");
    printf("rampa: erro médio %.2f em %d pixels\n", erro, dentro);
}

void bordaEntreDuasCores() {
    Imagem im(60, 40);
    for (uint32_t y = 0; y < im.h; ++y)
        for (uint32_t x = 0; x < im.w; ++x) {
            uint8_t* p = im.px(x, y);
            const bool esquerda = x < 30;
            p[0] = esquerda ? 220 : 20;
            p[1] = 40;
            p[2] = esquerda ? 20 : 220;
            p[3] = 255;
        }
    // Um buraco alto e estreito no meio da altura, cruzando a borda.
    im.buraco(22, 10, 38, 30);
    conferir(slt_image_inpaint(im.rgba.data(), im.w, im.h, im.mascara.data(), 5) == SLT_OK, "borda: preencheu");
    conferir(im.px(23, 20)[0] > 180 && im.px(23, 20)[2] < 60, "borda: lado esquerdo continua vermelho", im.px(23, 20)[0]);
    conferir(im.px(36, 20)[2] > 180 && im.px(36, 20)[0] < 60, "borda: lado direito continua azul", im.px(36, 20)[2]);
}

void argumentosRuins() {
    Imagem im(8, 8);
    conferir(slt_image_inpaint(nullptr, 8, 8, im.mascara.data(), 5) == SLT_ERROR_INVALID_ARGUMENT, "nulo");
    conferir(slt_image_inpaint(im.rgba.data(), 8, 8, im.mascara.data(), 0) == SLT_ERROR_INVALID_ARGUMENT, "raio 0");
    conferir(slt_image_inpaint(im.rgba.data(), 8, 8, im.mascara.data(), 65) == SLT_ERROR_INVALID_ARGUMENT, "raio 65");
    im.buraco(0, 0, 8, 8);
    conferir(slt_image_inpaint(im.rgba.data(), 8, 8, im.mascara.data(), 5) == SLT_ERROR_INVALID_ARGUMENT, "tudo marcado");
    Imagem vazio(8, 8);
    conferir(slt_image_inpaint(vazio.rgba.data(), 8, 8, vazio.mascara.data(), 5) == SLT_OK, "nada marcado");
    conferir((slt_get_capabilities() & SLT_CAP_IMAGE_INPAINT) != 0, "capacidade anunciada");
    conferir((slt_get_api_version() >> 16) == 1u && (slt_get_api_version() & 0xFFFFu) >= 6u, "ABI compatível com 1.6");
}

void tempo() {
    Imagem im(1024, 1024);
    for (size_t i = 0; i < im.rgba.size(); ++i) im.rgba[i] = uint8_t((i * 2654435761u) >> 24);
    im.buraco(480, 480, 544, 544);
    const auto inicio = std::chrono::steady_clock::now();
    conferir(slt_image_inpaint(im.rgba.data(), im.w, im.h, im.mascara.data(), 5) == SLT_OK, "tempo: preencheu");
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - inicio).count();
    printf("1024×1024 com buraco 64×64: %.1f ms\n", ms);
    conferir(ms < 3000, "tempo: abaixo de 3 s", ms);
}

}  // namespace

int main() {
    rampa();
    bordaEntreDuasCores();
    argumentosRuins();
    tempo();
    if (falhas == 0) printf("imagem: tudo certo\n");
    return falhas == 0 ? 0 : 1;
}

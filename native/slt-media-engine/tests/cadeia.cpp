// Restaurador v4 (ABI 1.5), pela ABI pública: a medição BS.1770 e as duas metades da cadeia
// offline, em sinais sintéticos com o defeito conhecido.
#include <stdio.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>

#include "slt_media_api.h"

namespace {

constexpr uint32_t TAXA = 48000;
constexpr double PI = 3.14159265358979323846;
int falhas = 0;

void conferir(bool ok, const char* oque, double valor = NAN) {
    if (!ok) {
        if (std::isnan(valor)) printf("FALHOU: %s\n", oque);
        else printf("FALHOU: %s (%.3f)\n", oque, valor);
        falhas += 1;
    }
}

uint32_t semente = 777;
float aleatorio() {
    semente = semente * 1664525u + 1013904223u;
    return static_cast<float>(semente >> 8) / 8388608.0f - 1.0f;
}

std::vector<float> seno(double f, double amplitude, double segundos, double fase = 0) {
    std::vector<float> x(static_cast<size_t>(segundos * TAXA));
    for (size_t i = 0; i < x.size(); ++i) x[i] = static_cast<float>(amplitude * std::sin(2 * PI * f * static_cast<double>(i) / TAXA + fase));
    return x;
}

std::vector<float> ruidoBranco(double amplitude, double segundos) {
    std::vector<float> x(static_cast<size_t>(segundos * TAXA));
    for (auto& v : x) v = static_cast<float>(amplitude * aleatorio());
    return x;
}

/** Passa-baixas de 8ª ordem (quatro biquads Butterworth iguais), para simular banda curta. */
void passaBaixas(std::vector<float>& x, double fc) {
    const double w0 = 2 * PI * fc / TAXA, alfa = std::sin(w0) / (2 * 0.7071), a0 = 1 + alfa;
    const double b0 = (1 - std::cos(w0)) / 2 / a0, b1 = (1 - std::cos(w0)) / a0, b2 = b0;
    const double a1 = -2 * std::cos(w0) / a0, a2 = (1 - alfa) / a0;
    for (int k = 0; k < 4; ++k) {
        double z1 = 0, z2 = 0;
        for (auto& v : x) {
            const double y = b0 * v + z1;
            z1 = b1 * v - a1 * y + z2;
            z2 = b2 * v - a2 * y;
            v = static_cast<float>(y);
        }
    }
}

double rms(const std::vector<float>& x) {
    double s = 0;
    for (float v : x) s += static_cast<double>(v) * v;
    return std::sqrt(s / static_cast<double>(x.size()));
}

double nivelDoSeno(const std::vector<float>& x, size_t de, size_t ate, double f) {
    double c = 0, s = 0;
    for (size_t i = de; i < ate; ++i) {
        c += x[i] * std::cos(2 * PI * f * static_cast<double>(i) / TAXA);
        s += x[i] * std::sin(2 * PI * f * static_cast<double>(i) / TAXA);
    }
    return 2 * std::sqrt(c * c + s * s) / static_cast<double>(ate - de);
}

std::vector<float> medir(const std::vector<float>& l, const std::vector<float>* r) {
    std::vector<float> m(SLT_MEASURE_FIELDS, 0.0f);
    conferir(slt_audio_measure(TAXA, l.data(), r != nullptr ? r->data() : nullptr, static_cast<uint32_t>(l.size()), m.data(), SLT_MEASURE_FIELDS) == SLT_OK, "medir");
    return m;
}

void versao() {
    conferir((slt_get_api_version() & 0xFFFFu) >= 5, "ABI 1.5");
    conferir((slt_get_capabilities() & SLT_CAP_AUDIO_CHAIN) != 0, "capacidade da cadeia");
    float m[SLT_MEASURE_FIELDS];
    conferir(slt_audio_measure(100, nullptr, nullptr, 0, m, SLT_MEASURE_FIELDS) == SLT_ERROR_INVALID_ARGUMENT, "medição recusa argumento ruim");
    std::vector<float> x = seno(440, 0.1, 1);
    float p[3] = {};
    conferir(slt_audio_chain_pre(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, 3, nullptr, 0) == SLT_ERROR_INVALID_ARGUMENT, "pre recusa parâmetros de menos");
    conferir(slt_audio_chain_post(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, 3, nullptr, 0) == SLT_ERROR_INVALID_ARGUMENT, "post recusa parâmetros de menos");
}

/** BS.1770: seno de 997 Hz a 0 dBFS num canal mede −3,01 LUFS (nos dois, 0 LUFS). */
void loudness() {
    const std::vector<float> l = seno(997, 0.1, 10), r = l;
    const std::vector<float> m = medir(l, &r);
    conferir(std::fabs(m[SLT_MEASURE_LOUDNESS_LUFS] - (-20.0)) < 0.2, "loudness de seno estéreo de 997 Hz a −20 dBFS", m[SLT_MEASURE_LOUDNESS_LUFS]);
    const float mono = medir(l, nullptr)[SLT_MEASURE_LOUDNESS_LUFS];
    conferir(std::fabs(mono - (-23.01)) < 0.2, "loudness de seno mono de 997 Hz a −20 dBFS", mono);
    // Pico verdadeiro: seno em fs/4 com fase de 45° tem amostras em 0,707 e pico real em 1.
    const std::vector<float> q = seno(TAXA / 4.0, 0.5, 2, PI / 4);
    const std::vector<float> mq = medir(q, nullptr);
    conferir(mq[SLT_MEASURE_TRUE_PEAK_DB] > 20 * std::log10(0.5) - 0.3, "pico verdadeiro acha o pico entre amostras", mq[SLT_MEASURE_TRUE_PEAK_DB]);
    // Ruído branco não tem plateia (canais iguais), ruído independente tem.
    const std::vector<float> a = ruidoBranco(0.2, 5), b = ruidoBranco(0.2, 5);
    conferir(medir(a, &a)[SLT_MEASURE_CROWD] < 0.05, "canais iguais não são plateia");
    conferir(medir(a, &b)[SLT_MEASURE_CROWD] > 0.8, "canais independentes são plateia");
}

void banda() {
    std::vector<float> x = ruidoBranco(0.3, 6);
    passaBaixas(x, 11000);
    const std::vector<float> m = medir(x, nullptr);
    conferir(m[SLT_MEASURE_BANDWIDTH_HZ] > 10000 && m[SLT_MEASURE_BANDWIDTH_HZ] < 17000, "banda de ruído cortado em 11 kHz", m[SLT_MEASURE_BANDWIDTH_HZ]);
    const std::vector<float> cheio = medir(ruidoBranco(0.3, 6), nullptr);
    conferir(cheio[SLT_MEASURE_BANDWIDTH_HZ] > 22000, "banda de ruído cheio", cheio[SLT_MEASURE_BANDWIDTH_HZ]);
    // Terços: ruído branco tem o mesmo nível por banda da FFT em todos os terços.
    conferir(std::fabs(cheio[SLT_MEASURE_THIRD_FIRST + 21]) < 1.5, "ruído branco é plano por terço (8 kHz)", cheio[SLT_MEASURE_THIRD_FIRST + 21]);
}

void zumbido() {
    std::vector<float> x = ruidoBranco(0.05, 8);
    for (size_t i = 0; i < x.size(); ++i)
        for (int k = 1; k <= 5; ++k) x[i] += static_cast<float>(0.02 / k * std::sin(2 * PI * 60 * k * static_cast<double>(i) / TAXA));
    std::vector<float> m = medir(x, nullptr);
    conferir(m[SLT_MEASURE_HUM_HZ] == 60.0f, "zumbido de 60 Hz achado", m[SLT_MEASURE_HUM_HZ]);
    conferir(m[SLT_MEASURE_HUM_DB] > 10, "zumbido proeminente", m[SLT_MEASURE_HUM_DB]);
    const double antes = nivelDoSeno(x, TAXA, x.size() - TAXA, 60);
    float p[SLT_CHAIN_PRE_PARAMS] = {};
    p[SLT_CHAIN_DEHUM] = 1;
    float rel[SLT_CHAIN_PRE_REPORT] = {};
    conferir(slt_audio_chain_pre(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, SLT_CHAIN_PRE_PARAMS, rel, SLT_CHAIN_PRE_REPORT) == SLT_OK, "pre com zumbido");
    const double depois = nivelDoSeno(x, TAXA, x.size() - TAXA, 60);
    conferir(20 * std::log10(depois / antes) < -15, "60 Hz cai mais de 15 dB", 20 * std::log10(depois / antes));
    conferir(rel[SLT_CHAIN_REPORT_HUM_NOTCHES] >= 3, "rejeita-faixas nas harmônicas", rel[SLT_CHAIN_REPORT_HUM_NOTCHES]);
    conferir(rel[SLT_CHAIN_REPORT_HUM_AFTER_DB] < rel[SLT_CHAIN_REPORT_HUM_BEFORE_DB] - 6, "zumbido medido depois cai", rel[SLT_CHAIN_REPORT_HUM_AFTER_DB]);
    // Sem zumbido, nada de filtro.
    std::vector<float> limpo = ruidoBranco(0.05, 8);
    float rel2[SLT_CHAIN_PRE_REPORT] = {};
    slt_audio_chain_pre(TAXA, limpo.data(), nullptr, static_cast<uint32_t>(limpo.size()), p, SLT_CHAIN_PRE_PARAMS, rel2, SLT_CHAIN_PRE_REPORT);
    conferir(rel2[SLT_CHAIN_REPORT_HUM_NOTCHES] == 0, "sem zumbido, nenhum rejeita-faixa", rel2[SLT_CHAIN_REPORT_HUM_NOTCHES]);
}

void recorte() {
    const std::vector<float> original = seno(220, 0.9, 2);
    std::vector<float> x = original;
    for (auto& v : x) v = std::clamp(v, -0.6f, 0.6f);
    double erroAntes = 0, erroDepois = 0;
    for (size_t i = 0; i < x.size(); ++i) erroAntes += (x[i] - original[i]) * (x[i] - original[i]);
    float p[SLT_CHAIN_PRE_PARAMS] = {};
    p[SLT_CHAIN_DECLIP] = 1;
    float rel[SLT_CHAIN_PRE_REPORT] = {};
    conferir(slt_audio_chain_pre(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, SLT_CHAIN_PRE_PARAMS, rel, SLT_CHAIN_PRE_REPORT) == SLT_OK, "pre com recorte");
    for (size_t i = 0; i < x.size(); ++i) erroDepois += (x[i] - original[i]) * (x[i] - original[i]);
    conferir(rel[SLT_CHAIN_REPORT_CLIPS] > 100, "trechos recortados refeitos", rel[SLT_CHAIN_REPORT_CLIPS]);
    conferir(erroDepois < 0.5 * erroAntes, "o recorte refeito fica mais perto do original", erroDepois / erroAntes);
    float pico = 0;
    for (float v : x) pico = std::max(pico, std::fabs(v));
    conferir(pico > 0.7f && pico < 1.3f, "o topo volta acima do platô", pico);
}

void ruido() {
    // Notas que trocam (440 e 660 Hz a cada 0,25 s) e ruído branco 26 dB abaixo: o piso de
    // cada banda é o ruído, e a nota passa.
    const size_t n = static_cast<size_t>(10.0 * TAXA);
    std::vector<float> limpo(n), x(n);
    for (size_t i = 0; i < n; ++i) {
        const double f = (i / (TAXA / 4)) % 2 == 0 ? 440 : 660;
        limpo[i] = static_cast<float>(0.3 * std::sin(2 * PI * f * static_cast<double>(i) / TAXA));
        x[i] = limpo[i] + 0.03f * aleatorio();
    }
    std::vector<float> antes = x;
    float p[SLT_CHAIN_PRE_PARAMS] = {};
    p[SLT_CHAIN_NOISE] = 0.5f;
    float rel[SLT_CHAIN_PRE_REPORT] = {};
    conferir(slt_audio_chain_pre(TAXA, x.data(), nullptr, static_cast<uint32_t>(n), p, SLT_CHAIN_PRE_PARAMS, rel, SLT_CHAIN_PRE_REPORT) == SLT_OK, "pre com ruído");
    double ea = 0, ed = 0;
    for (size_t i = TAXA; i + TAXA < n; ++i) {
        ea += (antes[i] - limpo[i]) * (antes[i] - limpo[i]);
        ed += (x[i] - limpo[i]) * (x[i] - limpo[i]);
    }
    conferir(10 * std::log10(ed / ea) < -3, "erro cai mais de 3 dB", 10 * std::log10(ed / ea));
    conferir(rel[SLT_CHAIN_REPORT_NOISE_DB] < -0.5f && rel[SLT_CHAIN_REPORT_NOISE_DB] >= -12.01f, "redução média informada", rel[SLT_CHAIN_REPORT_NOISE_DB]);
    // Sem dose, o sinal não muda.
    std::vector<float> y = antes;
    p[SLT_CHAIN_NOISE] = 0;
    slt_audio_chain_pre(TAXA, y.data(), nullptr, static_cast<uint32_t>(n), p, SLT_CHAIN_PRE_PARAMS, nullptr, 0);
    conferir(std::equal(y.begin(), y.end(), antes.begin()), "tudo desligado não muda nada");
}

void equalizacao() {
    // Ruído branco é bem mais brilhante que a curva-alvo: o autoEQ tira agudo (até −8 dB).
    std::vector<float> x = ruidoBranco(0.1, 8);
    const float antes = medir(x, nullptr)[SLT_MEASURE_THIRD_FIRST + 21];
    float p[SLT_CHAIN_POST_PARAMS] = {};
    p[SLT_CHAIN_EQ] = 1;
    float rel[SLT_CHAIN_POST_REPORT] = {};
    conferir(slt_audio_chain_post(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT) == SLT_OK, "post com EQ");
    const float depois = medir(x, nullptr)[SLT_MEASURE_THIRD_FIRST + 21];
    conferir(depois < antes - 5, "8 kHz desce em direção à curva", depois - antes);
    conferir(depois > antes - 10, "a correção respeita o limite de −8 dB", depois - antes);
    conferir(rel[SLT_CHAIN_REPORT_EQ_MAX_DB] <= 9.01f, "correção máxima dentro dos limites", rel[SLT_CHAIN_REPORT_EQ_MAX_DB]);
    // Banda curta: nada sobe acima de 0,9 × a banda (não há o que subir).
    std::vector<float> curto = ruidoBranco(0.1, 8);
    passaBaixas(curto, 4000);
    const float altoAntes = medir(curto, nullptr)[SLT_MEASURE_THIRD_FIRST + 22];
    slt_audio_chain_post(TAXA, curto.data(), nullptr, static_cast<uint32_t>(curto.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT);
    const float altoDepois = medir(curto, nullptr)[SLT_MEASURE_THIRD_FIRST + 22];
    conferir(altoDepois <= altoAntes + 0.5f, "nada sobe acima da banda", altoDepois - altoAntes);
}

void exciter() {
    std::vector<float> x = ruidoBranco(0.1, 4);
    passaBaixas(x, 6000);  // com a curvatura da bilinear, −50 dB em ~10,6 kHz
    float p[SLT_CHAIN_POST_PARAMS] = {};
    p[SLT_CHAIN_EXCITER] = 1;
    float rel[SLT_CHAIN_POST_REPORT] = {};
    slt_audio_chain_post(TAXA, x.data(), nullptr, static_cast<uint32_t>(x.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT);
    conferir(rel[SLT_CHAIN_REPORT_EXCITER] == 1, "exciter liga com banda de ~10 kHz", rel[SLT_CHAIN_REPORT_BANDWIDTH_HZ]);
    std::vector<float> estreito = ruidoBranco(0.1, 4);
    passaBaixas(estreito, 2500);
    slt_audio_chain_post(TAXA, estreito.data(), nullptr, static_cast<uint32_t>(estreito.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT);
    conferir(rel[SLT_CHAIN_REPORT_EXCITER] == 0, "exciter não inventa agudo sobre microfone ruim", rel[SLT_CHAIN_REPORT_BANDWIDTH_HZ]);
    std::vector<float> cheio = ruidoBranco(0.1, 4);
    slt_audio_chain_post(TAXA, cheio.data(), nullptr, static_cast<uint32_t>(cheio.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT);
    conferir(rel[SLT_CHAIN_REPORT_EXCITER] == 0, "exciter desnecessário com banda cheia", rel[SLT_CHAIN_REPORT_BANDWIDTH_HZ]);
}

void volume() {
    // Música alta com picos: −14 LUFS e teto de −1 dBTP.
    std::vector<float> l(static_cast<size_t>(10.0 * TAXA)), r(l.size());
    for (size_t i = 0; i < l.size(); ++i) {
        const double t = static_cast<double>(i) / TAXA;
        const double ataque = std::fmod(t, 0.5) < 0.01 ? 6.0 : 1.0;  // "bateria"
        l[i] = static_cast<float>(0.25 * ataque * std::sin(2 * PI * 330 * t) + 0.05 * aleatorio());
        r[i] = static_cast<float>(0.25 * ataque * std::sin(2 * PI * 330 * t + 0.3) + 0.05 * aleatorio());
    }
    float p[SLT_CHAIN_POST_PARAMS] = {};
    p[SLT_CHAIN_TARGET_LUFS] = -14;
    p[SLT_CHAIN_CEILING_DBTP] = -1;
    float rel[SLT_CHAIN_POST_REPORT] = {};
    conferir(slt_audio_chain_post(TAXA, l.data(), r.data(), static_cast<uint32_t>(l.size()), p, SLT_CHAIN_POST_PARAMS, rel, SLT_CHAIN_POST_REPORT) == SLT_OK, "post com volume");
    const std::vector<float> m = medir(l, &r);
    conferir(std::fabs(m[SLT_MEASURE_LOUDNESS_LUFS] + 14) < 1.0, "−14 LUFS", m[SLT_MEASURE_LOUDNESS_LUFS]);
    conferir(m[SLT_MEASURE_TRUE_PEAK_DB] <= -0.9f, "teto de −1 dBTP", m[SLT_MEASURE_TRUE_PEAK_DB]);
    conferir(std::fabs(rel[SLT_CHAIN_REPORT_LUFS_AFTER] - m[SLT_MEASURE_LOUDNESS_LUFS]) < 0.05, "relatório confere com a medição");
    conferir(rel[SLT_CHAIN_REPORT_LIMITER_DB] < 0, "o limitador agiu nos ataques", rel[SLT_CHAIN_REPORT_LIMITER_DB]);
    // "Manter o volume": sem alvo o loudness não muda (só o teto pode tirar um pouco).
    std::vector<float> baixo = seno(500, 0.05, 5);
    const float antes = medir(baixo, nullptr)[SLT_MEASURE_LOUDNESS_LUFS];
    float q[SLT_CHAIN_POST_PARAMS] = {};
    slt_audio_chain_post(TAXA, baixo.data(), nullptr, static_cast<uint32_t>(baixo.size()), q, SLT_CHAIN_POST_PARAMS, nullptr, 0);
    conferir(std::fabs(medir(baixo, nullptr)[SLT_MEASURE_LOUDNESS_LUFS] - antes) < 0.01, "sem alvo o volume fica");
    // Cadeia completa num sinal sem defeito não estoura nem some.
    conferir(rms(baixo) > 0.03, "sinal preservado");
}

/** A cadeia inteira em 3 minutos estéreo: RTF (tempo ÷ duração), para o aviso de tempo. */
void desempenho() {
    const double segundos = 180;
    std::vector<float> l = ruidoBranco(0.05, segundos), r = ruidoBranco(0.05, segundos);
    for (size_t i = 0; i < l.size(); ++i) {
        const double t = static_cast<double>(i) / TAXA;
        const float musica = static_cast<float>(0.3 * std::sin(2 * PI * (220 + 110 * std::floor(std::fmod(t, 4.0))) * t) + 0.01 * std::sin(2 * PI * 60 * t));
        l[i] += musica;
        r[i] += musica;
    }
    const auto inicio = std::chrono::steady_clock::now();
    std::vector<float> m = medir(l, &r);
    float pre[SLT_CHAIN_PRE_PARAMS] = {30, 1, 0, 1, 0.5f, 0};
    float pos[SLT_CHAIN_POST_PARAMS] = {1, 0, 1, -14, -1};
    const uint32_t n = static_cast<uint32_t>(l.size());
    conferir(slt_audio_chain_pre(TAXA, l.data(), r.data(), n, pre, SLT_CHAIN_PRE_PARAMS, nullptr, 0) == SLT_OK, "pre de 3 minutos");
    conferir(slt_audio_chain_post(TAXA, l.data(), r.data(), n, pos, SLT_CHAIN_POST_PARAMS, nullptr, 0) == SLT_OK, "post de 3 minutos");
    const double gasto = std::chrono::duration<double>(std::chrono::steady_clock::now() - inicio).count();
    printf("cadeia: 3 min estéreo em %.2f s (RTF %.3f)\n", gasto, gasto / segundos);
#ifndef SLT_TEST_SANITIZED
    conferir(gasto / segundos < 0.5, "RTF abaixo de 0,5 (seção 8 do plano)", gasto / segundos);
#endif
    conferir(std::all_of(l.begin(), l.end(), [](float v) { return std::isfinite(v); }), "amostras finitas");
}

}  // namespace

int main() {
    versao();
    loudness();
    banda();
    zumbido();
    recorte();
    ruido();
    equalizacao();
    exciter();
    volume();
    desempenho();
    printf("cadeia: %d falhas\n", falhas);
    return falhas == 0 ? 0 : 1;
}

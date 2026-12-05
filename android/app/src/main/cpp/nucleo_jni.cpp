#include <jni.h>
#include <cstdint>
#include <cstdio>

#include "slt_media_api.h"

#define JNI_NUCLEO(nome) Java_br_com_smellsliketech_converter_musica_NucleoJni_##nome

namespace {
template<class T> T* ponteiro(jlong valor) {
    return reinterpret_cast<T*>(static_cast<intptr_t>(valor));
}

jlong handle(const void* valor) {
    return static_cast<jlong>(reinterpret_cast<intptr_t>(valor));
}

template<class T> T* direto(JNIEnv* env, jobject buffer, jlong elementos) {
    if (buffer == nullptr || elementos <= 0 ||
        env->GetDirectBufferCapacity(buffer) / static_cast<jlong>(sizeof(T)) < elementos) return nullptr;
    auto* endereco = env->GetDirectBufferAddress(buffer);
    return reinterpret_cast<uintptr_t>(endereco) % alignof(T) == 0 ? static_cast<T*>(endereco) : nullptr;
}

class Bytes {
    JNIEnv* env;
    jbyteArray vetor;
public:
    const jbyte* dados;
    Bytes(JNIEnv* env_, jbyteArray vetor_) : env(env_), vetor(vetor_),
        dados(vetor == nullptr ? nullptr : env->GetByteArrayElements(vetor, nullptr)) {}
    ~Bytes() {
        if (dados != nullptr) env->ReleaseByteArrayElements(vetor, const_cast<jbyte*>(dados), JNI_ABORT);
    }
    const char* texto() const { return reinterpret_cast<const char*>(dados); }
    jsize tamanho() const { return vetor == nullptr ? 0 : env->GetArrayLength(vetor); }
    const char* terminadoEmZero() const {
        const jsize n = tamanho();
        return dados != nullptr && n > 0 && dados[n - 1] == 0 ? texto() : nullptr;
    }
};

jlongArray inteiros(JNIEnv* env, const jlong* valores, jsize n) {
    jlongArray resultado = env->NewLongArray(n);
    if (resultado != nullptr) env->SetLongArrayRegion(resultado, 0, n, valores);
    return resultado;
}

template<class T, size_t N> jlongArray inteiros(JNIEnv* env, const T (&valores)[N]) {
    jlong convertidos[N];
    for (size_t i = 0; i < N; ++i) convertidos[i] = static_cast<jlong>(valores[i]);
    return inteiros(env, convertidos, N);
}
}

extern "C" {

JNIEXPORT jint JNICALL JNI_NUCLEO(versao)(JNIEnv*, jobject) { return slt_get_api_version(); }
JNIEXPORT jint JNICALL JNI_NUCLEO(capacidades)(JNIEnv*, jobject) { return slt_get_capabilities(); }
JNIEXPORT jint JNICALL JNI_NUCLEO(backends)(JNIEnv*, jobject) { return slt_device_backends(); }

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarStftComplexa)(JNIEnv*, jobject, jint janela, jint passo, jint n) {
    return handle(slt_complex_stft_create(janela, passo, n));
}

JNIEXPORT void JNICALL JNI_NUCLEO(destruirStftComplexa)(JNIEnv*, jobject, jlong stft) {
    slt_complex_stft_destroy(ponteiro<slt_complex_stft_handle>(stft));
}

JNIEXPORT jint JNICALL JNI_NUCLEO(tamanhoStftComplexa)(JNIEnv*, jobject, jlong stft) {
    return static_cast<jint>(slt_complex_stft_size(ponteiro<slt_complex_stft_handle>(stft)));
}

JNIEXPORT jint JNICALL JNI_NUCLEO(analisarStftComplexa)(JNIEnv* env, jobject, jlong stft, jint n,
                                                        jobject esquerda, jobject direita, jobject espectro, jint tamanho) {
    return slt_complex_stft_analyze(ponteiro<slt_complex_stft_handle>(stft),
        direto<float>(env, esquerda, n), direto<float>(env, direita, n), n, direto<float>(env, espectro, tamanho), tamanho);
}

JNIEXPORT jint JNICALL JNI_NUCLEO(sintetizarStftComplexa)(JNIEnv* env, jobject, jlong stft, jobject espectro,
    jobject mascara, jint tamanho, jboolean zerarDc, jobject esquerda, jobject direita, jint n) {
    const float* ganhos = direto<float>(env, mascara, tamanho);
    if (mascara != nullptr && ganhos == nullptr) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_complex_stft_synthesize(ponteiro<slt_complex_stft_handle>(stft), direto<float>(env, espectro, tamanho),
        ganhos, tamanho, zerarDc ? 1u : 0u, direto<float>(env, esquerda, n), direto<float>(env, direita, n), n);
}

JNIEXPORT jint JNICALL JNI_NUCLEO(reconciliarRock)(JNIEnv* env, jobject, jlong stft, jobject espectro,
    jint tamanho, jobject mascaras, jint quantidade, jint intensidade) {
    return slt_rock_precision_masks(ponteiro<slt_complex_stft_handle>(stft), direto<float>(env, espectro, tamanho),
        tamanho, direto<float>(env, mascaras, quantidade), quantidade, intensidade);
}

JNIEXPORT jint JNICALL JNI_NUCLEO(presencaRock)(JNIEnv* env, jobject, jobject referenciaE, jobject referenciaD,
    jobject faixaE, jobject faixaD, jint quadros) {
    uint32_t estado = 0;
    const auto resultado = slt_rock_presence(direto<float>(env, referenciaE, quadros), direto<float>(env, referenciaD, quadros),
        direto<float>(env, faixaE, quadros), direto<float>(env, faixaD, quadros), quadros, &estado);
    return resultado == SLT_OK ? static_cast<jint>(estado) : -static_cast<jint>(resultado);
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarMixer)(JNIEnv*, jobject, jint taxa) {
    return handle(slt_mixer_create(taxa));
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirMixer)(JNIEnv*, jobject, jlong mixer) {
    slt_mixer_destroy(ponteiro<slt_mixer_handle>(mixer));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(fonte)(JNIEnv* env, jobject, jlong mixer, jbyteArray id,
                                        jobject esquerda, jobject direita, jint quadros) {
    const Bytes chave(env, id);
    const float* e = direto<float>(env, esquerda, quadros);
    const float* d = direto<float>(env, direita, quadros);
    if (e == nullptr || (direita != nullptr && d == nullptr)) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_mixer_set_source(ponteiro<slt_mixer_handle>(mixer), chave.terminadoEmZero(), e, d, quadros);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(projeto)(JNIEnv* env, jobject, jlong mixer, jbyteArray json) {
    const Bytes texto(env, json);
    return slt_mixer_set_project(ponteiro<slt_mixer_handle>(mixer), texto.texto(), texto.tamanho());
}
JNIEXPORT jint JNICALL JNI_NUCLEO(removerFonte)(JNIEnv* env, jobject, jlong mixer, jbyteArray id) {
    const Bytes chave(env, id);
    return slt_mixer_set_source(ponteiro<slt_mixer_handle>(mixer), chave.terminadoEmZero(), nullptr, nullptr, 0);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(atualizarMixer)(JNIEnv*, jobject, jlong mixer) {
    return slt_mixer_refresh(ponteiro<slt_mixer_handle>(mixer));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(renderizar)(JNIEnv* env, jobject, jlong mixer, jlong inicio,
                                              jint quadros, jobject esquerda, jobject direita) {
    return slt_mixer_render(ponteiro<slt_mixer_handle>(mixer), inicio, quadros,
        direto<float>(env, esquerda, quadros), direto<float>(env, direita, quadros), nullptr);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(tocar)(JNIEnv*, jobject, jlong mixer, jlong posicao) {
    return slt_mixer_play(ponteiro<slt_mixer_handle>(mixer), posicao);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(parar)(JNIEnv*, jobject, jlong mixer) {
    return slt_mixer_stop(ponteiro<slt_mixer_handle>(mixer));
}
JNIEXPORT jlong JNICALL JNI_NUCLEO(posicao)(JNIEnv*, jobject, jlong mixer) {
    return slt_mixer_position(ponteiro<slt_mixer_handle>(mixer));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(loop)(JNIEnv*, jobject, jlong mixer, jlong inicio, jlong fim) {
    return slt_mixer_set_loop(ponteiro<slt_mixer_handle>(mixer), inicio, fim);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(metronomo)(JNIEnv*, jobject, jlong mixer, jboolean ligado) {
    return slt_mixer_set_metronome(ponteiro<slt_mixer_handle>(mixer), ligado);
}
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(medidores)(JNIEnv* env, jobject, jlong mixer, jbyteArray id) {
    const Bytes chave(env, id);
    float valores[4];
    if (slt_mixer_meters(ponteiro<slt_mixer_handle>(mixer), chave.terminadoEmZero(), valores) != SLT_OK) return nullptr;
    jfloatArray resultado = env->NewFloatArray(4);
    if (resultado != nullptr) env->SetFloatArrayRegion(resultado, 0, 4, valores);
    return resultado;
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(abrirFluxo)(JNIEnv*, jobject, jlong mixer, jint saida,
                                               jint entrada, jboolean capturar, jint bloco) {
    if (saida < 0 || entrada < 0 || bloco < 0) return 0;
    char idSaida[12], idEntrada[12];
    snprintf(idSaida, sizeof(idSaida), "%d", saida);
    snprintf(idEntrada, sizeof(idEntrada), "%d", entrada);
    const slt_stream_config config = {sizeof(config), SLT_BACKEND_OBOE, idSaida, idEntrada,
        capturar, 0, static_cast<uint32_t>(bloco), 0};
    slt_stream_handle* fluxo = nullptr;
    const slt_result resultado = slt_stream_open(&config, ponteiro<slt_mixer_handle>(mixer), &fluxo);
    return resultado == SLT_OK ? handle(fluxo) : 0;
}
JNIEXPORT void JNICALL JNI_NUCLEO(fecharFluxo)(JNIEnv*, jobject, jlong fluxo) {
    slt_stream_close(ponteiro<slt_stream_handle>(fluxo));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(iniciarFluxo)(JNIEnv*, jobject, jlong fluxo) {
    return slt_stream_start(ponteiro<slt_stream_handle>(fluxo));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(pararFluxo)(JNIEnv*, jobject, jlong fluxo) {
    return slt_stream_stop(ponteiro<slt_stream_handle>(fluxo));
}
JNIEXPORT jlongArray JNICALL JNI_NUCLEO(info)(JNIEnv* env, jobject, jlong fluxo) {
    slt_stream_info info = {};
    if (slt_stream_get_info(ponteiro<slt_stream_handle>(fluxo), &info) != SLT_OK) return nullptr;
    const uint32_t valores[] = {info.backend, info.sample_rate, info.buffer_frames, info.output_channels,
        info.input_channels, info.output_latency_frames, info.input_latency_frames, info.running,
        info.lost, info.low_latency};
    return inteiros(env, valores);
}
JNIEXPORT jlongArray JNICALL JNI_NUCLEO(estatisticas)(JNIEnv* env, jobject, jlong fluxo) {
    slt_stream_stats stats = {};
    if (slt_stream_get_stats(ponteiro<slt_stream_handle>(fluxo), &stats) != SLT_OK) return nullptr;
    const uint64_t valores[] = {stats.callbacks, stats.frames, stats.xruns, stats.max_callback_us,
        stats.average_callback_us, stats.capture_overflows};
    return inteiros(env, valores);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(captura)(JNIEnv*, jobject, jlong fluxo, jboolean ligar) {
    return slt_stream_capture(ponteiro<slt_stream_handle>(fluxo), ligar);
}
JNIEXPORT jlongArray JNICALL JNI_NUCLEO(ler)(JNIEnv* env, jobject, jlong fluxo, jint capacidade,
                                           jobject esquerda, jobject direita) {
    float* e = direto<float>(env, esquerda, capacidade);
    float* d = direto<float>(env, direita, capacidade);
    if (e == nullptr || d == nullptr) return nullptr;
    int64_t posicao = -1;
    const auto n = slt_stream_read(ponteiro<slt_stream_handle>(fluxo), e, d, capacidade, &posicao);
    const int64_t valores[] = {n, posicao};
    return inteiros(env, valores);
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarRestaurador)(JNIEnv*, jobject, jint taxa, jint perfil, jfloat intensidade) {
    const slt_restorer_config config = {sizeof(config), static_cast<uint32_t>(taxa),
        static_cast<uint32_t>(perfil), intensidade};
    return handle(slt_restorer_create(&config));
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirRestaurador)(JNIEnv*, jobject, jlong restaurador) {
    slt_restorer_destroy(ponteiro<slt_restorer_handle>(restaurador));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(restaurar)(JNIEnv* env, jobject, jlong restaurador, jint n,
                                            jobject esquerda, jobject direita) {
    float* e = direto<float>(env, esquerda, n);
    float* d = direto<float>(env, direita, n);
    if (e == nullptr || (direita != nullptr && d == nullptr)) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_restorer_process(ponteiro<slt_restorer_handle>(restaurador), e, d, n);
}
JNIEXPORT jfloat JNICALL JNI_NUCLEO(ganhoDaRestauracao)(JNIEnv*, jobject, jlong restaurador) {
    float ganho = 0;
    slt_restorer_matching_gain(ponteiro<slt_restorer_handle>(restaurador), &ganho);
    return ganho;
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarSeparador)(JNIEnv*, jobject, jlong amostras, jint fft, jint passo,
                                                  jint porTrecho, jint bandas, jint instrumentos, jint saidas,
                                                  jboolean refinada) {
    if (amostras <= 0 || fft <= 0 || passo <= 0 || porTrecho <= 0 || bandas <= 0 || instrumentos <= 0 || saidas <= 0) return 0;
    const slt_separator_config config = {sizeof(config), static_cast<uint64_t>(amostras),
        static_cast<uint32_t>(fft), static_cast<uint32_t>(passo), static_cast<uint32_t>(porTrecho),
        static_cast<uint32_t>(bandas), static_cast<uint32_t>(instrumentos), static_cast<uint32_t>(saidas),
        refinada ? SLT_MASK_REFINED : SLT_MASK_LEGACY};
    return handle(slt_separator_create(&config));
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirSeparador)(JNIEnv*, jobject, jlong separador) {
    slt_separator_destroy(ponteiro<slt_separator_handle>(separador));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(trechos)(JNIEnv*, jobject, jlong separador) {
    return slt_separator_chunk_count(ponteiro<slt_separator_handle>(separador));
}
JNIEXPORT jlongArray JNICALL JNI_NUCLEO(janela)(JNIEnv* env, jobject, jlong separador, jint trecho) {
    int64_t inicio;
    uint32_t amostras, quadros;
    if (slt_separator_chunk_window(ponteiro<slt_separator_handle>(separador), trecho, &inicio, &amostras, &quadros) != SLT_OK) return nullptr;
    const int64_t valores[] = {inicio, amostras, quadros};
    return inteiros(env, valores);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(analisar)(JNIEnv* env, jobject, jlong separador, jint trecho, jint n,
                                            jobject esquerda, jobject direita, jobject magnitude, jint tamanho) {
    return slt_separator_analyze(ponteiro<slt_separator_handle>(separador), trecho,
        direto<float>(env, esquerda, n), direto<float>(env, direita, n), n,
        direto<float>(env, magnitude, tamanho), tamanho);
}
JNIEXPORT jlongArray JNICALL JNI_NUCLEO(sintetizar)(JNIEnv* env, jobject, jlong separador, jint trecho, jint saida,
                                                   jobject estimativas, jint tamanho, jintArray instrumentos,
                                                   jobject esquerda, jobject direita, jint capacidade) {
    static_assert(sizeof(jint) == sizeof(uint32_t));
    const jsize quantos = env->GetArrayLength(instrumentos);
    jint* indices = env->GetIntArrayElements(instrumentos, nullptr);
    if (indices == nullptr) return nullptr;
    int64_t inicio;
    uint32_t n;
    const auto resultado = slt_separator_synthesize(ponteiro<slt_separator_handle>(separador), trecho, saida,
        direto<float>(env, estimativas, tamanho), tamanho, reinterpret_cast<const uint32_t*>(indices),
        quantos, direto<float>(env, esquerda, capacidade), direto<float>(env, direita, capacidade),
        capacidade, &inicio, &n);
    env->ReleaseIntArrayElements(instrumentos, indices, JNI_ABORT);
    if (resultado != SLT_OK) return nullptr;
    const int64_t valores[] = {inicio, n};
    return inteiros(env, valores);
}

}

// ---------------------------------------------------------------- ABI 1.2: refino dos agudos e restaurador

extern "C" {

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarRefinador)(JNIEnv*, jobject, jint taxa, jint faixas, jfloat corte, jfloat quanto) {
    if (taxa <= 0 || faixas <= 0) return 0;
    return handle(slt_stem_refiner_create(static_cast<uint32_t>(taxa), static_cast<uint32_t>(faixas), corte, quanto));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(latenciaDoRefinador)(JNIEnv*, jobject, jlong refinador) {
    return static_cast<jint>(slt_stem_refiner_latency(ponteiro<slt_stem_refiner_handle>(refinador)));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(refinar)(JNIEnv* env, jobject, jlong refinador, jobject planar, jint faixas, jint n) {
    float* p = direto<float>(env, planar, static_cast<jlong>(n) * 2 * faixas);
    if (p == nullptr) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_stem_refiner_process(ponteiro<slt_stem_refiner_handle>(refinador), p, static_cast<uint32_t>(n));
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirRefinador)(JNIEnv*, jobject, jlong refinador) {
    slt_stem_refiner_destroy(ponteiro<slt_stem_refiner_handle>(refinador));
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarAnalisador)(JNIEnv*, jobject, jint taxa) {
    return taxa <= 0 ? 0 : handle(slt_audio_analyzer_create(static_cast<uint32_t>(taxa)));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(alimentarAnalisador)(JNIEnv* env, jobject, jlong analisador, jobject esquerda, jobject direita, jint n) {
    float* e = direto<float>(env, esquerda, n);
    float* d = direto<float>(env, direita, n);
    if (e == nullptr || (direita != nullptr && d == nullptr)) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_audio_analyzer_feed(ponteiro<slt_audio_analyzer_handle>(analisador), e, d, static_cast<uint32_t>(n));
}
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(resultadoDoAnalisador)(JNIEnv* env, jobject, jlong analisador) {
    float valores[SLT_DIAGNOSIS_FIELDS] = {};
    if (slt_audio_analyzer_result(ponteiro<slt_audio_analyzer_handle>(analisador), valores, SLT_DIAGNOSIS_FIELDS) != SLT_OK) return nullptr;
    jfloatArray saida = env->NewFloatArray(SLT_DIAGNOSIS_FIELDS);
    if (saida != nullptr) env->SetFloatArrayRegion(saida, 0, SLT_DIAGNOSIS_FIELDS, valores);
    return saida;
}
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(perfilDoAnalisador)(JNIEnv* env, jobject, jlong analisador) {
    static thread_local float perfil[SLT_NOISE_PROFILE_BINS];
    if (slt_audio_analyzer_noise_profile(ponteiro<slt_audio_analyzer_handle>(analisador), perfil, SLT_NOISE_PROFILE_BINS) != SLT_OK) return nullptr;
    jfloatArray saida = env->NewFloatArray(SLT_NOISE_PROFILE_BINS);
    if (saida != nullptr) env->SetFloatArrayRegion(saida, 0, SLT_NOISE_PROFILE_BINS, perfil);
    return saida;
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirAnalisador)(JNIEnv*, jobject, jlong analisador) {
    slt_audio_analyzer_destroy(ponteiro<slt_audio_analyzer_handle>(analisador));
}

JNIEXPORT jlong JNICALL JNI_NUCLEO(criarReparo)(JNIEnv* env, jobject, jint taxa, jfloatArray parametros) {
    if (taxa <= 0 || parametros == nullptr) return 0;
    const jsize n = env->GetArrayLength(parametros);
    if (n <= 0 || n > SLT_REPAIR_PARAMS) return 0;
    float valores[SLT_REPAIR_PARAMS] = {};
    env->GetFloatArrayRegion(parametros, 0, n, valores);
    return handle(slt_audio_repair_create(static_cast<uint32_t>(taxa), valores, static_cast<uint32_t>(n)));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(perfilDoReparo)(JNIEnv* env, jobject, jlong reparo, jfloatArray perfil) {
    if (perfil == nullptr || env->GetArrayLength(perfil) != SLT_NOISE_PROFILE_BINS) return SLT_ERROR_INVALID_ARGUMENT;
    static thread_local float valores[SLT_NOISE_PROFILE_BINS];
    env->GetFloatArrayRegion(perfil, 0, SLT_NOISE_PROFILE_BINS, valores);
    return slt_audio_repair_set_noise_profile(ponteiro<slt_audio_repair_handle>(reparo), valores, SLT_NOISE_PROFILE_BINS);
}
JNIEXPORT jint JNICALL JNI_NUCLEO(latenciaDoReparo)(JNIEnv*, jobject, jlong reparo) {
    return static_cast<jint>(slt_audio_repair_latency(ponteiro<slt_audio_repair_handle>(reparo)));
}
JNIEXPORT jint JNICALL JNI_NUCLEO(reparar)(JNIEnv* env, jobject, jlong reparo, jobject esquerda, jobject direita, jint n) {
    float* e = direto<float>(env, esquerda, n);
    float* d = direto<float>(env, direita, n);
    if (e == nullptr || (direita != nullptr && d == nullptr)) return SLT_ERROR_INVALID_ARGUMENT;
    return slt_audio_repair_process(ponteiro<slt_audio_repair_handle>(reparo), e, d, static_cast<uint32_t>(n));
}
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(estatisticasDoReparo)(JNIEnv* env, jobject, jlong reparo) {
    float valores[SLT_REPAIR_STATS] = {};
    if (slt_audio_repair_stats(ponteiro<slt_audio_repair_handle>(reparo), valores, SLT_REPAIR_STATS) != SLT_OK) return nullptr;
    jfloatArray saida = env->NewFloatArray(SLT_REPAIR_STATS);
    if (saida != nullptr) env->SetFloatArrayRegion(saida, 0, SLT_REPAIR_STATS, valores);
    return saida;
}
JNIEXPORT void JNICALL JNI_NUCLEO(destruirReparo)(JNIEnv*, jobject, jlong reparo) {
    slt_audio_repair_destroy(ponteiro<slt_audio_repair_handle>(reparo));
}

/* Restaurador v4 (ABI 1.5): o arquivo inteiro em buffers diretos, no lugar. */
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(medirAudio)(JNIEnv* env, jobject, jint taxa, jobject esquerda, jobject direita, jint n) {
    float* e = direto<float>(env, esquerda, n);
    float* d = direto<float>(env, direita, n);
    if (taxa <= 0 || e == nullptr || (direita != nullptr && d == nullptr)) return nullptr;
    float valores[SLT_MEASURE_FIELDS] = {};
    if (slt_audio_measure(static_cast<uint32_t>(taxa), e, d, static_cast<uint32_t>(n), valores, SLT_MEASURE_FIELDS) != SLT_OK) return nullptr;
    jfloatArray saida = env->NewFloatArray(SLT_MEASURE_FIELDS);
    if (saida != nullptr) env->SetFloatArrayRegion(saida, 0, SLT_MEASURE_FIELDS, valores);
    return saida;
}
JNIEXPORT jfloatArray JNICALL JNI_NUCLEO(cadeia)(JNIEnv* env, jobject, jboolean depois, jint taxa, jobject esquerda, jobject direita, jint n, jfloatArray parametros) {
    float* e = direto<float>(env, esquerda, n);
    float* d = direto<float>(env, direita, n);
    if (taxa <= 0 || e == nullptr || (direita != nullptr && d == nullptr) || parametros == nullptr) return nullptr;
    const jsize quantos = env->GetArrayLength(parametros);
    float p[8] = {};
    if (quantos <= 0 || quantos > 8) return nullptr;
    env->GetFloatArrayRegion(parametros, 0, quantos, p);
    float relatorio[SLT_CHAIN_POST_REPORT] = {};
    const uint32_t campos = depois ? SLT_CHAIN_POST_REPORT : SLT_CHAIN_PRE_REPORT;
    const slt_result r = depois
        ? slt_audio_chain_post(static_cast<uint32_t>(taxa), e, d, static_cast<uint32_t>(n), p, static_cast<uint32_t>(quantos), relatorio, campos)
        : slt_audio_chain_pre(static_cast<uint32_t>(taxa), e, d, static_cast<uint32_t>(n), p, static_cast<uint32_t>(quantos), relatorio, campos);
    if (r != SLT_OK) return nullptr;
    jfloatArray saida = env->NewFloatArray(static_cast<jsize>(campos));
    if (saida != nullptr) env->SetFloatArrayRegion(saida, 0, static_cast<jsize>(campos), relatorio);
    return saida;
}

JNIEXPORT jint JNICALL JNI_NUCLEO(preencherImagem)(JNIEnv* env, jobject, jbyteArray rgba, jint largura, jint altura, jbyteArray mascara, jint raio) {
    if (rgba == nullptr || mascara == nullptr || largura <= 0 || altura <= 0) return SLT_ERROR_INVALID_ARGUMENT;
    const int64_t n = static_cast<int64_t>(largura) * altura;
    if (env->GetArrayLength(rgba) != n * 4 || env->GetArrayLength(mascara) != n) return SLT_ERROR_INVALID_ARGUMENT;
    jbyte* pixels = env->GetByteArrayElements(rgba, nullptr);
    jbyte* marcas = env->GetByteArrayElements(mascara, nullptr);
    slt_result r = SLT_ERROR_OUT_OF_MEMORY;
    if (pixels != nullptr && marcas != nullptr)
        r = slt_image_inpaint(reinterpret_cast<uint8_t*>(pixels), static_cast<uint32_t>(largura), static_cast<uint32_t>(altura),
                              reinterpret_cast<const uint8_t*>(marcas), static_cast<uint32_t>(raio));
    // 0: copia os pixels de volta para o array Java; JNI_ABORT: a máscara não mudou.
    if (marcas != nullptr) env->ReleaseByteArrayElements(mascara, marcas, JNI_ABORT);
    if (pixels != nullptr) env->ReleaseByteArrayElements(rgba, pixels, r == SLT_OK ? 0 : JNI_ABORT);
    return static_cast<jint>(r);
}

}  // extern "C"

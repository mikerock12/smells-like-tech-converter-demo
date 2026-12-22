/*
 * SLT Native Media Engine — C ABI pública e versionada.
 *
 * Um núcleo só, em C++20, compilado para slt_native.dll (Windows x64), libslt_native.so
 * (Android) e slt_native.wasm (navegador). Só atravessam a fronteira tipos de C: inteiros de
 * tamanho fixo, float, ponteiros para buffers do chamador e handles opacos. Nenhuma exceção
 * sai daqui: toda função devolve slt_result ou um handle nulo.
 *
 * Regras de uso (docs/api/native-abi.md):
 *  - Quem aloca libera: os buffers são sempre do chamador; o núcleo só aloca o que guarda
 *    dentro dos handles e libera no *_destroy.
 *  - Um handle não é seguro para chamadas simultâneas; handles diferentes são independentes.
 *  - Áudio em float32. "Planar" são dois ponteiros (esquerdo, direito); "interleaved" é
 *    L R L R... O texto de cada função diz qual.
 *  - slt_engine_process é a única função pensada para o callback de áudio: não aloca, não
 *    bloqueia e não faz E/S. As demais são de trabalho fora do tempo real.
 */
#ifndef SLT_MEDIA_API_H
#define SLT_MEDIA_API_H

#include <stddef.h>
#include <stdint.h>

#if defined(__wasm__)
  #define SLT_API __attribute__((visibility("default")))
#elif defined(_WIN32)
  #if defined(SLT_BUILD_DLL)
    #define SLT_API __declspec(dllexport)
  #elif defined(SLT_STATIC)
    #define SLT_API
  #else
    #define SLT_API __declspec(dllimport)
  #endif
#else
  #define SLT_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

/* Versão da ABI: maior << 16 | menor. A maior muda quando algo deixa de ser compatível. */
#define SLT_API_VERSION_MAJOR 1u
#define SLT_API_VERSION_MINOR 8u
#define SLT_API_VERSION ((SLT_API_VERSION_MAJOR << 16) | SLT_API_VERSION_MINOR)

typedef enum slt_result {
    SLT_OK = 0,
    SLT_ERROR_INVALID_ARGUMENT = 1,
    SLT_ERROR_UNSUPPORTED_VERSION = 2,
    SLT_ERROR_OUT_OF_MEMORY = 3,
    SLT_ERROR_BUFFER_TOO_SMALL = 4,
    SLT_ERROR_INVALID_STATE = 5,
    SLT_ERROR_DEVICE = 6,      /* o aparelho de áudio não abriu, sumiu ou recusou o formato */
    SLT_ERROR_UNSUPPORTED = 7, /* não existe nesta plataforma ou nesta compilação */
    SLT_ERROR_INTERNAL = 100
} slt_result;

/* Capacidades compiladas nesta biblioteca (slt_get_capabilities). */
#define SLT_CAP_ENGINE        (1u << 0) /* ganho, pan e medição em blocos */
#define SLT_CAP_SEPARATOR     (1u << 1) /* STFT, máscaras e reconstrução da separação */
#define SLT_CAP_REFINED_MASK  (1u << 2) /* máscara refinada acima das bandas do modelo */
#define SLT_CAP_RESTORER      (1u << 3) /* restauração por instrumento */
#define SLT_CAP_CONSISTENCY   (1u << 4) /* consistência com a mistura e resíduo explícito */
#define SLT_CAP_MIXER         (1u << 5) /* mixer multipista: clipes, efeitos, barramentos, master */
#define SLT_CAP_DEVICE        (1u << 6) /* dispositivo de áudio nativo (WASAPI/ASIO/Oboe) */
#define SLT_CAP_VST3          (1u << 7) /* host de efeitos VST3 (Windows com SDK) */
#define SLT_CAP_COMPLEX_STFT  (1u << 8) /* STFT centrada e síntese por máscara complexa */
#define SLT_CAP_STEM_REFINE   (1u << 9) /* refino dos agudos das faixas separadas (Wiener multicanal), ABI 1.2 */
#define SLT_CAP_AUDIO_DIAGNOSTICS (1u << 10) /* diagnóstico de qualidade do áudio, ABI 1.2 */
#define SLT_CAP_AUDIO_REPAIR  (1u << 11) /* reparo conservador do restaurador (DSP, sem IA), ABI 1.2 */
#define SLT_CAP_AUDIO_DELIMIT (1u << 12) /* ganho de entrada, transientes e equilíbrio tonal no reparo, ABI 1.3 */
#define SLT_CAP_AUDIO_HISS    (1u << 13) /* chiado sem pausas (diagnóstico e reparo) e zumbido estável, ABI 1.4 */
#define SLT_CAP_AUDIO_CHAIN   (1u << 14) /* restaurador v4: medição BS.1770, cadeia pre/post sobre o arquivo inteiro, ABI 1.5 */
#define SLT_CAP_IMAGE_INPAINT (1u << 15) /* preenchimento de áreas da imagem (Telea, marcha rápida), ABI 1.6 */
#define SLT_CAP_ROCK_PRECISION (1u << 16) /* reconciliação espectral de voz e bateria, ABI 1.7 */
#define SLT_CAP_VST3_EDITOR   (1u << 17) /* editor nativo e parâmetros VST3 detalhados, ABI 1.8 */

SLT_API uint32_t slt_get_api_version(void);
SLT_API uint32_t slt_get_capabilities(void);
/* Texto fixo (ASCII, terminado em zero) do código de erro; nunca nulo, nunca liberar. */
SLT_API const char* slt_result_message(slt_result result);

/* ------------------------------------------------------------------ motor (tempo real) */

typedef struct slt_engine_handle slt_engine_handle;

typedef struct slt_measures {
    float peak;      /* maior valor absoluto de amostra, linear */
    float rms;       /* RMS de todos os canais, linear */
    uint32_t clipped; /* amostras com |x| > 1 */
} slt_measures;

/* Motor de um barramento: 1 ou 2 canais. Devolve nulo se os parâmetros forem inválidos. */
SLT_API slt_engine_handle* slt_engine_create(uint32_t sample_rate, uint32_t channel_count);
/* Não pode haver chamada em andamento no handle. Aceita nulo. */
SLT_API void slt_engine_destroy(slt_engine_handle* engine);
/* Ganho em dB (−120 a +24) e pan de −100 (esquerda) a +100 (direita), lei de potência
 * constante. A mudança entra suavizada em ~10 ms no próximo bloco (sem estalo). Pode ser
 * chamada de outra thread que não a do processamento. */
SLT_API slt_result slt_engine_set_gain(slt_engine_handle* engine, float gain_db, float pan);
/* Bloco interleaved float32: input e output com frame_count * channel_count amostras.
 * input == output é permitido. Sem alocação, sem bloqueio, sem E/S. */
SLT_API slt_result slt_engine_process(slt_engine_handle* engine, const float* input, float* output, uint32_t frame_count);
/* Medição de um bloco interleaved (sem estado). */
SLT_API slt_result slt_measure(const float* interleaved, uint32_t frame_count, uint32_t channel_count, slt_measures* out);

/* ------------------------------------------------------------------ separação (fora do tempo real) */

typedef struct slt_separator_handle slt_separator_handle;

typedef enum slt_mask_profile {
    SLT_MASK_LEGACY = 0,  /* acima das bandas do modelo: média da linha (igual ao núcleo JS/C#/Kotlin) */
    SLT_MASK_REFINED = 1  /* acima das bandas do modelo: oitava de cima, pesada pela energia da mistura */
} slt_mask_profile;

typedef struct slt_separator_config {
    uint32_t struct_size;      /* sizeof(slt_separator_config): versiona a estrutura */
    uint64_t length;           /* amostras por canal do sinal na taxa do modelo */
    uint32_t window;           /* tamanho da FFT, potência de 2 (4096 no Spleeter) */
    uint32_t hop;              /* passo entre quadros (1024) */
    uint32_t frames_per_chunk; /* quadros por trecho de inferência (512) */
    uint32_t bands;            /* bandas que o modelo estima (1024) */
    uint32_t instruments;      /* instrumentos nas estimativas (4) */
    uint32_t outputs;          /* faixas de saída (2 ou 4) */
    uint32_t mask_profile;     /* slt_mask_profile */
} slt_separator_config;

SLT_API slt_separator_handle* slt_separator_create(const slt_separator_config* config);
SLT_API void slt_separator_destroy(slt_separator_handle* separator);
SLT_API uint32_t slt_separator_chunk_count(const slt_separator_handle* separator);
/* Janela do sinal original que o trecho precisa: start pode ser negativo e start + count
 * pode passar do fim; o chamador preenche com zeros o que ficar fora do sinal. frames é a
 * quantidade de quadros reais do trecho. */
SLT_API slt_result slt_separator_chunk_window(const slt_separator_handle* separator, uint32_t chunk, int64_t* start, uint32_t* count, uint32_t* frames);
/* STFT do trecho. left/right: count amostras (mono: o mesmo ponteiro nos dois).
 * magnitude recebe [2, frames_per_chunk, bands] (zeros depois do último quadro). */
SLT_API slt_result slt_separator_analyze(slt_separator_handle* separator, uint32_t chunk, const float* left, const float* right, uint32_t count, float* magnitude, uint32_t magnitude_count);
/* Aplica a máscara da saída `output` (soma dos instrumentos em indices) ao trecho analisado
 * e devolve as amostras já completas em out_left/out_right (planar), a partir de *out_start
 * do sinal. capacity precisa ser pelo menos frames_per_chunk * hop + window.
 * estimates: [instruments, 2, frames_per_chunk, bands], o que o modelo devolveu. */
SLT_API slt_result slt_separator_synthesize(slt_separator_handle* separator, uint32_t chunk, uint32_t output, const float* estimates, uint32_t estimates_count, const uint32_t* indices, uint32_t index_count, float* out_left, float* out_right, uint32_t capacity, int64_t* out_start, uint32_t* out_count);

typedef struct slt_complex_stft_handle slt_complex_stft_handle;

/* Análise de um bloco estéreo fixo, com Hann periódica e reflexão de window/2
 * amostras de cada lado. window é potência de 2 de 16 a 65536, hop está em
 * [1, window/2] e length é maior que window/2. Até 4096 quadros por bloco. */
SLT_API slt_complex_stft_handle* slt_complex_stft_create(uint32_t window, uint32_t hop, uint32_t length);
SLT_API void slt_complex_stft_destroy(slt_complex_stft_handle* stft);
/* Quantidade de floats para cada espectro ou máscara, 0 para handle nulo. */
SLT_API uint32_t slt_complex_stft_size(const slt_complex_stft_handle* stft);
/* Entradas planares de length amostras. Espectro em [frame, bin, channel, re/im],
 * com floor(length/hop)+1 quadros, window/2+1 bins e dois canais. */
SLT_API slt_result slt_complex_stft_analyze(slt_complex_stft_handle* stft, const float* left, const float* right,
    uint32_t length, float* spectrum, uint32_t spectrum_count);
/* Multiplica espectro e máscara complexa e reconstrói length amostras por
 * canal. mask nulo usa ganho unitário. zero_dc igual a 1 zera o bin DC.
 * As saídas são disjuntas dos buffers de entrada e uma da outra. */
SLT_API slt_result slt_complex_stft_synthesize(slt_complex_stft_handle* stft, const float* spectrum,
    const float* mask, uint32_t spectrum_count, uint32_t zero_dc, float* left, float* right, uint32_t length);

/* Máscaras complexas contíguas: voz pai, bateria, baixo, guitarra, piano, lead,
 * backing, até quatro evidências de bateria. Opera no tensor mutável após
 * inferência, preserva voz pai e reescreve as duas filhas e a bateria. Calcule
 * o residual em PCM subtraindo da referência somente as folhas reproduzidas.
 * strength: 0 desligada, 1 conservadora, 2 equilibrada, 3 máxima. */
SLT_API slt_result slt_rock_precision_masks(slt_complex_stft_handle* stft, const float* spectrum,
    uint32_t spectrum_count, float* masks, uint32_t mask_count, uint32_t strength);

/* Classificação por janela: 0 provavelmente ausente, 1 incerta, 2 presente.
 * Para a faixa inteira, use o maior estado das janelas de 250 ms, incluindo a última parcial. */
SLT_API slt_result slt_rock_presence(const float* ref_left, const float* ref_right, const float* stem_left,
    const float* stem_right, uint32_t frames, uint32_t* state);

/* ------------------------------------------------------------------ restauração por instrumento */

typedef struct slt_restorer_handle slt_restorer_handle;

typedef enum slt_stem_profile {
    SLT_STEM_VOCALS = 0,
    SLT_STEM_DRUMS = 1,
    SLT_STEM_BASS = 2,
    SLT_STEM_OTHER = 3 /* guitarra, teclados e o resto: tira a aspereza, devolve os médios */
} slt_stem_profile;

/* Versão do desenho da restauração: entra no manifesto do projeto. Muda quando o som muda. */
#define SLT_RESTORATION_VERSION 1u

typedef struct slt_restorer_config {
    uint32_t struct_size;
    uint32_t sample_rate;  /* 8000 a 192000 */
    uint32_t profile;      /* slt_stem_profile */
    float intensity;       /* 0 a 100; 0 devolve o áudio igual */
} slt_restorer_config;

SLT_API slt_restorer_handle* slt_restorer_create(const slt_restorer_config* config);
SLT_API void slt_restorer_destroy(slt_restorer_handle* restorer);
/* Processa no lugar, em blocos sucessivos (planar; mono: right nulo). */
SLT_API slt_result slt_restorer_process(slt_restorer_handle* restorer, float* left, float* right, uint32_t frame_count);
/* Ganho linear que iguala o volume (RMS) do que saiu ao do que entrou até aqui, limitado a
 * ±12 dB: é o que deixa o A/B "bruto x restaurado" nivelado. */
SLT_API slt_result slt_restorer_matching_gain(const slt_restorer_handle* restorer, float* gain);

/* ------------------------------------------------------------------ consistência com a mistura */

typedef struct slt_consistency_config {
    uint32_t struct_size;
    uint32_t window;        /* potência de 2; 0 = 2048 */
    uint32_t hop;           /* 0 = window / 4 */
    uint32_t keep_residual; /* 1: não redistribui; só calcula o resíduo */
} slt_consistency_config;

/*
 * Resíduo R = mistura − soma das faixas. Com keep_residual = 0, cada faixa recebe a parte
 * dela do resíduo por região tempo-frequência (peso = energia da faixa / energia de todas),
 * de modo que a soma das faixas volta a ser a mistura. Com keep_residual = 1, as faixas não
 * mudam e o resíduo sai inteiro em residual_left/right (obrigatórios nesse caso).
 * stems: stem_count * 2 ponteiros planares (L e R de cada faixa), alterados no lugar.
 * residual_*: opcionais com keep_residual = 0 (recebem o que sobrou depois de redistribuir).
 */
SLT_API slt_result slt_mixture_consistency(const slt_consistency_config* config, const float* mix_left, const float* mix_right, float* const* stems, uint32_t stem_count, uint64_t frame_count, float* residual_left, float* residual_right);

/* ------------------------------------------------------------------ mixer multipista */

/*
 * O mixer da criação musical: recebe o projeto no mesmo JSON do .sltmusic e mistura as
 * faixas (clipes, 14 efeitos, fader/pan com automação, envios, barramentos, master e
 * metrônomo) com a mesma conta dos núcleos em JS, C# e Kotlin.
 *
 * Duas threads, sem trava entre elas:
 *  - controle: create/destroy, set_source, set_project, set_count_in, refresh, meters,
 *    play/stop/set_loop/set_metronome. É a única que aloca e libera.
 *  - áudio: slt_mixer_process (transporte, para o callback do dispositivo) ou
 *    slt_mixer_render (posição explícita, para exportar). Nunca aloca, bloqueia ou faz E/S.
 *    Só uma das duas por vez no mesmo handle.
 *
 * As fontes são do chamador: os ponteiros de set_source precisam continuar válidos até a
 * fonte ser trocada ou removida, o mixer ser atualizado (refresh/set_project) e um bloco
 * de áudio ter rodado depois disso; ou até o destroy.
 */
typedef struct slt_mixer_handle slt_mixer_handle;

typedef struct slt_click {
    int64_t frame;   /* quadro da linha do tempo */
    uint32_t strong; /* 1 = tempo forte */
    uint32_t reserved;
} slt_click;

typedef struct slt_mix_options {
    uint32_t struct_size;
    uint32_t no_master;      /* 1: pula os efeitos do master (exportar faixa crua) */
    uint32_t metronome;      /* 1: soma o clique do metrônomo */
    uint32_t reserved;
    const char* only_track;  /* id de uma faixa para tocar sozinha, ou nulo */
    const float* input_left; /* entrada ao vivo (frame_count amostras), ouvida nas faixas armadas com MON; ou nulo */
    const float* input_right;
} slt_mix_options;

SLT_API slt_mixer_handle* slt_mixer_create(uint32_t sample_rate);
SLT_API void slt_mixer_destroy(slt_mixer_handle* mixer);
/* Registra (ou troca) a fonte de áudio de uma mídia. key: id da mídia (UTF-8, terminado em
 * zero) ou a chave que o cliente pôs em clipe._fonte. right nulo = mono. left nulo remove. */
SLT_API slt_result slt_mixer_set_source(slt_mixer_handle* mixer, const char* key, const float* left, const float* right, uint64_t frame_count);
/* Compila e publica o projeto. O texto é copiado. Projeto inválido não troca o que toca. */
SLT_API slt_result slt_mixer_set_project(slt_mixer_handle* mixer, const char* json_utf8, uint32_t length);
/* Cliques da contagem antes da gravação (tocam mesmo com o metrônomo desligado). */
SLT_API slt_result slt_mixer_set_count_in(slt_mixer_handle* mixer, const slt_click* clicks, uint32_t count, int64_t end_frame);
/* Recompila o último projeto com as fontes e a contagem atuais. */
SLT_API slt_result slt_mixer_refresh(slt_mixer_handle* mixer);
/* Mistura [start, start + frame_count) em out_left/out_right (planar). options pode ser nulo. */
SLT_API slt_result slt_mixer_render(slt_mixer_handle* mixer, int64_t start, uint32_t frame_count, float* out_left, float* out_right, const slt_mix_options* options);
/* Pico esquerdo, pico direito, RMS esquerdo e RMS direito do último bloco misturado, de
 * uma faixa, de um barramento ou de "master". */
SLT_API slt_result slt_mixer_meters(const slt_mixer_handle* mixer, const char* id, float* four);

SLT_API slt_result slt_mixer_play(slt_mixer_handle* mixer, int64_t position);
SLT_API slt_result slt_mixer_stop(slt_mixer_handle* mixer);
SLT_API int64_t slt_mixer_position(const slt_mixer_handle* mixer);
/* end <= start desliga o loop. */
SLT_API slt_result slt_mixer_set_loop(slt_mixer_handle* mixer, int64_t start, int64_t end);
SLT_API slt_result slt_mixer_set_metronome(slt_mixer_handle* mixer, uint32_t enabled);
/* Um bloco do callback de áudio (planar): avança o transporte quando está tocando; parado,
 * devolve silêncio. in_left/in_right podem ser nulos. */
SLT_API slt_result slt_mixer_process(slt_mixer_handle* mixer, const float* in_left, const float* in_right, float* out_left, float* out_right, uint32_t frame_count);

/* ------------------------------------------------------------------ dispositivo de áudio */

/*
 * O dispositivo de áudio dentro do núcleo: a thread de áudio é nativa e chama o mixer direto,
 * sem passar por código gerenciado. Backends: WASAPI (Windows, modo compartilhado, por
 * eventos), ASIO (Windows, quando há driver instalado) e Oboe (Android). Não existe no
 * WebAssembly: lá o áudio é do AudioWorklet do navegador.
 *
 * O fluxo roda na taxa do mixer (o WASAPI converte quando o aparelho está em outra). A
 * captura, quando pedida, entra no mixer (monitoração das faixas armadas) e fica disponível
 * por slt_stream_read, com a posição da linha do tempo de cada pedaço.
 */
typedef enum slt_backend {
    SLT_BACKEND_AUTO = 0, /* o padrão da plataforma: WASAPI no Windows, Oboe no Android */
    SLT_BACKEND_WASAPI = 1,
    SLT_BACKEND_ASIO = 2,
    SLT_BACKEND_OBOE = 3
} slt_backend;

typedef struct slt_device_info {
    uint32_t backend;
    uint32_t input_channels;   /* 0 = não captura */
    uint32_t output_channels;  /* 0 = não toca */
    uint32_t sample_rate;      /* a taxa em que o aparelho está, quando conhecida */
    uint32_t is_default;       /* 1 = padrão do sistema para o que ele faz */
    uint32_t reserved;
    char id[512];              /* UTF-8, terminado em zero: é o que slt_stream_config recebe */
    char name[256];            /* UTF-8, para mostrar ao usuário */
} slt_device_info;

typedef struct slt_stream_config {
    uint32_t struct_size;
    uint32_t backend;        /* slt_backend */
    const char* output_id;   /* nulo = saída padrão */
    const char* input_id;    /* nulo = entrada padrão (com use_input) */
    uint32_t use_input;      /* 1: abre a captura junto */
    uint32_t sample_rate;    /* 0 ou a taxa do mixer */
    uint32_t buffer_frames;  /* tamanho de bloco desejado; 0 = o padrão do aparelho */
    uint32_t reserved;
} slt_stream_config;

typedef struct slt_stream_info {
    uint32_t backend;
    uint32_t sample_rate;
    uint32_t buffer_frames;          /* o bloco que o aparelho entrega de verdade */
    uint32_t output_channels;
    uint32_t input_channels;         /* 0 quando a captura não abriu */
    uint32_t output_latency_frames;  /* do que o aparelho informa; não mede conversores nem Bluetooth */
    uint32_t input_latency_frames;
    uint32_t running;                /* 0 também quando o aparelho sumiu (ver lost) */
    uint32_t lost;                   /* 1: desconectado ou formato trocado; feche e abra de novo */
    uint32_t low_latency;            /* 1: o caminho de baixa latência do sistema foi concedido */
} slt_stream_info;

typedef struct slt_stream_stats {
    uint64_t callbacks;
    uint64_t frames;
    uint32_t xruns;               /* blocos atrasados ou descontinuidades avisadas pelo sistema */
    uint32_t max_callback_us;     /* pior tempo dentro do callback */
    uint32_t average_callback_us;
    uint32_t capture_overflows;   /* blocos de captura perdidos porque ninguém leu a tempo */
} slt_stream_stats;

typedef struct slt_stream_handle slt_stream_handle;

/* Bits de 1 << slt_backend com os backends compilados nesta biblioteca. */
SLT_API uint32_t slt_device_backends(void);
/* Lista os aparelhos de um backend. *count recebe quantos existem (pode passar de capacity). */
SLT_API slt_result slt_device_list(uint32_t backend, slt_device_info* devices, uint32_t capacity, uint32_t* count);
/* Abre o aparelho ligado ao mixer. O mixer precisa viver mais que o fluxo. */
SLT_API slt_result slt_stream_open(const slt_stream_config* config, slt_mixer_handle* mixer, slt_stream_handle** stream);
SLT_API slt_result slt_stream_start(slt_stream_handle* stream);
SLT_API slt_result slt_stream_stop(slt_stream_handle* stream);
SLT_API void slt_stream_close(slt_stream_handle* stream);
SLT_API slt_result slt_stream_get_info(const slt_stream_handle* stream, slt_stream_info* info);
SLT_API slt_result slt_stream_get_stats(const slt_stream_handle* stream, slt_stream_stats* stats);
/* Liga ou desliga a gravação da captura no anel (a monitoração não depende disto). */
SLT_API slt_result slt_stream_capture(slt_stream_handle* stream, uint32_t enabled);
/* Tira do anel até capacity quadros de um mesmo bloco do aparelho. *position recebe o
 * quadro da linha do tempo do primeiro (−1 se o transporte estava parado). Devolve quantos. */
SLT_API uint32_t slt_stream_read(slt_stream_handle* stream, float* left, float* right, uint32_t capacity, int64_t* position);

/* ------------------------------------------------------------------ plugins VST3 */

#if defined(_WIN32)
typedef struct slt_plugin_handle slt_plugin_handle;

typedef struct slt_plugin_info {
    char path[1024];   /* caminho UTF-8 do bundle */
    char class_id[33]; /* 32 dígitos hexadecimais e terminador */
    char name[128];
    char vendor[128];
    char version[64];
} slt_plugin_info;

typedef struct slt_plugin_parameter {
    uint32_t id;
    uint32_t flags;        /* ParameterInfo::flags do VST3 */
    double default_value; /* normalizado, de 0 a 1 */
    double value;
    int32_t step_count;   /* 0 = contínuo; N > 0 = N + 1 posições igualmente espaçadas */
    char name[128];
    char units[64];
    char value_text[256]; /* valor formatado pelo próprio plugin, UTF-8 */
} slt_plugin_parameter;

/* path nulo pesquisa os diretórios padrão do SDK. A capacidade pode ser zero. */
SLT_API slt_result slt_plugin_scan(const char* path, slt_plugin_info* plugins, uint32_t capacity, uint32_t* count);
SLT_API slt_result slt_plugin_open(const char* path, const char* class_id, uint32_t sample_rate, uint32_t max_frames, slt_plugin_handle** plugin);
SLT_API void slt_plugin_close(slt_plugin_handle* plugin);
SLT_API uint32_t slt_plugin_latency(const slt_plugin_handle* plugin);
SLT_API uint32_t slt_plugin_parameter_count(const slt_plugin_handle* plugin);
SLT_API slt_result slt_plugin_get_parameter(slt_plugin_handle* plugin, uint32_t index, slt_plugin_parameter* parameter);
SLT_API slt_result slt_plugin_set_parameter(slt_plugin_handle* plugin, uint32_t id, double value);
/* Também atualiza o IEditController; chame só na thread de interface, nunca no callback. */
SLT_API slt_result slt_plugin_set_parameter_ui(slt_plugin_handle* plugin, uint32_t id, double value);
SLT_API slt_result slt_plugin_format_parameter(slt_plugin_handle* plugin, uint32_t id, double value, char* text, uint32_t capacity);
/* Buffers float32 planares no lugar. Em falha, preserva a entrada. */
SLT_API slt_result slt_plugin_process(slt_plugin_handle* plugin, float* left, float* right, uint32_t frame_count);
/* Estado do processador e do controlador, versionado. Chame fora do processamento. */
SLT_API slt_result slt_plugin_get_state(slt_plugin_handle* plugin, void* data, uint32_t capacity, uint32_t* size);
SLT_API slt_result slt_plugin_set_state(slt_plugin_handle* plugin, const void* data, uint32_t size);
/* Editor nativo HWND, sempre na thread de interface. O pai é opcional e funciona como dono.
 * A janela pode ser fechada pelo usuário; slt_plugin_editor_is_open informa se continua aberta. */
SLT_API uint32_t slt_plugin_has_editor(slt_plugin_handle* plugin);
SLT_API slt_result slt_plugin_open_editor(slt_plugin_handle* plugin, void* owner, const char* title);
SLT_API slt_result slt_plugin_close_editor(slt_plugin_handle* plugin);
SLT_API uint32_t slt_plugin_editor_is_open(const slt_plugin_handle* plugin);
#endif

/* ------------------------------------------------------------------ refino dos agudos (ABI 1.2) */

/*
 * Acima de cutoff_hz (com transição de 2 kHz abaixo), cada faixa é refeita por um filtro de
 * Wiener multicanal: a parte de cada uma é a energia dela (L+R) ÷ a de todas, aplicada à
 * soma delas. A soma das faixas não muda. amount (0 a 1) mistura com o original.
 * planar: 2 × stem_count canais seguidos, cada um com frame_count amostras
 * ([(faixa*2 + canal) * frame_count + i]), processados no lugar e atrasados por
 * slt_stem_refiner_latency quadros: no fim, empurre esse tanto de zeros e descarte o começo.
 */
typedef struct slt_stem_refiner_handle slt_stem_refiner_handle;
SLT_API slt_stem_refiner_handle* slt_stem_refiner_create(uint32_t sample_rate, uint32_t stem_count, float cutoff_hz, float amount);
SLT_API uint32_t slt_stem_refiner_latency(const slt_stem_refiner_handle* refiner);
SLT_API slt_result slt_stem_refiner_process(slt_stem_refiner_handle* refiner, float* planar, uint32_t frame_count);
SLT_API void slt_stem_refiner_destroy(slt_stem_refiner_handle* refiner);

/* ------------------------------------------------------------------ restaurador: diagnóstico (ABI 1.2) */

/* Ordem dos valores devolvidos por slt_audio_analyzer_result (todos float). */
#define SLT_DIAG_DURATION_S          0  /* segundos */
#define SLT_DIAG_PEAK_DB             1  /* pico amostral, dBFS */
#define SLT_DIAG_RMS_DB              2
#define SLT_DIAG_CREST_DB            3
#define SLT_DIAG_DC_OFFSET           4  /* |média| do pior canal, linear */
#define SLT_DIAG_CLIPPED_RATIO       5  /* fração das amostras em topos planos no pico */
#define SLT_DIAG_NOISE_FLOOR_DB      6  /* 10º percentil do RMS em blocos de 2048 (acima de −100 dB) */
#define SLT_DIAG_HUM_HZ              7  /* 50 ou 60 */
#define SLT_DIAG_HUM_DB              8  /* quanto as harmônicas do zumbido sobem acima dos vizinhos */
#define SLT_DIAG_BANDWIDTH_HZ        9  /* largura de banda estimada */
#define SLT_DIAG_CLICKS_PER_MIN     10
#define SLT_DIAG_STEREO_CORRELATION 11
#define SLT_DIAG_SILENCE_RATIO      12  /* fração dos blocos abaixo de −70 dB */
#define SLT_DIAG_HIGH_BAND_DB       13  /* energia acima de 10 kHz ÷ total, dB */
#define SLT_DIAG_DYNAMIC_RANGE_DB   14  /* 95º − 10º percentil do RMS em blocos */
#define SLT_DIAG_SAMPLE_RATE        15
#define SLT_DIAG_NOISE_FLATNESS     16  /* planura do perfil de ruído (0 = tonal/música, 1 = chiado) */
/* ABI 1.3: gravação esmagada por limitador e equilíbrio tonal. */
#define SLT_DIAG_LIMIT_LEVEL_DB     17  /* platô do limitador: 99,5º percentil de |amostra|, dBFS */
#define SLT_DIAG_NEAR_LIMIT_RATIO   18  /* fração das amostras a menos de 3 dB do platô */
#define SLT_DIAG_OCTAVE_FIRST       19  /* 19 a 28: nível por oitava (31,5 Hz a 16 kHz) ÷ o de 1 kHz, dB */
#define SLT_DIAG_OCTAVES            10
/* ABI 1.4: estabilidade da energia nos agudos (10º ÷ 50º percentil por quadro de 4096, dB):
 * perto de 0 é um piso constante (chiado), mesmo sem pausas na música; música fica abaixo de −12. */
#define SLT_DIAG_HF_STABILITY_4K    29  /* 4 a 8 kHz */
#define SLT_DIAG_HF_STABILITY_8K    30  /* 8 a 12 kHz */
#define SLT_DIAG_HF_STABILITY_12K   31  /* 12 a 16 kHz */
#define SLT_DIAGNOSIS_FIELDS        32
/* Quem compilou contra a ABI 1.2 pede 17 campos e recebe só esses. */
#define SLT_DIAGNOSIS_FIELDS_1_2    17

/* Perfil de ruído: potência média (L+R) por bin da STFT de 4096 do reparo, nos quadros mais
 * calmos que não são silêncio digital. Vai do diagnóstico para slt_audio_repair_set_noise_profile. */
#define SLT_NOISE_PROFILE_WINDOW  4096
#define SLT_NOISE_PROFILE_BINS    2049

typedef struct slt_audio_analyzer_handle slt_audio_analyzer_handle;
SLT_API slt_audio_analyzer_handle* slt_audio_analyzer_create(uint32_t sample_rate);
/* Planar; mono: right nulo. Blocos de qualquer tamanho, em sequência. */
SLT_API slt_result slt_audio_analyzer_feed(slt_audio_analyzer_handle* analyzer, const float* left, const float* right, uint32_t frame_count);
SLT_API slt_result slt_audio_analyzer_result(const slt_audio_analyzer_handle* analyzer, float* values, uint32_t capacity);
SLT_API slt_result slt_audio_analyzer_noise_profile(const slt_audio_analyzer_handle* analyzer, float* values, uint32_t capacity);
SLT_API void slt_audio_analyzer_destroy(slt_audio_analyzer_handle* analyzer);

/* ------------------------------------------------------------------ restaurador: reparo (ABI 1.2) */

/* Ordem dos parâmetros de slt_audio_repair_create; zero desliga cada etapa. */
#define SLT_REPAIR_DC              0  /* 1 tira o deslocamento DC */
#define SLT_REPAIR_HUM_HZ          1  /* 50 ou 60; 0 desliga */
#define SLT_REPAIR_HUM_AMOUNT      2  /* 0 a 1 */
#define SLT_REPAIR_DECLICK         3  /* 0 a 1 */
#define SLT_REPAIR_DECLIP          4  /* 0 a 1 */
#define SLT_REPAIR_CLIP_LEVEL      5  /* linear; 0 = 0,985 */
#define SLT_REPAIR_DENOISE         6  /* 0 a 1: redução de ruído estacionário */
#define SLT_REPAIR_AIR_DB          7  /* prateleira em 9 kHz, −6 a +6 dB */
#define SLT_REPAIR_LOW_CUT_HZ      8  /* passa-altas; abaixo de 10 desliga */
#define SLT_REPAIR_CEILING_DB      9  /* teto do limitador (negativo); ≥ 0 desliga */
#define SLT_REPAIR_OUTPUT_GAIN_DB 10
#define SLT_REPAIR_INPUT_GAIN_DB  11  /* ABI 1.3: ganho antes de tudo, −24 a +12 dB (margem para os picos que voltam) */
#define SLT_REPAIR_TRANSIENTS     12  /* ABI 1.3: 0 a 1, devolve o ataque que o limitador tirou (até +9 dB) */
#define SLT_REPAIR_EQ_FIRST       13  /* ABI 1.3: 13 a 22, ganho por oitava (31,5 Hz a 16 kHz), −12 a +12 dB */
#define SLT_REPAIR_EQ_BANDS       10
#define SLT_REPAIR_NOISE_SOURCE   23  /* ABI 1.4: 1 = estatística de mínimos mesmo com perfil (música sem pausas) */
#define SLT_REPAIR_DENOISE_FROM_HZ 24 /* ABI 1.4: a redução de ruído só age acima disto (0 = em tudo) */
#define SLT_REPAIR_PARAMS         25

/* Estatísticas de slt_audio_repair_stats. */
#define SLT_REPAIR_STAT_CLICKS      0
#define SLT_REPAIR_STAT_CLIPS       1
#define SLT_REPAIR_STAT_DENOISE_DB  2  /* redução média aplicada, dB (≤ 0) */
#define SLT_REPAIR_STAT_LIMITER_DB  3  /* maior redução do limitador, dB (≤ 0) */
#define SLT_REPAIR_STATS            4

typedef struct slt_audio_repair_handle slt_audio_repair_handle;
SLT_API slt_audio_repair_handle* slt_audio_repair_create(uint32_t sample_rate, const float* params, uint32_t param_count);
/* Opcional, antes de processar: o ruído de fundo medido (SLT_NOISE_PROFILE_BINS valores).
 * Sem ele, a redução de ruído acompanha o mínimo do próprio sinal. */
SLT_API slt_result slt_audio_repair_set_noise_profile(slt_audio_repair_handle* repair, const float* profile, uint32_t count);
SLT_API uint32_t slt_audio_repair_latency(const slt_audio_repair_handle* repair);
/* Planar, no lugar, atrasado por slt_audio_repair_latency (mono: right nulo). */
SLT_API slt_result slt_audio_repair_process(slt_audio_repair_handle* repair, float* left, float* right, uint32_t frame_count);
SLT_API slt_result slt_audio_repair_stats(const slt_audio_repair_handle* repair, float* values, uint32_t capacity);
SLT_API void slt_audio_repair_destroy(slt_audio_repair_handle* repair);

/* ------------------------------------------------------------------ restaurador v4: cadeia offline (ABI 1.5) */

/* O arquivo inteiro de uma vez (planar; mono: right nulo). Ordem fixa: medir → pre (DC/HPF,
 * zumbido, recorte, ruído) → Apollo no cliente → post (autoEQ, exciter, loudness e teto). */

/* Valores de slt_audio_measure. */
#define SLT_MEASURE_LOUDNESS_LUFS      0  /* BS.1770-4 integrado */
#define SLT_MEASURE_TRUE_PEAK_DB       1  /* pico verdadeiro (4×), dBTP */
#define SLT_MEASURE_OVERS              2  /* amostras com |x| > 1 */
#define SLT_MEASURE_BANDWIDTH_HZ       3  /* onde o espectro médio fica 50 dB abaixo do pico */
#define SLT_MEASURE_BAND_EDGE_DROP_DB  4  /* queda logo acima da banda: ≥ 30 = parede de codec */
#define SLT_MEASURE_HUM_HZ             5  /* 50 ou 60 */
#define SLT_MEASURE_HUM_DB             6  /* média das 3 harmônicas mais proeminentes (Welch 0,5 Hz) */
#define SLT_MEASURE_CROWD              7  /* 0 a 1: descorrelação L/R em 300 Hz a 3 kHz (plateia) */
#define SLT_MEASURE_THIRD_FIRST        8  /* 8 a 32: nível por terço (63 Hz a 16 kHz) ÷ média de 500 Hz a 2 kHz, dB */
#define SLT_MEASURE_THIRDS            25
#define SLT_MEASURE_FIELDS            33

/* Parâmetros de slt_audio_chain_pre; zero desliga cada etapa. */
#define SLT_CHAIN_HPF_HZ            0  /* passa-altas (e DC); abaixo de 10 desliga; o v4 usa 30 */
#define SLT_CHAIN_DEHUM             1  /* 1 liga o rejeita-faixa nas harmônicas com mais de 3 dB */
#define SLT_CHAIN_HUM_HZ            2  /* 50 ou 60 força a rede; 0 = a medida */
#define SLT_CHAIN_DECLIP            3  /* 1 refaz os topos recortados por spline */
#define SLT_CHAIN_NOISE             4  /* 0 a 1: dose da subtração espectral (0,3 show, 0,5 fita) */
#define SLT_CHAIN_NOISE_FLOOR_DB    5  /* ganho mínimo (negativo); 0 = −12 dB */
#define SLT_CHAIN_PRE_PARAMS        6

#define SLT_CHAIN_REPORT_HUM_HZ         0
#define SLT_CHAIN_REPORT_HUM_BEFORE_DB  1
#define SLT_CHAIN_REPORT_HUM_AFTER_DB   2
#define SLT_CHAIN_REPORT_HUM_NOTCHES    3
#define SLT_CHAIN_REPORT_CLIPS          4
#define SLT_CHAIN_REPORT_NOISE_DB       5  /* redução média, dB (≤ 0) */
#define SLT_CHAIN_PRE_REPORT            6

/* Parâmetros de slt_audio_chain_post. */
#define SLT_CHAIN_EQ                0  /* 0 a 1: dose do autoEQ por terço contra a curva-alvo */
#define SLT_CHAIN_BAND_HZ           1  /* banda útil; 0 = medir (depois do Apollo ela muda) */
#define SLT_CHAIN_EXCITER           2  /* 1 liga, e só age com banda entre 7 e 13 kHz */
#define SLT_CHAIN_TARGET_LUFS       3  /* alvo (negativo); 0 = manter o volume */
#define SLT_CHAIN_CEILING_DBTP      4  /* teto em pico verdadeiro (negativo); 0 = −1 dBTP */
#define SLT_CHAIN_POST_PARAMS       5

#define SLT_CHAIN_REPORT_EQ_MAX_DB      0
#define SLT_CHAIN_REPORT_BANDWIDTH_HZ   1
#define SLT_CHAIN_REPORT_EXCITER        2
#define SLT_CHAIN_REPORT_LUFS_BEFORE    3
#define SLT_CHAIN_REPORT_GAIN_DB        4
#define SLT_CHAIN_REPORT_LIMITER_DB     5
#define SLT_CHAIN_REPORT_TRUE_PEAK_DB   6
#define SLT_CHAIN_REPORT_LUFS_AFTER     7
#define SLT_CHAIN_POST_REPORT           8

SLT_API slt_result slt_audio_measure(uint32_t sample_rate, const float* left, const float* right, uint32_t frame_count, float* values, uint32_t capacity);
SLT_API slt_result slt_audio_chain_pre(uint32_t sample_rate, float* left, float* right, uint32_t frame_count, const float* params, uint32_t param_count, float* report, uint32_t report_capacity);
SLT_API slt_result slt_audio_chain_post(uint32_t sample_rate, float* left, float* right, uint32_t frame_count, const float* params, uint32_t param_count, float* report, uint32_t report_capacity);

/* ------------------------------------------------------------------ imagem (ABI 1.6) */

/* Preenche, no lugar, os pixels de `rgba` (RGBA8, sem pré-multiplicar, largura × altura) onde
 * `mask` (um byte por pixel) é diferente de zero, a partir dos vizinhos conhecidos num raio de
 * `radius` pixels (1 a 64; 5 é o usual). Método de Telea (marcha rápida). Para remover objetos,
 * manchas e fios; o editor de imagem dos três clientes chama esta mesma função. */
SLT_API slt_result slt_image_inpaint(uint8_t* rgba, uint32_t width, uint32_t height, const uint8_t* mask, uint32_t radius);

/* ------------------------------------------------------------------ memória (só WebAssembly) */

/* No navegador o chamador precisa de memória dentro do módulo para os buffers. Fora do
 * WebAssembly estas funções existem, mas o chamador usa a própria memória. */
SLT_API void* slt_alloc(size_t bytes);
SLT_API void slt_free(void* pointer);

#ifdef __cplusplus
}
#endif

#endif /* SLT_MEDIA_API_H */

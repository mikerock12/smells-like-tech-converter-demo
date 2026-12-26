package br.com.smellsliketech.converter.figurinhas

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Um vídeo acaba no corte ou no fim real do arquivo; GIFs conservam sua repetição. */
object TempoDaCamada {
    /**
     * Quanto pode faltar de imagem no fim do trecho sem a camada sumir: o áudio de muitos vídeos
     * passa um pouco do último quadro (até uns 0,15 s) e o corte pode cair entre dois quadros.
     */
    const val FOLGA_DO_FIM = 0.3

    /**
     * Quantos quadros a figurinha animada tem. Quando ela dura o mesmo que o maior vídeo, acaba no
     * último quadro que o vídeo realmente entregou: um quadro a mais sairia sem imagem, e a figurinha
     * daria um pulo ao recomeçar. `videos`: a duração pedida e os quadros entregues de cada vídeo.
     */
    fun quadrosDaAnimacao(duracao: Double, fps: Int, videos: List<Pair<Double, Int>>): Int {
        val pedidos = ceil(duracao * fps - 1e-6).toInt().coerceAtLeast(1)
        if (videos.none { it.first >= duracao - 1.0 / fps }) return pedidos
        return pedidos.coerceAtMost(videos.maxOf { it.second }).coerceAtLeast(1)
    }

    /** Com folga: 123 / 15.0 * 15 dá 122,999…, e o quadro 122 aparecia duas vezes. */
    private fun quadroEm(segundos: Double, fps: Int) = (segundos * fps + 1e-6).toInt()

    fun indice(segundos: Double, duracao: Double, fps: Int, total: Int,
        repetir: Boolean = false, ultimoNaBorda: Boolean = false, arredondar: Boolean = false,
        inspecionar: Boolean = false): Int? {
        if (!segundos.isFinite() || segundos < 0 || fps <= 0 || total <= 0) return null
        if (!duracao.isFinite() || duracao <= 0) return null
        // O fim digitado pode cair entre quadros. Na inspeção individual, mostrar o
        // último disponível mesmo quando o cursor antigo ficou além do novo corte.
        // A composição continua usando o relógio real e fica transparente no fim.
        if (inspecionar && !repetir) {
            val tempo = segundos.coerceAtMost(duracao)
            val n = if (arredondar) (tempo * fps).roundToInt() else quadroEm(tempo, fps)
            return n.coerceIn(0, total - 1)
        }
        val entregue = total.toDouble() / fps
        val limite = if (duracao - entregue <= FOLGA_DO_FIM) duracao else entregue
        if (limite <= 0) return null
        val n = if (arredondar) (segundos * fps).roundToInt() else quadroEm(segundos, fps)
        if (repetir) return n % total
        if (segundos >= limite && !(ultimoNaBorda && abs(segundos - limite) < .0001)) return null
        return n.coerceAtMost(total - 1)
    }
}

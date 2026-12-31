package br.com.smellsliketech.converter.dublagem

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.Processadores
import br.com.smellsliketech.converter.traduz
import java.io.File

/** O que uma qualidade da dublagem exige do celular: memória total (MiB) e núcleos com pelo menos [mhz]. */
data class ExigenciaDoCelular(val memoriaMb: Int, val nucleos: Int, val mhz: Int, val instrucoes: String?)

/** O celular medido pelo próprio aplicativo. Frequências em MHz; 0 quando o sistema não informa. */
data class Aparelho(
    val processador: String, val frequencias: List<Int>, val instrucoes: Set<String>?,
    val memoriaMb: Int, val livreMb: Int, val placa: String, val motor: Boolean,
) {
    enum class Falta { MOTOR, MEMORIA, PROCESSADOR }

    fun nucleosAcimaDe(mhz: Int) = frequencias.count { it >= mhz }

    /** O que falta para rodar; vazio quando roda. O que o sistema não informa não bloqueia ninguém. */
    fun falta(e: ExigenciaDoCelular): List<Falta> = buildList {
        if (!motor) add(Falta.MOTOR)
        if (memoriaMb < e.memoriaMb) add(Falta.MEMORIA)
        val lento = frequencias.any { it > 0 } && nucleosAcimaDe(e.mhz) < e.nucleos
        val antigo = e.instrucoes != null && instrucoes != null && e.instrucoes !in instrucoes
        if (lento || antigo) add(Falta.PROCESSADOR)
    }
}

/** Mede memória, processador e placa de vídeo para dizer, antes de baixar ou gerar, se a dublagem roda aqui. */
object CapacidadeDoAparelho {
    const val PC = "https://converter.smellsliketech.com.br/aplicativo"

    /** Só os testes trocam o aparelho medido. */
    @Volatile internal var simulado: Aparelho? = null
    @Volatile private var placa: String? = null

    fun medir(contexto: Context): Aparelho {
        simulado?.let { return it }
        val memoria = ActivityManager.MemoryInfo().also { contexto.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val nome = if (Build.VERSION.SDK_INT >= 31) listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL).filter { it.isNotBlank() && it != Build.UNKNOWN }.joinToString(" ") else ""
        return Aparelho(
            nome.ifBlank { Build.HARDWARE }, Processadores.frequenciasDoAparelho().map { (it / 1000).toInt() }, instrucoes(),
            (memoria.totalMem shr 20).toInt(), (memoria.availMem shr 20).toInt(), nomeDaPlaca(), CatalogoDaDublagem.suportado(contexto),
        )
    }

    /** As instruções que os processadores ARM anunciam; nulo fora do ARM ou sem resposta do sistema. */
    private fun instrucoes(): Set<String>? = runCatching {
        File("/proc/cpuinfo").useLines { linhas -> linhas.firstOrNull { it.startsWith("Features") }?.substringAfter(':')?.trim()?.split(' ')?.toSet() }
    }.getOrNull()

    /** O nome da placa de vídeo só existe dentro de um contexto gráfico: abre um de 1 × 1 e fecha. */
    private fun nomeDaPlaca(): String = placa ?: runCatching {
        val tela = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(tela, IntArray(1), 0, IntArray(1), 0)
        val configuracoes = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(tela, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configuracoes, 0, 1, IntArray(1), 0)
        val grafico = EGL14.eglCreateContext(tela, configuracoes[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val superficie = EGL14.eglCreatePbufferSurface(tela, configuracoes[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        try {
            EGL14.eglMakeCurrent(tela, superficie, superficie, grafico)
            GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
        } finally {
            // O display é do processo inteiro: só o que foi criado aqui é fechado.
            EGL14.eglMakeCurrent(tela, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(tela, superficie)
            EGL14.eglDestroyContext(tela, grafico)
            EGL14.eglReleaseThread()
        }
    }.getOrDefault("").also { placa = it }

    fun roda(contexto: Context, modelo: ModeloDeDublagem): Boolean = modelo.celular?.let { medir(contexto).falta(it).isEmpty() } ?: false

    /** A geração só começa se a qualidade escolhida roda neste celular. */
    fun podeGerar(contexto: Context, opcoes: String): Boolean {
        val catalogo = CatalogoDaDublagem.obter(contexto)
        return roda(contexto, catalogo.modelo(OpcoesDaDublagem.ler(opcoes, catalogo).modelo))
    }

    /** A mesma trava para quem chega sem passar pela tela, como um trabalho retomado. */
    fun exigir(contexto: Context, modelo: ModeloDeDublagem) {
        if (!roda(contexto, modelo)) throw ErroDeConversao(traduz("Este celular não tem o necessário para esta qualidade da dublagem. Use a versão para PC: {0}", PC))
    }
}

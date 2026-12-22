package br.com.smellsliketech.converter.documento

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * Editor de documentos: espelho de packages/converter-core/documento-editor.mjs (e do
 * EditableDocument.cs do Windows), conferido por documento-editor-casos.json. Kotlin puro:
 * os testes rodam no computador.
 */

data class Trecho(
    val texto: String,
    val negrito: Boolean = false,
    val italico: Boolean = false,
    val sublinhado: Boolean = false,
    val tachado: Boolean = false,
    val fonte: String? = null,
    val tamanho: Double? = null,
    val cor: String? = null,
    val realce: String? = null,
) {
    fun mesmoFormato(outro: Trecho) = negrito == outro.negrito && italico == outro.italico && sublinhado == outro.sublinhado &&
        tachado == outro.tachado && fonte == outro.fonte && tamanho == outro.tamanho && cor == outro.cor && realce == outro.realce
}

/** Mudança de formato: cada marca presente recebe o valor (null tira a marca). */
class MudancaDeFormato(val valores: Map<String, Any?>)

data class Margens(val topo: Double, val direita: Double, val baixo: Double, val esquerda: Double)
data class Pagina(val tamanho: String, val orientacao: String, val margens: Margens)
data class EstiloDoTexto(val fonte: String, val tamanho: Double, val entrelinhas: Double)
data class Cabecalho(val texto: String, val alinhamento: String)
data class Rodape(val texto: String, val alinhamento: String, val numeroDePagina: Boolean)
data class Midia(val tipo: String, val dados: String)
data class Serie(val nome: String, val valores: List<Double>)

sealed interface Bloco { val id: String }
data class Paragrafo(override val id: String, val estilo: String = "normal", val alinhamento: String = "esquerda",
    val lista: String? = null, val nivel: Int = 0, val trechos: List<Trecho> = emptyList()) : Bloco
data class Imagem(override val id: String, val midia: String, val largura: Double, val altura: Double,
    val alinhamento: String, val legenda: String) : Bloco
data class Tabela(override val id: String, val celulas: List<List<String>>, val cabecalho: Boolean) : Bloco
data class Forma(override val id: String, val forma: String, val largura: Double, val altura: Double,
    val preenchimento: String?, val contorno: String, val espessura: Double, val alinhamento: String) : Bloco
data class Grafico(override val id: String, val grafico: String, val titulo: String, val rotulos: List<String>,
    val series: List<Serie>, val largura: Double, val altura: Double, val alinhamento: String) : Bloco
data class Quebra(override val id: String) : Bloco
data class Divisor(override val id: String) : Bloco

data class DocumentoEditavel(
    val titulo: String,
    val pagina: Pagina,
    val estilo: EstiloDoTexto,
    val cabecalho: Cabecalho,
    val rodape: Rodape,
    val midias: Map<String, Midia>,
    val blocos: List<Bloco>,
)

/** Primitivas de desenho de formas e gráficos (milímetros). */
sealed interface Primitiva
data class PRetangulo(val x: Double, val y: Double, val w: Double, val h: Double, val raio: Double? = null, val cor: String? = null) : Primitiva
data class PElipse(val cx: Double, val cy: Double, val rx: Double, val ry: Double) : Primitiva
data class PPoligono(val pontos: List<Pair<Double, Double>>) : Primitiva
data class PLinha(val pontos: List<Pair<Double, Double>>, val cor: String? = null, val espessura: Double? = null) : Primitiva
data class PCirculo(val cx: Double, val cy: Double, val r: Double, val cor: String) : Primitiva
data class PSetor(val cx: Double, val cy: Double, val r: Double, val inicio: Double, val fim: Double, val cor: String) : Primitiva
data class PTexto(val x: Double, val y: Double, val texto: String, val tamanho: Double, val ancora: String, val cor: String, val negrito: Boolean) : Primitiva

/** Partes do DOCX: textos por caminho e imagens (caminho no ZIP, id da mídia). */
data class PartesDoDocx(val arquivos: LinkedHashMap<String, String>, val imagens: List<Pair<String, String>>)

object EditorDeDocumentos {
    const val FORMATO = "slt.documento"
    const val VERSAO = 1
    const val PARTE_DO_EDITOR = "slt/documento.json"
    val FONTES = listOf("Calibri", "Arial", "Times New Roman", "Georgia", "Verdana", "Courier New", "Trebuchet MS", "Garamond")
    val PAGINAS = linkedMapOf("A4" to (210.0 to 297.0), "Carta" to (215.9 to 279.4), "Oficio" to (215.9 to 355.6))
    val ESTILOS = listOf("normal", "titulo1", "titulo2", "titulo3", "citacao")
    val ALINHAMENTOS = listOf("esquerda", "centro", "direita", "justificado")
    val FORMAS = listOf("retangulo", "retangulo-arredondado", "elipse", "triangulo", "losango", "seta", "estrela", "linha")
    val GRAFICOS = listOf("colunas", "barras", "linhas", "pizza")
    val CORES_DAS_SERIES = listOf("#3D8BFF", "#F28C28", "#2BA84A", "#D64545", "#8E5BD6", "#1FA3A3", "#C9A227", "#6B7280")
    private val TIPOS_DE_IMAGEM = setOf("image/png", "image/jpeg", "image/gif")
    private const val LIMITE_DE_MIDIAS = 25 * 1024 * 1024
    private const val PT = 0.3528

    // ------------------------------------------------------------ números e textos

    private fun arred(v: Double): Long = Math.round(v)

    fun num(valor: Double): String {
        val centesimos = Math.round(abs(valor) * 100)
        val sinal = if (valor < 0 && centesimos != 0L) "-" else ""
        val inteiro = centesimos / 100
        val resto = centesimos % 100
        if (resto == 0L) return "$sinal$inteiro"
        val casas = if (resto % 10 == 0L) (resto / 10).toString() else resto.toString().padStart(2, '0')
        return "$sinal$inteiro.$casas"
    }

    fun numeroLegivel(valor: Double) = num(valor).replace(".", ",")

    fun escaparXml(texto: String): String {
        val saida = StringBuilder()
        var i = 0
        while (i < texto.length) {
            val codigo = texto.codePointAt(i)
            val n = Character.charCount(codigo)
            when {
                codigo == '&'.code -> saida.append("&amp;")
                codigo == '<'.code -> saida.append("&lt;")
                codigo == '>'.code -> saida.append("&gt;")
                codigo == '"'.code -> saida.append("&quot;")
                codigo == '\''.code -> saida.append("&apos;")
                codigo < 0x20 && codigo != 9 && codigo != 10 && codigo != 13 -> Unit
                codigo == 0xFFFE || codigo == 0xFFFF -> Unit
                else -> saida.append(texto, i, i + n)
            }
            i += n
        }
        return saida.toString()
    }

    private fun textoCss(texto: String): String {
        val saida = StringBuilder("\"")
        var i = 0
        while (i < texto.length) {
            val codigo = texto.codePointAt(i)
            val n = Character.charCount(codigo)
            when {
                codigo == '"'.code || codigo == '\\'.code -> saida.append('\\').appendCodePoint(codigo)
                codigo == 10 || codigo == 13 -> saida.append("\\A ")
                codigo < 0x20 -> Unit
                else -> saida.append(texto, i, i + n)
            }
            i += n
        }
        return saida.append('"').toString()
    }

    /** Os mesmos espaços do \s do JavaScript. */
    fun espacoJs(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r' ||
        c == '\u00A0' || c == '\u1680' || c in '\u2000'..'\u200A' || c == '\u2028' || c == '\u2029' ||
        c == '\u202F' || c == '\u205F' || c == '\u3000' || c == '\uFEFF'

    private fun aparar(s: String) = s.trim { espacoJs(it) }
    private fun apararFim(s: String) = s.trimEnd { espacoJs(it) }

    private fun corValida(cor: Any?) = cor is String && Regex("^#[0-9A-Fa-f]{6}$").matches(cor)
    private fun numero(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun limitar(v: Any?, minimo: Double, maximo: Double, padrao: Double): Double =
        numero(v)?.let { min(maximo, max(minimo, it)) } ?: padrao
    private fun umDe(v: Any?, opcoes: Collection<String>, padrao: String) = if (v is String && v in opcoes) v else padrao
    private fun umDeOuNulo(v: Any?, opcoes: Collection<String>) = if (v is String && v in opcoes) v else null
    private fun texto(v: Any?, maximo: Int) = if (v is String) v.take(maximo) else ""

    // ------------------------------------------------------------ documento

    fun documentoNovo() = DocumentoEditavel(
        titulo = "Documento sem título",
        pagina = Pagina("A4", "retrato", Margens(25.0, 20.0, 25.0, 20.0)),
        estilo = EstiloDoTexto("Calibri", 11.0, 1.15),
        cabecalho = Cabecalho("", "centro"),
        rodape = Rodape("", "centro", true),
        midias = emptyMap(),
        blocos = listOf(Paragrafo("b1")),
    )

    fun proximoId(blocos: List<Bloco>): String {
        var maior = 0L
        for (b in blocos) Regex("^b(\\d{1,9})$").find(b.id)?.let { maior = max(maior, it.groupValues[1].toLong()) }
        return "b${maior + 1}"
    }

    private fun opcional(o: JSONObject?, chave: String): Any? = if (o == null || !o.has(chave) || o.isNull(chave)) null else o.get(chave)

    private fun trechoLimpo(o: JSONObject?): Trecho {
        val tamanho = numero(opcional(o, "tamanho"))?.let { Math.round(min(96.0, max(6.0, it)) * 2) / 2.0 }
        return Trecho(
            texto = texto(opcional(o, "texto"), 100000),
            negrito = opcional(o, "negrito") == true,
            italico = opcional(o, "italico") == true,
            sublinhado = opcional(o, "sublinhado") == true,
            tachado = opcional(o, "tachado") == true,
            fonte = (opcional(o, "fonte") as? String)?.takeIf { it in FONTES },
            tamanho = tamanho,
            cor = (opcional(o, "cor") as? String)?.takeIf { corValida(it) }?.uppercase(),
            realce = (opcional(o, "realce") as? String)?.takeIf { corValida(it) }?.uppercase(),
        )
    }

    /** Abre um documento vindo de um arquivo (não confiável): só o que o modelo conhece, dentro dos limites. */
    fun validar(entrada: JSONObject): DocumentoEditavel {
        if (opcional(entrada, "formato") != FORMATO) throw IllegalArgumentException("Este arquivo não é um documento do editor.")
        val versao = numero(opcional(entrada, "versao")) ?: throw IllegalArgumentException("Este arquivo não é um documento do editor.")
        if (versao > VERSAO) throw IllegalArgumentException("Documento de uma versão mais nova do editor.")
        val pagina = entrada.optJSONObject("pagina")
        val margens = pagina?.optJSONObject("margens")
        val estilo = entrada.optJSONObject("estilo")
        val cab = entrada.optJSONObject("cabecalho")
        val rod = entrada.optJSONObject("rodape")
        val midias = LinkedHashMap<String, Midia>()
        var bytes = 0L
        entrada.optJSONObject("midias")?.let { m ->
            var contagem = 0
            for (id in m.keys()) {
                if (contagem++ >= 200) break
                val midia = m.optJSONObject(id) ?: continue
                val tipo = opcional(midia, "tipo") as? String
                val dados = opcional(midia, "dados") as? String
                if (!Regex("^m[0-9a-z-]{1,40}$").matches(id) || tipo !in TIPOS_DE_IMAGEM || dados == null) continue
                if (!Regex("^[A-Za-z0-9+/]*={0,2}$").matches(dados)) continue
                bytes += dados.length.toLong() * 3 / 4
                if (bytes > LIMITE_DE_MIDIAS) break
                midias[id] = Midia(tipo!!, dados)
            }
        }
        val vistos = HashSet<String>()
        val brutos = mutableListOf<Bloco>()
        entrada.optJSONArray("blocos")?.let { lista ->
            for (i in 0 until min(lista.length(), 5000)) {
                val b = lista.optJSONObject(i) ?: continue
                val limpo = blocoLimpo(b, midias) ?: continue
                val idBruto = opcional(b, "id") as? String
                val id = if (idBruto != null && Regex("^b\\d{1,9}$").matches(idBruto) && idBruto !in vistos) idBruto else ""
                if (id.isNotEmpty()) vistos += id
                brutos += comId(limpo, id)
            }
        }
        val blocos = mutableListOf<Bloco>()
        blocos += brutos
        for (i in blocos.indices) if (blocos[i].id.isEmpty()) blocos[i] = comId(blocos[i], proximoId(blocos))
        if (blocos.isEmpty()) blocos += Paragrafo("b1")
        val alinhamentosCurtos = listOf("esquerda", "centro", "direita")
        return DocumentoEditavel(
            titulo = texto(opcional(entrada, "titulo"), 200).ifEmpty { "Documento sem título" },
            pagina = Pagina(
                umDe(opcional(pagina, "tamanho"), PAGINAS.keys, "A4"),
                umDe(opcional(pagina, "orientacao"), listOf("retrato", "paisagem"), "retrato"),
                Margens(
                    limitar(opcional(margens, "topo"), 0.0, 80.0, 25.0), limitar(opcional(margens, "direita"), 0.0, 80.0, 20.0),
                    limitar(opcional(margens, "baixo"), 0.0, 80.0, 25.0), limitar(opcional(margens, "esquerda"), 0.0, 80.0, 20.0),
                ),
            ),
            estilo = EstiloDoTexto(
                umDe(opcional(estilo, "fonte"), FONTES, "Calibri"),
                Math.round(limitar(opcional(estilo, "tamanho"), 6.0, 96.0, 11.0) * 2) / 2.0,
                limitar(opcional(estilo, "entrelinhas"), 1.0, 3.0, 1.15),
            ),
            cabecalho = Cabecalho(texto(opcional(cab, "texto"), 500), umDe(opcional(cab, "alinhamento"), alinhamentosCurtos, "centro")),
            rodape = Rodape(texto(opcional(rod, "texto"), 500), umDe(opcional(rod, "alinhamento"), alinhamentosCurtos, "centro"),
                opcional(rod, "numeroDePagina") != false),
            midias = midias,
            blocos = blocos,
        )
    }

    fun comId(b: Bloco, id: String): Bloco = when (b) {
        is Paragrafo -> b.copy(id = id)
        is Imagem -> b.copy(id = id)
        is Tabela -> b.copy(id = id)
        is Forma -> b.copy(id = id)
        is Grafico -> b.copy(id = id)
        is Quebra -> b.copy(id = id)
        is Divisor -> b.copy(id = id)
    }

    private fun blocoLimpo(b: JSONObject, midias: Map<String, Midia>): Bloco? {
        val alinhamento = umDe(opcional(b, "alinhamento"), ALINHAMENTOS, "esquerda")
        val curto = umDe(alinhamento, listOf("esquerda", "centro", "direita"), "centro")
        return when (opcional(b, "tipo")) {
            "paragrafo" -> {
                val lista = b.optJSONArray("trechos")
                val trechos = if (lista == null) emptyList() else List(min(lista.length(), 2000)) { trechoLimpo(lista.optJSONObject(it)) }
                Paragrafo("", umDe(opcional(b, "estilo"), ESTILOS, "normal"), alinhamento,
                    umDeOuNulo(opcional(b, "lista"), listOf("marcadores", "numerada")),
                    Math.round(limitar(opcional(b, "nivel"), 0.0, 4.0, 0.0)).toInt(), normalizarTrechos(trechos))
            }
            "imagem" -> {
                val midia = opcional(b, "midia") as? String
                if (midia == null || midia !in midias) null
                else Imagem("", midia, limitar(opcional(b, "largura"), 5.0, 400.0, 100.0), limitar(opcional(b, "altura"), 5.0, 400.0, 60.0),
                    curto, texto(opcional(b, "legenda"), 500))
            }
            "tabela" -> {
                val bruto = b.optJSONArray("celulas")
                val linhas = if (bruto == null) emptyList() else List(min(bruto.length(), 200)) { l ->
                    val linha = bruto.optJSONArray(l)
                    if (linha == null) emptyList() else List(min(linha.length(), 30)) { c -> texto(opcional2(linha, c), 5000) }
                }
                val colunas = max(1, linhas.maxOfOrNull { it.size } ?: 0)
                val base = linhas.ifEmpty { listOf(listOf("")) }
                Tabela("", base.map { l -> List(colunas) { l.getOrElse(it) { "" } } }, opcional(b, "cabecalho") != false)
            }
            "forma" -> Forma("", umDe(opcional(b, "forma"), FORMAS, "retangulo"),
                limitar(opcional(b, "largura"), 2.0, 400.0, 60.0), limitar(opcional(b, "altura"), 0.5, 400.0, 30.0),
                (opcional(b, "preenchimento") as? String)?.takeIf { corValida(it) }?.uppercase(),
                (opcional(b, "contorno") as? String)?.takeIf { corValida(it) }?.uppercase() ?: "#1F2937",
                limitar(opcional(b, "espessura"), 0.0, 20.0, 1.0), curto)
            "grafico" -> {
                val r = b.optJSONArray("rotulos")
                val rotulos = if (r == null) emptyList() else List(min(r.length(), 50)) { texto(opcional2(r, it), 80) }
                val s = b.optJSONArray("series")
                val series = if (s == null) emptyList() else List(min(s.length(), 8)) { j ->
                    val serie = s.optJSONObject(j)
                    val valores = serie?.optJSONArray("valores")
                    Serie(texto(opcional(serie, "nome"), 80), rotulos.indices.map { i -> limitar(valores?.let { opcional2(it, i) }, -1e12, 1e12, 0.0) })
                }
                Grafico("", umDe(opcional(b, "grafico"), GRAFICOS, "colunas"), texto(opcional(b, "titulo"), 200), rotulos,
                    series.ifEmpty { listOf(Serie("Série 1", rotulos.map { 0.0 })) },
                    limitar(opcional(b, "largura"), 40.0, 400.0, 150.0), limitar(opcional(b, "altura"), 30.0, 400.0, 90.0), curto)
            }
            "quebra" -> Quebra("")
            "divisor" -> Divisor("")
            else -> null
        }
    }

    private fun opcional2(a: JSONArray, i: Int): Any? = if (i >= a.length() || a.isNull(i)) null else a.get(i)

    // ------------------------------------------------------------ trechos

    fun textoDosTrechos(trechos: List<Trecho>) = trechos.joinToString("") { it.texto }

    fun normalizarTrechos(trechos: List<Trecho>): List<Trecho> {
        val saida = mutableListOf<Trecho>()
        for (t in trechos) {
            if (t.texto.isEmpty()) continue
            val anterior = saida.lastOrNull()
            if (anterior != null && anterior.mesmoFormato(t)) saida[saida.size - 1] = anterior.copy(texto = anterior.texto + t.texto)
            else saida += t
        }
        return saida
    }

    fun formatoNaPosicao(trechos: List<Trecho>, posicao: Int): Trecho {
        var inicio = 0
        var ultimo = Trecho("")
        for (t in trechos) {
            val fim = inicio + t.texto.length
            if (posicao < fim) return t.copy(texto = "")
            ultimo = t.copy(texto = "")
            inicio = fim
        }
        return ultimo
    }

    fun fatiar(trechos: List<Trecho>, inicio: Int, fim: Int): List<Trecho> {
        val saida = mutableListOf<Trecho>()
        var posicao = 0
        for (t in trechos) {
            val a = max(inicio, posicao)
            val b = min(fim, posicao + t.texto.length)
            if (a < b) saida += t.copy(texto = t.texto.substring(a - posicao, b - posicao))
            posicao += t.texto.length
        }
        return saida
    }

    fun aplicarEdicao(trechos: List<Trecho>, novoTexto: String, formatoDoNovo: Trecho? = null): List<Trecho> {
        val antigo = textoDosTrechos(trechos)
        if (antigo == novoTexto) return normalizarTrechos(trechos)
        var prefixo = 0
        val menor = min(antigo.length, novoTexto.length)
        while (prefixo < menor && antigo[prefixo] == novoTexto[prefixo]) prefixo++
        var sufixo = 0
        while (sufixo < menor - prefixo && antigo[antigo.length - 1 - sufixo] == novoTexto[novoTexto.length - 1 - sufixo]) sufixo++
        val inserido = novoTexto.substring(prefixo, novoTexto.length - sufixo)
        val formato = formatoDoNovo ?: if (prefixo > 0) formatoNaPosicao(trechos, prefixo - 1) else formatoNaPosicao(trechos, 0)
        return normalizarTrechos(fatiar(trechos, 0, prefixo) + formato.copy(texto = inserido) + fatiar(trechos, antigo.length - sufixo, antigo.length))
    }

    private fun aplicar(t: Trecho, mudanca: MudancaDeFormato): Trecho {
        var n = t
        for ((marca, v) in mudanca.valores) {
            n = when (marca) {
                "negrito" -> n.copy(negrito = v == true)
                "italico" -> n.copy(italico = v == true)
                "sublinhado" -> n.copy(sublinhado = v == true)
                "tachado" -> n.copy(tachado = v == true)
                "fonte" -> n.copy(fonte = v as? String)
                "tamanho" -> n.copy(tamanho = (v as? Number)?.toDouble())
                "cor" -> n.copy(cor = v as? String)
                "realce" -> n.copy(realce = v as? String)
                else -> n
            }
        }
        return n
    }

    fun formatarIntervalo(trechos: List<Trecho>, inicio: Int, fim: Int, mudanca: MudancaDeFormato): List<Trecho> {
        val total = textoDosTrechos(trechos).length
        val a = max(0, min(inicio, fim))
        val b = min(total, max(inicio, fim))
        if (a >= b) return normalizarTrechos(trechos)
        return normalizarTrechos(fatiar(trechos, 0, a) + fatiar(trechos, a, b).map { aplicar(it, mudanca) } + fatiar(trechos, b, total))
    }

    /** Formato comum ao intervalo (texto vazio; marcas sem acordo ficam desligadas). */
    fun formatoDoIntervalo(trechos: List<Trecho>, inicio: Int, fim: Int): Trecho {
        val a = min(inicio, fim)
        val b = max(inicio, fim)
        if (a == b) return formatoNaPosicao(trechos, max(0, a - 1))
        val partes = fatiar(trechos, a, b)
        if (partes.isEmpty()) return Trecho("")
        var comum = partes[0].copy(texto = "")
        for (p in partes.drop(1)) {
            comum = Trecho("",
                comum.negrito && p.negrito, comum.italico && p.italico, comum.sublinhado && p.sublinhado, comum.tachado && p.tachado,
                comum.fonte.takeIf { it == p.fonte }, comum.tamanho.takeIf { it == p.tamanho },
                comum.cor.takeIf { it == p.cor }, comum.realce.takeIf { it == p.realce })
        }
        return comum
    }

    // ------------------------------------------------------------ importar texto

    fun deTexto(textoDoArquivo: String): DocumentoEditavel {
        val blocos = mutableListOf<Bloco>()
        val linhas = textoDoArquivo.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        var tabela: MutableList<List<String>>? = null
        fun fecharTabela() {
            tabela?.let { t ->
                val colunas = max(1, t.maxOf { it.size })
                blocos += Tabela(proximoId(blocos), t.map { l -> List(colunas) { l.getOrElse(it) { "" } } }, true)
            }
            tabela = null
        }
        for (crua in linhas) {
            val linha = apararFim(crua)
            if (linha.contains('\t') && linha.split("\t").size >= 2) {
                (tabela ?: mutableListOf<List<String>>().also { tabela = it }).add(linha.split("\t").map { aparar(it) })
                continue
            }
            fecharTabela()
            val limpa = aparar(linha)
            if (limpa.isEmpty()) continue
            var lista: String? = null
            var conteudo = limpa
            val marcador = Regex("^[•\\-*·▪◦]\\s+(.*)$").find(limpa)
            val numero = Regex("^\\d{1,3}[.)]\\s+(.*)$").find(limpa)
            if (marcador != null) { lista = "marcadores"; conteudo = marcador.groupValues[1] }
            else if (numero != null) { lista = "numerada"; conteudo = numero.groupValues[1] }
            blocos += Paragrafo(proximoId(blocos), lista = lista, trechos = listOf(Trecho(conteudo)))
        }
        fecharTabela()
        return documentoNovo().copy(blocos = blocos.ifEmpty { listOf(Paragrafo("b1")) })
    }

    fun numeracao(blocos: List<Bloco>): List<Int> {
        val numeros = mutableListOf<Int>()
        val contagem = IntArray(5)
        var anteriorNumerada = false
        for (b in blocos) {
            if (b is Paragrafo && b.lista == "numerada") {
                if (!anteriorNumerada) contagem.fill(0)
                contagem[b.nivel]++
                for (n in b.nivel + 1 until contagem.size) contagem[n] = 0
                numeros += contagem[b.nivel]
                anteriorNumerada = true
            } else {
                numeros += 0
                anteriorNumerada = false
            }
        }
        return numeros
    }

    // ------------------------------------------------------------ formas e gráficos

    private val ESTRELA = listOf(
        0.0 to -1.0, 0.587785252292473 to -0.809016994374947, 0.951056516295154 to -0.309016994374947,
        0.951056516295154 to 0.309016994374947, 0.587785252292473 to 0.809016994374947, 0.0 to 1.0,
        -0.587785252292473 to 0.809016994374947, -0.951056516295154 to 0.309016994374947,
        -0.951056516295154 to -0.309016994374947, -0.587785252292473 to -0.809016994374947,
    )

    fun geometriaDaForma(forma: String, largura: Double, altura: Double): List<Primitiva> {
        val w = largura
        val h = altura
        return when (forma) {
            "retangulo-arredondado" -> listOf(PRetangulo(0.0, 0.0, w, h, min(w, h) * 0.15))
            "elipse" -> listOf(PElipse(w / 2, h / 2, w / 2, h / 2))
            "triangulo" -> listOf(PPoligono(listOf(w / 2 to 0.0, w to h, 0.0 to h)))
            "losango" -> listOf(PPoligono(listOf(w / 2 to 0.0, w to h / 2, w / 2 to h, 0.0 to h / 2)))
            "seta" -> {
                val cabeca = min(w * 0.4, h)
                listOf(PPoligono(listOf(0.0 to h * 0.25, w - cabeca to h * 0.25, w - cabeca to 0.0, w to h / 2, w - cabeca to h, w - cabeca to h * 0.75, 0.0 to h * 0.75)))
            }
            "estrela" -> listOf(PPoligono(ESTRELA.mapIndexed { i, (c, s) ->
                val r = if (i % 2 == 0) 1.0 else 0.4
                (w / 2 + c * r * (w / 2)) to (h / 2 + s * r * (h / 2))
            }))
            "linha" -> listOf(PLinha(listOf(0.0 to h / 2, w to h / 2)))
            else -> listOf(PRetangulo(0.0, 0.0, w, h, 0.0))
        }
    }

    fun escalaRedonda(valor: Double): Double {
        if (!(valor > 0)) return 1.0
        var potencia = 1.0
        while (potencia * 10 <= valor) potencia *= 10
        while (potencia > valor) potencia /= 10
        for (fator in listOf(1.0, 2.0, 5.0, 10.0)) if (fator * potencia >= valor) return fator * potencia
        return 10 * potencia
    }

    fun geometriaDoGrafico(g: Grafico): List<Primitiva> {
        val w = g.largura
        val h = g.altura
        val saida = mutableListOf<Primitiva>()
        val corTexto = "#1F2937"
        var topo = 4.0
        if (g.titulo.isNotEmpty()) {
            saida += PTexto(w / 2, 4 + 11 * PT, g.titulo, 11.0, "meio", corTexto, true)
            topo = 6 + 11 * PT + 2
        }
        val itens = if (g.grafico == "pizza") g.rotulos else g.series.map { it.nome }
        val baixo = h - 4 - (if (itens.isNotEmpty()) 8 * PT + 3 else 0.0)
        if (itens.isNotEmpty()) {
            val passo = w / itens.size
            itens.forEachIndexed { i, nome ->
                val x = passo * i + 3
                val y = h - 4 - 8 * PT
                saida += PRetangulo(x, y, 3.0, 3.0, null, CORES_DAS_SERIES[i % CORES_DAS_SERIES.size])
                saida += PTexto(x + 4, y + 3, nome, 8.0, "inicio", corTexto, false)
            }
        }
        if (g.grafico == "pizza") {
            val valores = g.rotulos.indices.map { i -> max(0.0, g.series.firstOrNull()?.valores?.getOrNull(i) ?: 0.0) }
            val total = valores.fold(0.0) { a, b -> a + b }
            val r = max(1.0, min(w - 8, baixo - topo) / 2)
            val cx = w / 2
            val cy = topo + (baixo - topo) / 2
            var angulo = 0.0
            valores.forEachIndexed { i, v ->
                if (total <= 0 || v <= 0) return@forEachIndexed
                val fim = angulo + (v / total) * 360
                saida += PSetor(cx, cy, r, angulo, fim, CORES_DAS_SERIES[i % CORES_DAS_SERIES.size])
                angulo = fim
            }
            if (total <= 0) saida += PCirculo(cx, cy, r, "#E5E7EB")
            return saida
        }
        val todos = g.series.flatMap { it.valores }
        val maiorValor = todos.fold(0.0) { a, b -> max(a, b) }
        val menorValor = todos.fold(0.0) { a, b -> min(a, b) }
        val maximo = escalaRedonda(maiorValor)
        val minimo = if (menorValor < 0) -escalaRedonda(-menorValor) else 0.0
        val horizontal = g.grafico == "barras"
        val esquerda = 4 + 7 * PT * max(numeroLegivel(maximo).length, numeroLegivel(minimo).length) * 0.6 + 2
        val ax = if (horizontal) 4 + 8 * PT * 6 else esquerda
        val ay = topo
        val aw = w - 4 - ax
        val ah = baixo - 8 * PT - 3 - topo
        if (aw <= 1 || ah <= 1) return saida
        val faixa = (maximo - minimo).let { if (it == 0.0) 1.0 else it }
        val n = max(1, g.rotulos.size)
        for (k in 0..5) {
            val valor = minimo + (faixa * k) / 5
            if (horizontal) {
                val x = ax + (aw * k) / 5
                saida += PLinha(listOf(x to ay, x to ay + ah), "#E5E7EB", 0.2)
                saida += PTexto(x, ay + ah + 7 * PT + 1, numeroLegivel(valor), 7.0, "meio", corTexto, false)
            } else {
                val y = ay + ah - (ah * k) / 5
                saida += PLinha(listOf(ax to y, ax + aw to y), "#E5E7EB", 0.2)
                saida += PTexto(ax - 1.5, y + 7 * PT / 3, numeroLegivel(valor), 7.0, "fim", corTexto, false)
            }
        }
        fun zero(valor: Double) = if (horizontal) ax + (aw * (valor - minimo)) / faixa else ay + ah - (ah * (valor - minimo)) / faixa
        g.rotulos.forEachIndexed { i, rotulo ->
            if (horizontal) {
                val y = ay + (ah * (i + 0.5)) / n
                saida += PTexto(ax - 1.5, y + 8 * PT / 3, rotulo, 8.0, "fim", corTexto, false)
            } else {
                val x = ax + (aw * (i + 0.5)) / n
                saida += PTexto(x, ay + ah + 8 * PT + 1, rotulo, 8.0, "meio", corTexto, false)
            }
        }
        if (g.grafico == "linhas") {
            g.series.forEachIndexed { j, s ->
                val cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.size]
                val pontos = s.valores.mapIndexed { i, v -> (ax + (aw * (i + 0.5)) / n) to zero(v) }
                if (pontos.size > 1) saida += PLinha(pontos, cor, 0.6)
                for ((x, y) in pontos) saida += PCirculo(x, y, 0.9, cor)
            }
        } else {
            val grupo = (if (horizontal) ah else aw) / n
            val largura = (grupo * 0.7) / max(1, g.series.size)
            g.series.forEachIndexed { j, s ->
                val cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.size]
                s.valores.forEachIndexed { i, v ->
                    val inicio = grupo * i + grupo * 0.15 + largura * j
                    val a = zero(0.0)
                    val b = zero(v)
                    saida += if (horizontal) PRetangulo(min(a, b), ay + inicio, abs(b - a), largura, null, cor)
                    else PRetangulo(ax + inicio, min(a, b), largura, abs(b - a), null, cor)
                }
            }
        }
        saida += if (horizontal) PLinha(listOf(zero(0.0) to ay, zero(0.0) to ay + ah), "#6B7280", 0.3)
        else PLinha(listOf(ax to zero(0.0), ax + aw to zero(0.0)), "#6B7280", 0.3)
        return saida
    }

    fun pontoNoCirculo(cx: Double, cy: Double, r: Double, graus: Double): Pair<Double, Double> {
        val rad = ((graus - 90) * Math.PI) / 180
        return (cx + r * cos(rad)) to (cy + r * sin(rad))
    }

    // ------------------------------------------------------------ HTML

    private fun svgDasPrimitivas(primitivas: List<Primitiva>, largura: Double, altura: Double, preenchimento: String?, contorno: String?, espessura: Double): String {
        val svg = StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${num(largura)}mm\" height=\"${num(altura)}mm\" viewBox=\"0 0 ${num(largura)} ${num(altura)}\">")
        fun tinta(cor: String?) = if (cor != null) " fill=\"$cor\"" else " fill=\"none\""
        val traco = if (contorno != null) " stroke=\"$contorno\" stroke-width=\"${num(espessura * PT)}\"" else ""
        fun pontos(p: List<Pair<Double, Double>>) = p.joinToString(" ") { (x, y) -> "${num(x)},${num(y)}" }
        for (p in primitivas) {
            when (p) {
                is PRetangulo -> svg.append("<rect x=\"${num(p.x)}\" y=\"${num(p.y)}\" width=\"${num(p.w)}\" height=\"${num(p.h)}\"")
                    .append(if (p.raio != null && p.raio != 0.0) " rx=\"${num(p.raio)}\"" else "")
                    .append(tinta(p.cor ?: preenchimento)).append(if (p.cor != null) "" else traco).append("/>")
                is PElipse -> svg.append("<ellipse cx=\"${num(p.cx)}\" cy=\"${num(p.cy)}\" rx=\"${num(p.rx)}\" ry=\"${num(p.ry)}\"${tinta(preenchimento)}$traco/>")
                is PPoligono -> svg.append("<polygon points=\"${pontos(p.pontos)}\"${tinta(preenchimento)}$traco/>")
                is PLinha -> {
                    val cor = p.cor ?: contorno ?: "#000000"
                    val largura2 = p.espessura ?: (espessura * PT)
                    svg.append("<polyline points=\"${pontos(p.pontos)}\" fill=\"none\" stroke=\"$cor\" stroke-width=\"${num(largura2)}\"/>")
                }
                is PCirculo -> svg.append("<circle cx=\"${num(p.cx)}\" cy=\"${num(p.cy)}\" r=\"${num(p.r)}\" fill=\"${p.cor}\"/>")
                is PSetor -> if (p.fim - p.inicio >= 359.999) {
                    svg.append("<circle cx=\"${num(p.cx)}\" cy=\"${num(p.cy)}\" r=\"${num(p.r)}\" fill=\"${p.cor}\"/>")
                } else {
                    val (x0, y0) = pontoNoCirculo(p.cx, p.cy, p.r, p.inicio)
                    val (x1, y1) = pontoNoCirculo(p.cx, p.cy, p.r, p.fim)
                    val grande = if (p.fim - p.inicio > 180) 1 else 0
                    svg.append("<path d=\"M${num(p.cx)} ${num(p.cy)} L${num(x0)} ${num(y0)} A${num(p.r)} ${num(p.r)} 0 $grande 1 ${num(x1)} ${num(y1)} Z\" fill=\"${p.cor}\" stroke=\"#FFFFFF\" stroke-width=\"0.3\"/>")
                }
                is PTexto -> {
                    val ancora = when (p.ancora) { "meio" -> "middle"; "fim" -> "end"; else -> "start" }
                    svg.append("<text x=\"${num(p.x)}\" y=\"${num(p.y)}\" font-size=\"${num(p.tamanho * PT)}\" text-anchor=\"$ancora\" fill=\"${p.cor}\"")
                        .append(if (p.negrito) " font-weight=\"bold\"" else "").append(">${escaparXml(p.texto)}</text>")
                }
            }
        }
        return svg.append("</svg>").toString()
    }

    private fun estiloDoTrecho(t: Trecho): String {
        val css = mutableListOf<String>()
        if (t.negrito) css += "font-weight:bold"
        if (t.italico) css += "font-style:italic"
        val decoracao = listOf(if (t.sublinhado) "underline" else "", if (t.tachado) "line-through" else "").filter { it.isNotEmpty() }.joinToString(" ")
        if (decoracao.isNotEmpty()) css += "text-decoration:$decoracao"
        t.fonte?.let { css += "font-family:'$it'" }
        t.tamanho?.let { css += "font-size:${num(it)}pt" }
        t.cor?.let { css += "color:$it" }
        t.realce?.let { css += "background:$it" }
        return css.joinToString(";")
    }

    private fun htmlDosTrechos(trechos: List<Trecho>) = trechos.joinToString("") { t ->
        val conteudo = escaparXml(t.texto).replace("\n", "<br>")
        val estilo = estiloDoTrecho(t)
        if (estilo.isNotEmpty()) "<span style=\"$estilo\">$conteudo</span>" else conteudo
    }

    private val TAG = mapOf("normal" to "p", "titulo1" to "h1", "titulo2" to "h2", "titulo3" to "h3", "citacao" to "blockquote")
    private val ALINHA_CSS = mapOf("esquerda" to "left", "centro" to "center", "direita" to "right", "justificado" to "justify")

    fun tamanhoDaPagina(pagina: Pagina): Pair<Double, Double> {
        val (a, b) = PAGINAS[pagina.tamanho] ?: PAGINAS.getValue("A4")
        return if (pagina.orientacao == "paisagem") b to a else a to b
    }

    fun paraHtml(doc: DocumentoEditavel): String {
        val (largura, altura) = tamanhoDaPagina(doc.pagina)
        val m = doc.pagina.margens
        val caixa = mapOf("esquerda" to "left", "centro" to "center", "direita" to "right")
        val pagina = StringBuilder("@page{size:${num(largura)}mm ${num(altura)}mm;margin:${num(m.topo)}mm ${num(m.direita)}mm ${num(m.baixo)}mm ${num(m.esquerda)}mm;")
        if (doc.cabecalho.texto.isNotEmpty()) pagina.append("@top-${caixa[doc.cabecalho.alinhamento]}{content:${textoCss(doc.cabecalho.texto)};font-size:9pt;color:#4B5563}")
        if (doc.rodape.texto.isNotEmpty() || doc.rodape.numeroDePagina) {
            val partes = mutableListOf<String>()
            if (doc.rodape.texto.isNotEmpty()) partes += textoCss(doc.rodape.texto)
            if (doc.rodape.texto.isNotEmpty() && doc.rodape.numeroDePagina) partes += "\" · \""
            if (doc.rodape.numeroDePagina) partes += "\"Página \" counter(page) \" de \" counter(pages)"
            pagina.append("@bottom-${caixa[doc.rodape.alinhamento]}{content:${partes.joinToString(" ")};font-size:9pt;color:#4B5563}")
        }
        pagina.append("}")
        val css = "$pagina\n" +
            "body{margin:0;font-family:'${doc.estilo.fonte}',sans-serif;font-size:${num(doc.estilo.tamanho)}pt;line-height:${num(doc.estilo.entrelinhas)};color:#000000}\n" +
            "p,h1,h2,h3,blockquote{margin:0 0 6pt}\n" +
            "h1{font-size:20pt}h2{font-size:16pt}h3{font-size:13pt}\n" +
            "blockquote{margin-left:10mm;font-style:italic;color:#374151}\n" +
            ".item{display:flex;gap:2mm}.marca{flex:none;min-width:5mm}\n" +
            "table{border-collapse:collapse;width:100%;margin:0 0 6pt}td,th{border:0.5pt solid #6B7280;padding:1.5pt 4pt;vertical-align:top;text-align:left}th{background:#F3F4F6}\n" +
            "figure{margin:0 0 6pt}figcaption{font-size:9pt;font-style:italic;color:#4B5563}\n" +
            "hr{border:0;border-top:0.75pt solid #6B7280;margin:6pt 0}\n" +
            ".quebra{break-after:page}"
        val numeros = numeracao(doc.blocos)
        val marcadores = listOf("•", "◦", "▪", "•", "◦")
        val corpo = StringBuilder()
        fun alinha(a: String) = " style=\"text-align:${ALINHA_CSS[a] ?: "left"}\""
        doc.blocos.forEachIndexed { i, b ->
            when (b) {
                is Paragrafo -> {
                    val tag = TAG[b.estilo] ?: "p"
                    val conteudo = htmlDosTrechos(b.trechos).ifEmpty { "<br>" }
                    if (b.lista != null) {
                        val marca = if (b.lista == "numerada") "${numeros[i]}." else marcadores[b.nivel]
                        corpo.append("<div class=\"item\" style=\"margin-left:${num(6.0 * b.nivel)}mm\"><span class=\"marca\">$marca</span><$tag${alinha(b.alinhamento)}>$conteudo</$tag></div>\n")
                    } else {
                        val recuo = if (b.nivel != 0) ";margin-left:${num(10.0 * b.nivel)}mm" else ""
                        corpo.append("<$tag style=\"text-align:${ALINHA_CSS[b.alinhamento]}$recuo\">$conteudo</$tag>\n")
                    }
                }
                is Imagem -> {
                    val midia = doc.midias.getValue(b.midia)
                    val legenda = if (b.legenda.isNotEmpty()) "<figcaption>${escaparXml(b.legenda)}</figcaption>" else ""
                    corpo.append("<figure${alinha(b.alinhamento)}><img src=\"data:${midia.tipo};base64,${midia.dados}\" style=\"width:${num(b.largura)}mm;height:${num(b.altura)}mm\" alt=\"${escaparXml(b.legenda)}\">$legenda</figure>\n")
                }
                is Tabela -> {
                    corpo.append("<table>")
                    b.celulas.forEachIndexed { l, linha ->
                        val cela = if (b.cabecalho && l == 0) "th" else "td"
                        corpo.append("<tr>").append(linha.joinToString("") { c -> "<$cela>${escaparXml(c).replace("\n", "<br>")}</$cela>" }).append("</tr>")
                    }
                    corpo.append("</table>\n")
                }
                is Forma -> {
                    val alturaDaForma = if (b.forma == "linha") max(b.altura, b.espessura * PT) else b.altura
                    corpo.append("<div${alinha(b.alinhamento)}>${svgDasPrimitivas(geometriaDaForma(b.forma, b.largura, alturaDaForma), b.largura, alturaDaForma, b.preenchimento, b.contorno, b.espessura)}</div>\n")
                }
                is Grafico -> corpo.append("<div${alinha(b.alinhamento)}>${svgDasPrimitivas(geometriaDoGrafico(b), b.largura, b.altura, null, null, 0.0)}</div>\n")
                is Quebra -> corpo.append("<div class=\"quebra\"></div>\n")
                is Divisor -> corpo.append("<hr>\n")
            }
        }
        return "<!DOCTYPE html>\n<html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>${escaparXml(doc.titulo)}</title><style>$css</style></head><body>\n$corpo</body></html>\n"
    }

    // ------------------------------------------------------------ DOCX

    private const val MM_TWIP = 56.6929133858
    private fun twip(mm: Double) = arred(mm * MM_TWIP)
    private fun emu(mm: Double) = arred(mm * 36000)
    private val JC = mapOf("esquerda" to "left", "centro" to "center", "direita" to "right", "justificado" to "both")
    private val ESTILO_DOCX = mapOf("titulo1" to "Heading1", "titulo2" to "Heading2", "titulo3" to "Heading3", "citacao" to "Quote")
    private val GEOMETRIA_DOCX = mapOf("retangulo" to "rect", "retangulo-arredondado" to "roundRect", "elipse" to "ellipse",
        "triangulo" to "triangle", "losango" to "diamond", "seta" to "rightArrow", "estrela" to "star5", "linha" to "line")
    private val EXTENSAO = mapOf("image/png" to "png", "image/jpeg" to "jpeg", "image/gif" to "gif")
    private const val NS_DOC = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\" xmlns:c=\"http://schemas.openxmlformats.org/drawingml/2006/chart\" xmlns:wps=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\" xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\" mc:Ignorable=\"wps\""
    private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    private fun runsDocx(trechos: List<Trecho>): String = trechos.joinToString("") { t ->
        val pr = StringBuilder()
        t.fonte?.let { val f = escaparXml(it); pr.append("<w:rFonts w:ascii=\"$f\" w:hAnsi=\"$f\" w:cs=\"$f\"/>") }
        if (t.negrito) pr.append("<w:b/>")
        if (t.italico) pr.append("<w:i/>")
        if (t.tachado) pr.append("<w:strike/>")
        t.cor?.let { pr.append("<w:color w:val=\"${it.substring(1)}\"/>") }
        t.tamanho?.let { val sz = arred(it * 2); pr.append("<w:sz w:val=\"$sz\"/><w:szCs w:val=\"$sz\"/>") }
        t.realce?.let { pr.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"${it.substring(1)}\"/>") }
        if (t.sublinhado) pr.append("<w:u w:val=\"single\"/>")
        val conteudo = StringBuilder()
        var inicio = 0
        fun texto(ate: Int) { if (ate > inicio) conteudo.append("<w:t xml:space=\"preserve\">${escaparXml(t.texto.substring(inicio, ate))}</w:t>") }
        for (i in t.texto.indices) {
            val c = t.texto[i]
            if (c == '\n' || c == '\t') {
                texto(i)
                conteudo.append(if (c == '\n') "<w:br/>" else "<w:tab/>")
                inicio = i + 1
            }
        }
        texto(t.texto.length)
        "<w:r>${if (pr.isNotEmpty()) "<w:rPr>$pr</w:rPr>" else ""}$conteudo</w:r>"
    }

    private fun desenhoInline(id: Int, larguraMm: Double, alturaMm: Double, grafico: String) =
        "<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"${emu(larguraMm)}\" cy=\"${emu(alturaMm)}\"/><wp:docPr id=\"$id\" name=\"Objeto $id\"/><a:graphic>$grafico</a:graphic></wp:inline></w:drawing></w:r>"

    private fun graficoDocx(g: Grafico): String {
        val seriesXml = g.series.mapIndexed { j, s ->
            val cor = CORES_DAS_SERIES[j % CORES_DAS_SERIES.size].substring(1)
            val cat = "<c:cat><c:strLit><c:ptCount val=\"${g.rotulos.size}\"/>" + g.rotulos.mapIndexed { i, r -> "<c:pt idx=\"$i\"><c:v>${escaparXml(r)}</c:v></c:pt>" }.joinToString("") + "</c:strLit></c:cat>"
            val v = "<c:val><c:numLit><c:formatCode>General</c:formatCode><c:ptCount val=\"${s.valores.size}\"/>" + s.valores.mapIndexed { i, x -> "<c:pt idx=\"$i\"><c:v>${num(x)}</c:v></c:pt>" }.joinToString("") + "</c:numLit></c:val>"
            val pontos = if (g.grafico == "pizza") g.rotulos.indices.joinToString("") { i ->
                "<c:dPt><c:idx val=\"$i\"/><c:bubble3D val=\"0\"/><c:spPr><a:solidFill><a:srgbClr val=\"${CORES_DAS_SERIES[i % CORES_DAS_SERIES.size].substring(1)}\"/></a:solidFill></c:spPr></c:dPt>"
            } else ""
            val visual = when (g.grafico) {
                "linhas" -> "<c:spPr><a:ln w=\"22225\"><a:solidFill><a:srgbClr val=\"$cor\"/></a:solidFill></a:ln></c:spPr><c:marker><c:symbol val=\"circle\"/><c:size val=\"5\"/></c:marker>"
                "pizza" -> ""
                else -> "<c:spPr><a:solidFill><a:srgbClr val=\"$cor\"/></a:solidFill></c:spPr><c:invertIfNegative val=\"0\"/>"
            }
            "<c:ser><c:idx val=\"$j\"/><c:order val=\"$j\"/><c:tx><c:v>${escaparXml(s.nome)}</c:v></c:tx>$visual$pontos$cat$v${if (g.grafico == "linhas") "<c:smooth val=\"0\"/>" else ""}</c:ser>"
        }.joinToString("")
        val eixos = "<c:axId val=\"111111111\"/><c:axId val=\"222222222\"/>"
        val tipo = when (g.grafico) {
            "pizza" -> "<c:pieChart><c:varyColors val=\"1\"/>$seriesXml<c:firstSliceAng val=\"0\"/></c:pieChart>"
            "linhas" -> "<c:lineChart><c:grouping val=\"standard\"/><c:varyColors val=\"0\"/>$seriesXml<c:marker val=\"1\"/>$eixos</c:lineChart>"
            else -> "<c:barChart><c:barDir val=\"${if (g.grafico == "barras") "bar" else "col"}\"/><c:grouping val=\"clustered\"/><c:varyColors val=\"0\"/>$seriesXml<c:gapWidth val=\"80\"/>$eixos</c:barChart>"
        }
        val eixosXml = if (g.grafico == "pizza") "" else
            "<c:catAx><c:axId val=\"111111111\"/><c:scaling><c:orientation val=\"minMax\"/></c:scaling><c:delete val=\"0\"/><c:axPos val=\"${if (g.grafico == "barras") "l" else "b"}\"/><c:numFmt formatCode=\"General\" sourceLinked=\"0\"/><c:tickLblPos val=\"nextTo\"/><c:crossAx val=\"222222222\"/><c:crosses val=\"autoZero\"/><c:auto val=\"1\"/><c:lblAlgn val=\"ctr\"/><c:lblOffset val=\"100\"/></c:catAx>" +
                "<c:valAx><c:axId val=\"222222222\"/><c:scaling><c:orientation val=\"minMax\"/></c:scaling><c:delete val=\"0\"/><c:axPos val=\"${if (g.grafico == "barras") "b" else "l"}\"/><c:majorGridlines/><c:numFmt formatCode=\"General\" sourceLinked=\"0\"/><c:tickLblPos val=\"nextTo\"/><c:crossAx val=\"111111111\"/><c:crosses val=\"autoZero\"/><c:crossBetween val=\"between\"/></c:valAx>"
        val titulo = if (g.titulo.isNotEmpty())
            "<c:title><c:tx><c:rich><a:bodyPr/><a:p><a:r><a:t>${escaparXml(g.titulo)}</a:t></a:r></a:p></c:rich></c:tx><c:overlay val=\"0\"/></c:title><c:autoTitleDeleted val=\"0\"/>"
        else "<c:autoTitleDeleted val=\"1\"/>"
        return "$XML<c:chartSpace xmlns:c=\"http://schemas.openxmlformats.org/drawingml/2006/chart\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><c:roundedCorners val=\"0\"/><c:chart>$titulo<c:plotArea><c:layout/>$tipo$eixosXml</c:plotArea><c:legend><c:legendPos val=\"b\"/><c:overlay val=\"0\"/></c:legend><c:plotVisOnly val=\"1\"/></c:chart></c:chartSpace>"
    }

    fun paraDocx(doc: DocumentoEditavel): PartesDoDocx {
        val arquivos = LinkedHashMap<String, String>()
        val imagens = mutableListOf<Pair<String, String>>()
        val rels = mutableListOf(
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>",
            "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering\" Target=\"numbering.xml\"/>",
            "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings\" Target=\"settings.xml\"/>",
        )
        val tipos = mutableListOf<String>()
        var proximaRel = 4
        var proximoDesenho = 1
        var proximoGrafico = 1
        val midiasUsadas = HashMap<String, String>()
        val numIds = mutableListOf<Int>()
        var numerada = 0
        var anterior = false
        for (b in doc.blocos) {
            val esta = b is Paragrafo && b.lista == "numerada"
            if (esta && !anterior) numerada++
            numIds += if (esta) numerada + 1 else 0
            anterior = esta
        }
        val (largura, altura) = tamanhoDaPagina(doc.pagina)
        val util = largura - doc.pagina.margens.esquerda - doc.pagina.margens.direita
        val corpo = StringBuilder()
        doc.blocos.forEachIndexed { i, b ->
            when (b) {
                is Paragrafo -> {
                    val pr = StringBuilder()
                    ESTILO_DOCX[b.estilo]?.let { pr.append("<w:pStyle w:val=\"$it\"/>") } ?: run { if (b.lista != null) pr.append("<w:pStyle w:val=\"ListParagraph\"/>") }
                    if (b.lista != null) pr.append("<w:numPr><w:ilvl w:val=\"${b.nivel}\"/><w:numId w:val=\"${if (b.lista == "numerada") numIds[i] else 1}\"/></w:numPr>")
                    else if (b.nivel != 0) pr.append("<w:ind w:left=\"${twip(10.0 * b.nivel)}\"/>")
                    if (b.alinhamento != "esquerda") pr.append("<w:jc w:val=\"${JC[b.alinhamento]}\"/>")
                    corpo.append("<w:p>${if (pr.isNotEmpty()) "<w:pPr>$pr</w:pPr>" else ""}${runsDocx(b.trechos)}</w:p>")
                }
                is Imagem -> {
                    val rel = midiasUsadas.getOrPut(b.midia) {
                        val midia = doc.midias.getValue(b.midia)
                        val caminho = "media/${b.midia}.${EXTENSAO[midia.tipo]}"
                        val novo = "rId${proximaRel++}"
                        rels += "<Relationship Id=\"$novo\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"$caminho\"/>"
                        imagens += "word/$caminho" to b.midia
                        novo
                    }
                    val id = proximoDesenho++
                    val grafico = "<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"Imagem $id\"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed=\"$rel\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"${emu(b.largura)}\" cy=\"${emu(b.altura)}\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData>"
                    corpo.append("<w:p><w:pPr><w:jc w:val=\"${JC[b.alinhamento]}\"/></w:pPr>${desenhoInline(id, b.largura, b.altura, grafico)}</w:p>")
                    if (b.legenda.isNotEmpty()) corpo.append("<w:p><w:pPr><w:pStyle w:val=\"Caption\"/><w:jc w:val=\"${JC[b.alinhamento]}\"/></w:pPr>${runsDocx(listOf(Trecho(b.legenda)))}</w:p>")
                }
                is Tabela -> {
                    val colunas = b.celulas[0].size
                    val coluna = twip(util) / colunas
                    corpo.append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"${coluna * colunas}\" w:type=\"dxa\"/><w:tblLook w:val=\"04A0\" w:firstRow=\"1\" w:lastRow=\"0\" w:firstColumn=\"0\" w:lastColumn=\"0\" w:noHBand=\"0\" w:noVBand=\"1\"/></w:tblPr><w:tblGrid>")
                    repeat(colunas) { corpo.append("<w:gridCol w:w=\"$coluna\"/>") }
                    corpo.append("</w:tblGrid>")
                    b.celulas.forEachIndexed { l, linha ->
                        val cabecalho = b.cabecalho && l == 0
                        corpo.append("<w:tr>${if (cabecalho) "<w:trPr><w:tblHeader/></w:trPr>" else ""}")
                        for (c in linha) {
                            corpo.append("<w:tc><w:tcPr><w:tcW w:w=\"$coluna\" w:type=\"dxa\"/>${if (cabecalho) "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F3F4F6\"/>" else ""}</w:tcPr><w:p>${if (c.isNotEmpty()) runsDocx(listOf(Trecho(c, negrito = cabecalho))) else ""}</w:p></w:tc>")
                        }
                        corpo.append("</w:tr>")
                    }
                    corpo.append("</w:tbl>")
                }
                is Forma -> {
                    val id = proximoDesenho++
                    val alturaDaForma = if (b.forma == "linha") max(b.altura, 0.5) else b.altura
                    val preenchimento = if (b.preenchimento != null && b.forma != "linha") "<a:solidFill><a:srgbClr val=\"${b.preenchimento.substring(1)}\"/></a:solidFill>" else "<a:noFill/>"
                    val contorno = if (b.espessura > 0) "<a:ln w=\"${arred(b.espessura * 12700)}\"><a:solidFill><a:srgbClr val=\"${b.contorno.substring(1)}\"/></a:solidFill></a:ln>" else "<a:ln><a:noFill/></a:ln>"
                    val grafico = "<a:graphicData uri=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\"><wps:wsp><wps:cNvSpPr/><wps:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"${emu(b.largura)}\" cy=\"${emu(alturaDaForma)}\"/></a:xfrm><a:prstGeom prst=\"${GEOMETRIA_DOCX[b.forma]}\"><a:avLst/></a:prstGeom>$preenchimento$contorno</wps:spPr><wps:bodyPr/></wps:wsp></a:graphicData>"
                    corpo.append("<w:p><w:pPr><w:jc w:val=\"${JC[b.alinhamento]}\"/></w:pPr><mc:AlternateContent><mc:Choice Requires=\"wps\">${desenhoInline(id, b.largura, alturaDaForma, grafico)}</mc:Choice></mc:AlternateContent></w:p>")
                }
                is Grafico -> {
                    val id = proximoDesenho++
                    val n = proximoGrafico++
                    val rel = "rId${proximaRel++}"
                    rels += "<Relationship Id=\"$rel\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart\" Target=\"charts/chart$n.xml\"/>"
                    tipos += "<Override PartName=\"/word/charts/chart$n.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.drawingml.chart+xml\"/>"
                    arquivos["word/charts/chart$n.xml"] = graficoDocx(b)
                    val grafico = "<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/chart\"><c:chart r:id=\"$rel\"/></a:graphicData>"
                    corpo.append("<w:p><w:pPr><w:jc w:val=\"${JC[b.alinhamento]}\"/></w:pPr>${desenhoInline(id, b.largura, b.altura, grafico)}</w:p>")
                }
                is Quebra -> corpo.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
                is Divisor -> corpo.append("<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"6B7280\"/></w:pBdr></w:pPr></w:p>")
            }
        }
        val referencias = StringBuilder()
        val relCabecalho = "rId${proximaRel++}"
        val relRodape = "rId${proximaRel++}"
        if (doc.cabecalho.texto.isNotEmpty()) {
            rels += "<Relationship Id=\"$relCabecalho\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/header\" Target=\"header1.xml\"/>"
            tipos += "<Override PartName=\"/word/header1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml\"/>"
            arquivos["word/header1.xml"] = "$XML<w:hdr $NS_DOC><w:p><w:pPr><w:pStyle w:val=\"Header\"/><w:jc w:val=\"${JC[doc.cabecalho.alinhamento]}\"/></w:pPr>${runsDocx(listOf(Trecho(doc.cabecalho.texto)))}</w:p></w:hdr>"
            referencias.append("<w:headerReference w:type=\"default\" r:id=\"$relCabecalho\"/>")
        }
        if (doc.rodape.texto.isNotEmpty() || doc.rodape.numeroDePagina) {
            rels += "<Relationship Id=\"$relRodape\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer\" Target=\"footer1.xml\"/>"
            tipos += "<Override PartName=\"/word/footer1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml\"/>"
            val conteudo = StringBuilder()
            if (doc.rodape.texto.isNotEmpty()) conteudo.append(runsDocx(listOf(Trecho(doc.rodape.texto))))
            if (doc.rodape.texto.isNotEmpty() && doc.rodape.numeroDePagina) conteudo.append(runsDocx(listOf(Trecho(" · "))))
            if (doc.rodape.numeroDePagina) {
                conteudo.append(runsDocx(listOf(Trecho("Página "))))
                    .append("<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple>")
                    .append(runsDocx(listOf(Trecho(" de "))))
                    .append("<w:fldSimple w:instr=\" NUMPAGES \"><w:r><w:t>1</w:t></w:r></w:fldSimple>")
            }
            arquivos["word/footer1.xml"] = "$XML<w:ftr $NS_DOC><w:p><w:pPr><w:pStyle w:val=\"Footer\"/><w:jc w:val=\"${JC[doc.rodape.alinhamento]}\"/></w:pPr>$conteudo</w:p></w:ftr>"
            referencias.append("<w:footerReference w:type=\"default\" r:id=\"$relRodape\"/>")
        }
        val m = doc.pagina.margens
        val orientacao = if (doc.pagina.orientacao == "paisagem") " w:orient=\"landscape\"" else ""
        corpo.append("<w:sectPr>$referencias<w:pgSz w:w=\"${twip(largura)}\" w:h=\"${twip(altura)}\"$orientacao/><w:pgMar w:top=\"${twip(m.topo)}\" w:right=\"${twip(m.direita)}\" w:bottom=\"${twip(m.baixo)}\" w:left=\"${twip(m.esquerda)}\" w:header=\"567\" w:footer=\"567\" w:gutter=\"0\"/></w:sectPr>")
        arquivos["word/document.xml"] = "$XML<w:document $NS_DOC><w:body>$corpo</w:body></w:document>"

        val fonte = escaparXml(doc.estilo.fonte)
        val tamanho = arred(doc.estilo.tamanho * 2)
        val linha = arred(240 * doc.estilo.entrelinhas)
        fun titulo(id: String, nome: String, sz: Int, extra: String) =
            "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"$nome\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/>$extra</w:pPr><w:rPr><w:b/><w:sz w:val=\"$sz\"/><w:szCs w:val=\"$sz\"/></w:rPr></w:style>"
        arquivos["word/styles.xml"] = "$XML<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"$fonte\" w:hAnsi=\"$fonte\" w:cs=\"$fonte\" w:eastAsia=\"$fonte\"/><w:sz w:val=\"$tamanho\"/><w:szCs w:val=\"$tamanho\"/><w:lang w:val=\"pt-BR\"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after=\"120\" w:line=\"$linha\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            titulo("Heading1", "heading 1", 40, "<w:outlineLvl w:val=\"0\"/>") + titulo("Heading2", "heading 2", 32, "<w:outlineLvl w:val=\"1\"/>") + titulo("Heading3", "heading 3", 26, "<w:outlineLvl w:val=\"2\"/>") +
            "<w:style w:type=\"paragraph\" w:styleId=\"Quote\"><w:name w:val=\"Quote\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/><w:pPr><w:ind w:left=\"567\"/></w:pPr><w:rPr><w:i/><w:color w:val=\"374151\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Caption\"><w:name w:val=\"caption\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/><w:rPr><w:i/><w:color w:val=\"4B5563\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/><w:pPr><w:spacing w:after=\"60\"/></w:pPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Header\"><w:name w:val=\"header\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:color w:val=\"4B5563\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Footer\"><w:name w:val=\"footer\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:color w:val=\"4B5563\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr></w:style>" +
            "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:tblPr><w:tblBorders><w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/><w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/><w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/><w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/><w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"6B7280\"/></w:tblBorders><w:tblCellMar><w:left w:w=\"80\" w:type=\"dxa\"/><w:right w:w=\"80\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style></w:styles>"

        fun niveis(formato: String, textos: List<String>) = textos.mapIndexed { n, t ->
            "<w:lvl w:ilvl=\"$n\"><w:start w:val=\"1\"/><w:numFmt w:val=\"$formato\"/><w:lvlText w:val=\"$t\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"${360 + 360 * (n + 1)}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
        }.joinToString("")
        val numeracaoXml = StringBuilder("$XML<w:numbering xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">")
            .append("<w:abstractNum w:abstractNumId=\"0\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${niveis("bullet", listOf("•", "◦", "▪", "•", "◦"))}</w:abstractNum>")
            .append("<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${niveis("decimal", listOf("%1.", "%2.", "%3.", "%4.", "%5."))}</w:abstractNum>")
            .append("<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>")
        for (n in 1..max(1, numerada)) numeracaoXml.append("<w:num w:numId=\"${n + 1}\"><w:abstractNumId w:val=\"1\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride></w:num>")
        arquivos["word/numbering.xml"] = numeracaoXml.append("</w:numbering>").toString()
        arquivos["word/settings.xml"] = "$XML<w:settings xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:defaultTabStop w:val=\"709\"/><w:characterSpacingControl w:val=\"doNotCompress\"/><w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"15\"/></w:compat></w:settings>"
        arquivos["word/_rels/document.xml.rels"] = "$XML<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">${rels.joinToString("")}</Relationships>"
        arquivos["docProps/core.xml"] = "$XML<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>${escaparXml(doc.titulo)}</dc:title><dc:creator>Smells Like Tech Converter</dc:creator></cp:coreProperties>"
        arquivos["_rels/.rels"] = "$XML<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/><Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/><Relationship Id=\"rId3\" Type=\"https://smellsliketech.com.br/2026/relationships/documento\" Target=\"$PARTE_DO_EDITOR\"/></Relationships>"
        arquivos["[Content_Types].xml"] = "$XML<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Default Extension=\"png\" ContentType=\"image/png\"/><Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/><Default Extension=\"gif\" ContentType=\"image/gif\"/><Default Extension=\"json\" ContentType=\"application/json\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/><Override PartName=\"/word/numbering.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/><Override PartName=\"/word/settings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml\"/><Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
            "${tipos.joinToString("")}</Types>"
        return PartesDoDocx(arquivos, imagens)
    }

    // ------------------------------------------------------------ JSON do documento

    fun paraJson(doc: DocumentoEditavel): JSONObject {
        fun trecho(t: Trecho) = JSONObject().apply {
            put("texto", t.texto)
            if (t.negrito) put("negrito", true)
            if (t.italico) put("italico", true)
            if (t.sublinhado) put("sublinhado", true)
            if (t.tachado) put("tachado", true)
            t.fonte?.let { put("fonte", it) }
            t.tamanho?.let { put("tamanho", it) }
            t.cor?.let { put("cor", it) }
            t.realce?.let { put("realce", it) }
        }
        val blocos = JSONArray()
        for (b in doc.blocos) blocos.put(JSONObject().apply {
            put("id", b.id)
            when (b) {
                is Paragrafo -> {
                    put("tipo", "paragrafo"); put("estilo", b.estilo); put("alinhamento", b.alinhamento)
                    put("lista", b.lista ?: JSONObject.NULL); put("nivel", b.nivel)
                    put("trechos", JSONArray().apply { b.trechos.forEach { put(trecho(it)) } })
                }
                is Imagem -> { put("tipo", "imagem"); put("midia", b.midia); put("largura", b.largura); put("altura", b.altura); put("alinhamento", b.alinhamento); put("legenda", b.legenda) }
                is Tabela -> { put("tipo", "tabela"); put("celulas", JSONArray().apply { b.celulas.forEach { put(JSONArray(it)) } }); put("cabecalho", b.cabecalho) }
                is Forma -> { put("tipo", "forma"); put("forma", b.forma); put("largura", b.largura); put("altura", b.altura); put("preenchimento", b.preenchimento ?: JSONObject.NULL); put("contorno", b.contorno); put("espessura", b.espessura); put("alinhamento", b.alinhamento) }
                is Grafico -> {
                    put("tipo", "grafico"); put("grafico", b.grafico); put("titulo", b.titulo); put("rotulos", JSONArray(b.rotulos))
                    put("series", JSONArray().apply { b.series.forEach { s -> put(JSONObject().put("nome", s.nome).put("valores", JSONArray(s.valores))) } })
                    put("largura", b.largura); put("altura", b.altura); put("alinhamento", b.alinhamento)
                }
                is Quebra -> put("tipo", "quebra")
                is Divisor -> put("tipo", "divisor")
            }
        })
        return JSONObject()
            .put("formato", FORMATO).put("versao", VERSAO).put("titulo", doc.titulo)
            .put("pagina", JSONObject().put("tamanho", doc.pagina.tamanho).put("orientacao", doc.pagina.orientacao)
                .put("margens", JSONObject().put("topo", doc.pagina.margens.topo).put("direita", doc.pagina.margens.direita)
                    .put("baixo", doc.pagina.margens.baixo).put("esquerda", doc.pagina.margens.esquerda)))
            .put("estilo", JSONObject().put("fonte", doc.estilo.fonte).put("tamanho", doc.estilo.tamanho).put("entrelinhas", doc.estilo.entrelinhas))
            .put("cabecalho", JSONObject().put("texto", doc.cabecalho.texto).put("alinhamento", doc.cabecalho.alinhamento))
            .put("rodape", JSONObject().put("texto", doc.rodape.texto).put("alinhamento", doc.rodape.alinhamento).put("numeroDePagina", doc.rodape.numeroDePagina))
            .put("midias", JSONObject().apply { doc.midias.forEach { (id, m) -> put(id, JSONObject().put("tipo", m.tipo).put("dados", m.dados)) } })
            .put("blocos", blocos)
    }
}

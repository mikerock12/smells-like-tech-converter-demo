package br.com.smellsliketech.converter.figurinhas

import br.com.smellsliketech.converter.conversao.Repeticoes
import br.com.smellsliketech.converter.estudio.Efeitos
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * O que é preciso para reabrir uma figurinha no editor: as camadas, cada [Edicao], o trecho, a
 * taxa de quadros e os arquivos de mídia (imagem em PNG, GIF como veio, vídeo como um trecho
 * leve). Fica ao lado do pacote, em `projetos/<NN>/`, e o [ProvedorDeFigurinhas] nunca o
 * entrega ao WhatsApp. Figurinhas de antes desta versão não têm projeto: não dá para reabrir.
 */
data class ProjetoSalvo(
    val animada: Boolean,
    val quadrosPorSegundo: Int,
    val inicio: Double,
    val fim: Double,
    val corDeFundo: Int,
    val corFinalDoFundo: Int?,
    val emojis: List<String>,
    val principal: CamadaSalva,
    val camadas: List<CamadaSalva>,
    val duracao: Double? = null,
    val repeticoes: Int = 0,
    /** O som da figurinha (versão 6), com o original privado para reeditar. */
    val som: SomDaFigurinha? = null,
)

/** `arquivo` e `mascara` são nomes dentro da pasta do projeto; texto não tem arquivo. */
data class CamadaSalva(
    val id: String,
    val nome: String,
    val tipo: TipoDaOrigem?,
    val arquivo: String?,
    val mascara: String?,
    val edicao: Edicao,
    val visivel: Boolean = true,
    val ordem: Int = 0,
    val texto: Boolean = false,
    val inicio: Double = 0.0,
    val fim: Double? = null,
    val falas: List<FalaDaFigurinha> = emptyList(),
    val fonteDasFalas: String? = null,
)

object Projetos {
    const val ARQUIVO = "projeto.json"
    /** 4: texto como objeto (textura justa), disposição do texto e recorte. 5: efeitos animados. 6: som. 7: legendas e dublagem. */
    private const val VERSAO = 7

    fun gravar(pasta: File, projeto: ProjetoSalvo) {
        val objeto = JSONObject()
            .put("versao", VERSAO)
            .put("animada", projeto.animada)
            .put("quadrosPorSegundo", projeto.quadrosPorSegundo)
            .put("inicio", projeto.inicio)
            .put("fim", projeto.fim)
            .put("duracao", projeto.duracao ?: JSONObject.NULL)
            .put("repeticoes", projeto.repeticoes)
            .put("corDeFundo", projeto.corDeFundo)
            .put("corFinalDoFundo", projeto.corFinalDoFundo ?: JSONObject.NULL)
            .put("emojis", JSONArray(projeto.emojis))
            .put("principal", camadaParaJson(projeto.principal))
            .put("camadas", JSONArray(projeto.camadas.map(::camadaParaJson)))
            .put("som", projeto.som?.let(::somParaJson) ?: JSONObject.NULL)
        File(pasta, ARQUIVO).writeText(objeto.toString())
    }

    fun ler(pasta: File): ProjetoSalvo? {
        val arquivo = File(pasta, ARQUIVO).takeIf { it.isFile } ?: return null
        return runCatching {
            val o = JSONObject(arquivo.readText())
            val emojis = o.getJSONArray("emojis")
            val camadas = o.getJSONArray("camadas")
            val versao = o.optInt("versao", 1)
            ProjetoSalvo(
                animada = o.getBoolean("animada"),
                quadrosPorSegundo = o.optInt("quadrosPorSegundo", Regras.QUADROS_POR_SEGUNDO_PADRAO).takeIf { it in Regras.QUADROS_POR_SEGUNDO }
                    ?: Regras.QUADROS_POR_SEGUNDO_PADRAO,
                inicio = o.getDouble("inicio"),
                fim = o.getDouble("fim"),
                duracao = o.optDouble("duracao", Double.NaN).takeIf { it.isFinite() && it in 0.2..10.0 },
                repeticoes = o.optInt("repeticoes", 0).takeIf { it in Repeticoes.TODAS } ?: 0,
                corDeFundo = o.getInt("corDeFundo"),
                corFinalDoFundo = if (o.isNull("corFinalDoFundo")) null else o.getInt("corFinalDoFundo"),
                emojis = (0 until emojis.length()).map { emojis.getString(it) },
                principal = camadaDeJson(o.getJSONObject("principal")),
                camadas = (0 until camadas.length()).map { camadaDeJson(camadas.getJSONObject(it)) }
                    .map { if (versao < 4 && it.texto) it.copy(edicao = textoAntigoComoObjeto(it.edicao)) else it },
                som = o.optJSONObject("som")?.let(::somDeJson)?.takeIf { s -> nomeDoSomValido(s.arquivoOriginal) && File(pasta, s.arquivoOriginal).isFile && (!s.doVideo || s.camada != null) },
            ).takeIf { projeto -> (listOf(projeto.principal) + projeto.camadas).all { camada -> arquivosExistem(pasta, camada) } }
        }.getOrNull()
    }

    private fun arquivosExistem(pasta: File, camada: CamadaSalva): Boolean =
        listOfNotNull(camada.arquivo, camada.mascara).all { nome -> nomeValido(nome) && File(pasta, nome).isFile } &&
            (camada.texto || camada.arquivo != null)

    /** O áudio bruto do som da figurinha: nome simples, formatos que o FFmpeg do app lê. */
    fun nomeDoSomValido(nome: String) = Regex("som-[a-z0-9-]{1,36}\\.(m4a|ogg|oga|opus|mp3|wav|aac|flac)").matches(nome)

    private fun somParaJson(s: SomDaFigurinha): JSONObject = JSONObject()
        .put("origem", s.origem.name)
        .put("arquivo", s.arquivoOriginal)
        .put("inicio", s.inicio)
        .put("duracao", s.duracao)
        .put("credito", s.credito ?: JSONObject.NULL)
        .put("camada", s.camada ?: JSONObject.NULL)
        .put("desde", s.desde)
        .put("efeitos", JSONObject()
            .put("reduzirRuido", s.efeitos.reduzirRuido).put("tom", s.efeitos.tom).put("velocidade", s.efeitos.velocidade)
            .put("timbre", s.efeitos.timbre.name).put("reverb", s.efeitos.reverb).put("eco", s.efeitos.eco)
            .put("tremolo", s.efeitos.tremolo).put("robotico", s.efeitos.robotico).put("volume", s.efeitos.volume))

    private fun somDeJson(o: JSONObject): SomDaFigurinha? = runCatching {
        val e = o.optJSONObject("efeitos") ?: JSONObject()
        SomDaFigurinha(
            origem = SomDaFigurinha.Origem.valueOf(o.getString("origem")),
            arquivoOriginal = o.getString("arquivo"),
            inicio = o.optDouble("inicio", 0.0),
            duracao = o.optDouble("duracao", SomDaFigurinha.DURACAO_PADRAO),
            credito = if (o.isNull("credito")) null else o.optString("credito"),
            camada = if (o.isNull("camada")) null else o.optString("camada").takeIf { it.isNotBlank() && it.length <= 64 },
            desde = o.optDouble("desde", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
            efeitos = EfeitosDoSom(
                reduzirRuido = e.optBoolean("reduzirRuido"), tom = e.optDouble("tom", 0.0), velocidade = e.optDouble("velocidade", 1.0),
                timbre = runCatching { Timbre.valueOf(e.optString("timbre", "NORMAL")) }.getOrDefault(Timbre.NORMAL),
                reverb = e.optDouble("reverb", 0.0), eco = e.optDouble("eco", 0.0), tremolo = e.optDouble("tremolo", 0.0),
                robotico = e.optBoolean("robotico"), volume = e.optDouble("volume", 1.0),
            ).normalizado(),
        )
    }.getOrNull()

    /** Só nomes simples dentro da pasta do projeto: nada de `..` nem caminhos. */
    fun nomeValido(nome: String) = Regex("[a-z0-9-]{1,40}\\.(png|gif|mp4)").matches(nome)

    private fun camadaParaJson(c: CamadaSalva): JSONObject = JSONObject()
        .put("id", c.id)
        .put("nome", c.nome)
        .put("tipo", c.tipo?.name ?: JSONObject.NULL)
        .put("arquivo", c.arquivo ?: JSONObject.NULL)
        .put("mascara", c.mascara ?: JSONObject.NULL)
        .put("edicao", edicaoParaJson(c.edicao))
        .put("visivel", c.visivel)
        .put("ordem", c.ordem)
        .put("texto", c.texto)
        .put("inicio", c.inicio)
        .put("fim", c.fim ?: JSONObject.NULL)
        .put("falas", JSONArray(c.falas.map { JSONObject().put("inicio", it.inicio).put("fim", it.fim).put("texto", it.texto) }))
        .put("fonteDasFalas", c.fonteDasFalas ?: JSONObject.NULL)

    private fun camadaDeJson(o: JSONObject) = CamadaSalva(
        id = o.getString("id"),
        nome = o.optString("nome"),
        tipo = if (o.isNull("tipo")) null else TipoDaOrigem.valueOf(o.getString("tipo")),
        arquivo = if (o.isNull("arquivo")) null else o.getString("arquivo"),
        mascara = if (o.isNull("mascara")) null else o.getString("mascara"),
        edicao = edicaoDeJson(o.getJSONObject("edicao")),
        visivel = o.optBoolean("visivel", true),
        ordem = o.optInt("ordem"),
        texto = o.optBoolean("texto"),
        inicio = o.optDouble("inicio", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
        fim = o.optDouble("fim", Double.NaN).takeIf { it.isFinite() && it > o.optDouble("inicio", 0.0) },
        falas = if (o.optBoolean("texto")) o.optJSONArray("falas")?.let(::falasDeJson).orEmpty() else emptyList(),
        fonteDasFalas = if (o.isNull("fonteDasFalas")) null else o.optString("fonteDasFalas").takeIf { it.isNotBlank() && it.length <= 64 },
    )

    private fun falasDeJson(lista: JSONArray) = (0 until minOf(lista.length(), LegendaDaFigurinha.MAX_FALAS)).mapNotNull { i ->
        val f = lista.optJSONObject(i) ?: return@mapNotNull null
        val inicio = f.optDouble("inicio", Double.NaN)
        val fim = f.optDouble("fim", Double.NaN)
        FalaDaFigurinha(inicio, fim, f.optString("texto").take(LegendaDaFigurinha.MAX_LETRAS)).takeIf { inicio.isFinite() && fim.isFinite() && fim > inicio }
    }

    fun edicaoParaJson(e: Edicao): JSONObject = JSONObject()
        .put("zoom", e.zoom.toDouble())
        .put("deslocamentoX", e.deslocamentoX.toDouble())
        .put("deslocamentoY", e.deslocamentoY.toDouble())
        .put("giro", e.giro)
        .put("inclinacaoX", e.inclinacaoX.toDouble())
        .put("inclinacaoY", e.inclinacaoY.toDouble())
        .put("opacidade", e.opacidade.toDouble())
        .put("mescla", e.mescla.name)
        .put("espelharHorizontal", e.espelharHorizontal)
        .put("espelharVertical", e.espelharVertical)
        .put("corDeFundo", e.corDeFundo)
        .put("removerFundo", e.removerFundo)
        .put("filtro", e.filtro.name)
        .put("brilho", e.brilho.toDouble())
        .put("contraste", e.contraste.toDouble())
        .put("saturacao", e.saturacao.toDouble())
        .put("texto", e.texto)
        .put("fonte", e.fonte.name)
        .put("corDoTexto", e.corDoTexto)
        .put("corDoContornoDoTexto", e.corDoContornoDoTexto)
        .put("tamanhoDoTexto", e.tamanhoDoTexto.toDouble())
        .put("posicaoDoTexto", e.posicaoDoTexto.name)
        .put("contorno", e.contorno)
        .put("corDoContorno", e.corDoContorno)
        .put("larguraDoContorno", e.larguraDoContorno.toDouble())
        .put("disposicaoDoTexto", e.disposicaoDoTexto.name)
        .put("recorte", e.recorte?.let { r -> JSONObject().put("forma", r.forma.name).put("pontos", JSONArray(r.pontos.map { it.toDouble() })) } ?: JSONObject.NULL)
        .put("efeitoEntrada", e.efeitoEntrada)
        .put("duracaoEntrada", e.duracaoEntrada.toDouble())
        .put("efeitoSaida", e.efeitoSaida)
        .put("duracaoSaida", e.duracaoSaida.toDouble())
        .put("efeitoContinuo", e.efeitoContinuo)

    /** Campo ausente ou desconhecido volta ao padrão: um projeto antigo continua abrindo. */
    fun edicaoDeJson(o: JSONObject): Edicao {
        val p = Edicao()
        fun f(nome: String, padrao: Float) = o.optDouble(nome, padrao.toDouble()).toFloat()
        fun efeito(nome: String, lista: List<Pair<String, String>>) = o.optString(nome).takeIf { id -> lista.any { it.first == id } } ?: "nenhum"
        fun duracao(nome: String, padrao: Float) = f(nome, padrao).takeIf { it.isFinite() }?.coerceIn(.1f, 10f) ?: padrao
        return Edicao(
            zoom = f("zoom", p.zoom),
            deslocamentoX = f("deslocamentoX", p.deslocamentoX),
            deslocamentoY = f("deslocamentoY", p.deslocamentoY),
            giro = o.optInt("giro", p.giro),
            inclinacaoX = f("inclinacaoX", p.inclinacaoX),
            inclinacaoY = f("inclinacaoY", p.inclinacaoY),
            opacidade = f("opacidade", p.opacidade),
            mescla = Mescla.entries.firstOrNull { it.name == o.optString("mescla") } ?: p.mescla,
            espelharHorizontal = o.optBoolean("espelharHorizontal", p.espelharHorizontal),
            espelharVertical = o.optBoolean("espelharVertical", p.espelharVertical),
            corDeFundo = o.optInt("corDeFundo", p.corDeFundo),
            removerFundo = o.optBoolean("removerFundo", p.removerFundo),
            filtro = Filtro.entries.firstOrNull { it.name == o.optString("filtro") } ?: p.filtro,
            brilho = f("brilho", p.brilho),
            contraste = f("contraste", p.contraste),
            saturacao = f("saturacao", p.saturacao),
            texto = o.optString("texto", p.texto),
            fonte = Fonte.entries.firstOrNull { it.name == o.optString("fonte") } ?: p.fonte,
            corDoTexto = o.optInt("corDoTexto", p.corDoTexto),
            corDoContornoDoTexto = o.optInt("corDoContornoDoTexto", p.corDoContornoDoTexto),
            tamanhoDoTexto = f("tamanhoDoTexto", p.tamanhoDoTexto),
            posicaoDoTexto = PosicaoDoTexto.entries.firstOrNull { it.name == o.optString("posicaoDoTexto") } ?: p.posicaoDoTexto,
            contorno = o.optBoolean("contorno", p.contorno),
            corDoContorno = o.optInt("corDoContorno", p.corDoContorno),
            larguraDoContorno = f("larguraDoContorno", p.larguraDoContorno),
            disposicaoDoTexto = DisposicaoDoTexto.entries.firstOrNull { it.name == o.optString("disposicaoDoTexto") } ?: p.disposicaoDoTexto,
            recorte = o.optJSONObject("recorte")?.let { r ->
                val forma = FormaDoRecorte.entries.firstOrNull { it.name == r.optString("forma") } ?: return@let null
                val pontos = r.optJSONArray("pontos") ?: return@let null
                Recorte(forma, (0 until pontos.length()).map { pontos.optDouble(it, 0.0).toFloat() }).takeIf { it.valido }
            },
            efeitoEntrada = efeito("efeitoEntrada", Efeitos.ENTRADAS),
            duracaoEntrada = duracao("duracaoEntrada", p.duracaoEntrada),
            efeitoSaida = efeito("efeitoSaida", Efeitos.SAIDAS),
            duracaoSaida = duracao("duracaoSaida", p.duracaoSaida),
            efeitoContinuo = efeito("efeitoContinuo", Efeitos.CONTINUOS),
        )
    }

    /**
     * Até a versão 3 o texto de uma camada era desenhado num quadro de 512 na altura de
     * [PosicaoDoTexto] (o topo em `y`), e o zoom e o deslocamento moviam o quadro inteiro. Agora o
     * texto é um objeto centrado no próprio deslocamento: leva o centro do texto para onde ele
     * aparecia (uma linha de altura ≈ 1,25 × o tamanho da letra).
     */
    fun textoAntigoComoObjeto(e: Edicao): Edicao {
        val altura = e.tamanhoDoTexto * 1.25f
        val topo = (Regras.LADO * e.posicaoDoTexto.y).coerceAtMost(Regras.LADO - altura - 8f).coerceAtLeast(8f)
        val centro = (topo + altura / 2) / Regras.LADO
        return e.copy(deslocamentoY = e.deslocamentoY + (centro - 0.5f) * e.zoom)
    }
}

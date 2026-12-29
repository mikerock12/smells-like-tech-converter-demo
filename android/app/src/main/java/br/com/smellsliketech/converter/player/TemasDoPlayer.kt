package br.com.smellsliketech.converter.player

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Temas isolados do SLT Player (§15 / P10.1), com os mesmos 6 presets da web e do Windows.
 * Nunca altera o tema global do Converter.
 */
internal enum class PresetDeTemaDoPlayer(val id: String, val rotulo: String) {
    SLT_CLASSIC("slt-classic", "SLT Classic"),
    OBSIDIAN("obsidian", "Obsidian"),
    CINEMA("cinema", "Cinema"),
    LIGHT("light", "Light"),
    HIGH_CONTRAST("high-contrast", "High Contrast"),
    CUSTOM("custom", "Custom");

    companion object {
        fun porId(id: String?): PresetDeTemaDoPlayer =
            entries.firstOrNull { it.id == id } ?: SLT_CLASSIC
    }
}

internal data class ConfigTemaDoPlayer(
    val versao: Int = 1,
    val preset: PresetDeTemaDoPlayer = PresetDeTemaDoPlayer.SLT_CLASSIC,
    val acento: String = "#ffad56",
    val fundo: String = "#18181f",
    val estiloDeBorda: String = "rounded",
    val raio: Int = 12,
    val densidade: String = "normal",
    val opacidade: Float = 0.96f,
    val tamanhoDosControles: String = "medium",
)

internal data class PaletaDoPlayer(
    val fundo: String,
    val superficie: String,
    val texto: String,
    val borda: String,
    val acento: String,
    val textoSobreAcento: String,
    val raioDp: Int,
    val espacamentoDp: Int,
    val alturaMinimaControleDp: Int,
    val claro: Boolean,
    val altoContraste: Boolean,
)

internal object TemasDoPlayer {
    private const val ARQUIVO_PREFS = "player-tema"
    private const val CHAVE_JSON = "tema-v1"
    private val HEX_COR = Regex("^#[0-9a-fA-F]{6}$")

    private val padroes = mapOf(
        PresetDeTemaDoPlayer.SLT_CLASSIC to ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.SLT_CLASSIC, acento = "#ffad56", fundo = "#18181f",
            estiloDeBorda = "rounded", raio = 12, densidade = "normal", opacidade = 0.96f, tamanhoDosControles = "medium",
        ),
        PresetDeTemaDoPlayer.OBSIDIAN to ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.OBSIDIAN, acento = "#fb923c", fundo = "#0c0c10",
            estiloDeBorda = "rounded", raio = 10, densidade = "normal", opacidade = 0.96f, tamanhoDosControles = "medium",
        ),
        PresetDeTemaDoPlayer.CINEMA to ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.CINEMA, acento = "#f59e0b", fundo = "#050507",
            estiloDeBorda = "straight", raio = 4, densidade = "compact", opacidade = 0.86f, tamanhoDosControles = "medium",
        ),
        PresetDeTemaDoPlayer.LIGHT to ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.LIGHT, acento = "#b45309", fundo = "#f6f6f8",
            estiloDeBorda = "rounded", raio = 12, densidade = "normal", opacidade = 1f, tamanhoDosControles = "medium",
        ),
        PresetDeTemaDoPlayer.HIGH_CONTRAST to ConfigTemaDoPlayer(
            preset = PresetDeTemaDoPlayer.HIGH_CONTRAST, acento = "#ffff00", fundo = "#000000",
            estiloDeBorda = "straight", raio = 0, densidade = "comfortable", opacidade = 1f, tamanhoDosControles = "large",
        ),
    )

    val padrao: ConfigTemaDoPlayer get() = padroes.getValue(PresetDeTemaDoPlayer.SLT_CLASSIC)

    fun doPreset(preset: PresetDeTemaDoPlayer, atual: ConfigTemaDoPlayer = padrao): ConfigTemaDoPlayer =
        if (preset == PresetDeTemaDoPlayer.CUSTOM) normalizar(atual).copy(preset = PresetDeTemaDoPlayer.CUSTOM)
        else padroes.getValue(preset)

    fun sanitizarHex(valor: String?, padraoHex: String): String {
        val limpo = valor?.trim().orEmpty()
        return if (HEX_COR.matches(limpo)) limpo.lowercase() else padraoHex
    }

    fun normalizar(entrada: ConfigTemaDoPlayer?): ConfigTemaDoPlayer {
        if (entrada == null) return padrao
        val base = if (entrada.preset == PresetDeTemaDoPlayer.CUSTOM) padrao else padroes.getValue(entrada.preset)
        val borda = if (entrada.estiloDeBorda in setOf("straight", "rounded", "soft")) entrada.estiloDeBorda else base.estiloDeBorda
        val densidade = if (entrada.densidade in setOf("compact", "normal", "comfortable")) entrada.densidade else base.densidade
        val tamanho = if (entrada.tamanhoDosControles in setOf("small", "medium", "large")) entrada.tamanhoDosControles else base.tamanhoDosControles
        val opacidade = if (entrada.opacidade.isFinite()) (entrada.opacidade.coerceIn(0.5f, 1f) * 100).roundToInt() / 100f else base.opacidade
        return ConfigTemaDoPlayer(
            versao = 1,
            preset = entrada.preset,
            acento = sanitizarHex(entrada.acento, base.acento),
            fundo = sanitizarHex(entrada.fundo, base.fundo),
            estiloDeBorda = borda,
            raio = entrada.raio.coerceIn(0, 24),
            densidade = densidade,
            opacidade = opacidade,
            tamanhoDosControles = tamanho,
        )
    }

    private fun rgb(hex: String): Triple<Int, Int, Int> {
        val seguro = sanitizarHex(hex, "#18181f")
        return Triple(
            seguro.substring(1, 3).toInt(16),
            seguro.substring(3, 5).toInt(16),
            seguro.substring(5, 7).toInt(16),
        )
    }

    private fun misturar(a: String, b: String, pesoB: Double): String {
        val (ar, ag, ab) = rgb(a)
        val (br, bg, bb) = rgb(b)
        val w = pesoB.coerceIn(0.0, 1.0)
        val r = (ar + (br - ar) * w).roundToInt().coerceIn(0, 255)
        val g = (ag + (bg - ag) * w).roundToInt().coerceIn(0, 255)
        val bl = (ab + (bb - ab) * w).roundToInt().coerceIn(0, 255)
        return "#%02x%02x%02x".format(r, g, bl)
    }

    fun luminanciaRelativa(hex: String): Double {
        val (r, g, b) = rgb(hex)
        fun canal(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * canal(r) + 0.7152 * canal(g) + 0.0722 * canal(b)
    }

    fun razaoDeContraste(corA: String, corB: String): Double {
        val l1 = luminanciaRelativa(corA)
        val l2 = luminanciaRelativa(corB)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    fun derivarPaleta(config: ConfigTemaDoPlayer): PaletaDoPlayer {
        val seguro = normalizar(config)
        val altoContraste = seguro.preset == PresetDeTemaDoPlayer.HIGH_CONTRAST
        val claro = luminanciaRelativa(seguro.fundo) > 0.42
        val texto = if (altoContraste) "#ffffff" else if (claro) "#18181f" else "#f8f7fb"
        val superficie = when {
            altoContraste -> "#000000"
            claro -> misturar(seguro.fundo, "#ffffff", 0.72)
            else -> misturar(seguro.fundo, "#ffffff", 0.08)
        }
        val borda = when {
            altoContraste -> "#ffffff"
            claro -> "#b5b5c2"
            else -> misturar(seguro.fundo, "#ffffff", 0.20)
        }
        val textoSobreAcento = if (razaoDeContraste("#120d06", seguro.acento) >= razaoDeContraste("#ffffff", seguro.acento)) {
            "#120d06"
        } else {
            "#ffffff"
        }
        val raioDp = when (seguro.estiloDeBorda) {
            "straight" -> 0
            "soft" -> min(24, max(seguro.raio, 16))
            else -> seguro.raio
        }
        val espacamento = when (seguro.densidade) {
            "compact" -> 6
            "comfortable" -> 14
            else -> 10
        }
        // Mantém alvo mínimo de toque de 48 dp para acessibilidade móvel.
        val alturaControle = when (seguro.tamanhoDosControles) {
            "large" -> 56
            else -> 48
        }
        return PaletaDoPlayer(
            fundo = seguro.fundo,
            superficie = superficie,
            texto = texto,
            borda = borda,
            acento = seguro.acento,
            textoSobreAcento = textoSobreAcento,
            raioDp = raioDp,
            espacamentoDp = espacamento,
            alturaMinimaControleDp = alturaControle,
            claro = claro,
            altoContraste = altoContraste,
        )
    }

    fun serializar(config: ConfigTemaDoPlayer): String {
        val s = normalizar(config)
        return JSONObject()
            .put("version", 1)
            .put("preset", s.preset.id)
            .put("accent", s.acento)
            .put("background", s.fundo)
            .put("borderStyle", s.estiloDeBorda)
            .put("radius", s.raio)
            .put("density", s.densidade)
            .put("opacity", s.opacidade.toDouble())
            .put("controlSize", s.tamanhoDosControles)
            .toString()
    }

    fun desserializar(json: String?): ConfigTemaDoPlayer {
        if (json.isNullOrBlank() || json.length > 4096) return padrao
        return runCatching {
            val obj = JSONObject(json)
            val preset = PresetDeTemaDoPlayer.porId(obj.optString("preset", padrao.preset.id))
            val base = if (preset == PresetDeTemaDoPlayer.CUSTOM) padrao else padroes.getValue(preset)
            normalizar(
                ConfigTemaDoPlayer(
                    versao = 1,
                    preset = preset,
                    acento = obj.optString("accent", base.acento),
                    fundo = obj.optString("background", base.fundo),
                    estiloDeBorda = obj.optString("borderStyle", base.estiloDeBorda),
                    raio = obj.optInt("radius", base.raio),
                    densidade = obj.optString("density", base.densidade),
                    opacidade = obj.optDouble("opacity", base.opacidade.toDouble()).toFloat(),
                    tamanhoDosControles = obj.optString("controlSize", base.tamanhoDosControles),
                ),
            )
        }.getOrDefault(padrao)
    }

    fun carregar(context: Context): ConfigTemaDoPlayer =
        desserializar(context.getSharedPreferences(ARQUIVO_PREFS, Context.MODE_PRIVATE).getString(CHAVE_JSON, null))

    fun salvar(context: Context, config: ConfigTemaDoPlayer): ConfigTemaDoPlayer {
        val seguro = normalizar(config)
        context.getSharedPreferences(ARQUIVO_PREFS, Context.MODE_PRIVATE)
            .edit().putString(CHAVE_JSON, serializar(seguro)).apply()
        return seguro
    }

    fun restaurar(context: Context): ConfigTemaDoPlayer {
        context.getSharedPreferences(ARQUIVO_PREFS, Context.MODE_PRIVATE)
            .edit().remove(CHAVE_JSON).apply()
        return padrao
    }

    fun cor(hex: String, alfa: Float = 1f): Color {
        val (r, g, b) = rgb(hex)
        return Color(red = r / 255f, green = g / 255f, blue = b / 255f, alpha = alfa.coerceIn(0f, 1f))
    }
}

/**
 * Mapa de atalhos de teclado físico no Android (tablets, Chromebooks e emulador),
 * seguindo as mesmas teclas do Windows e da web sem interceptar digitação.
 */
internal enum class AcaoAtalhoAndroid(val teclaPadrao: String) {
    REPRODUZIR_PAUSAR("Space"),
    VOLTAR_10S("Left"),
    AVANCAR_10S("Right"),
    TELA_CHEIA("F"),
    SILENCIAR("M"),
    RECUAR("J"),
    PAUSAR_K("K"),
    AVANCAR_L("L"),
    FECHAR("Escape"),
}

internal object AtalhosDoPlayerAndroid {
    private val padroes = AcaoAtalhoAndroid.entries.associateWith { it.teclaPadrao }

    fun resolver(tecla: String, digitando: Boolean, mapa: Map<AcaoAtalhoAndroid, String> = padroes): AcaoAtalhoAndroid? {
        for ((acao, atalho) in mapa) {
            if (atalho == tecla) {
                if (digitando && acao != AcaoAtalhoAndroid.FECHAR) return null
                return acao
            }
        }
        return null
    }
}

@Composable
internal fun TemaDoPlayer(config: ConfigTemaDoPlayer, conteudo: @Composable (PaletaDoPlayer) -> Unit) {
    val paleta = remember(config) { TemasDoPlayer.derivarPaleta(config) }
    val esquema = remember(paleta) {
        val bg = TemasDoPlayer.cor(paleta.fundo)
        val surface = TemasDoPlayer.cor(paleta.superficie)
        val fg = TemasDoPlayer.cor(paleta.texto)
        val accent = TemasDoPlayer.cor(paleta.acento)
        val onAccent = TemasDoPlayer.cor(paleta.textoSobreAcento)
        val border = TemasDoPlayer.cor(paleta.borda)
        if (paleta.claro) {
            lightColorScheme(
                primary = accent,
                onPrimary = onAccent,
                background = bg,
                onBackground = fg,
                surface = surface,
                onSurface = fg,
                outline = border,
            )
        } else {
            darkColorScheme(
                primary = accent,
                onPrimary = onAccent,
                background = bg,
                onBackground = fg,
                surface = surface,
                onSurface = fg,
                outline = border,
            )
        }
    }
    MaterialTheme(colorScheme = esquema) {
        Surface(color = esquema.background, contentColor = esquema.onBackground) {
            conteudo(paleta)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PainelDeTemaDoPlayer(
    config: ConfigTemaDoPlayer,
    paleta: PaletaDoPlayer,
    aoAlterar: (ConfigTemaDoPlayer) -> Unit,
    aoRestaurar: () -> Unit,
) {
    var aberto by remember { mutableStateOf(false) }
    val altura = paleta.alturaMinimaControleDp.dp

    OutlinedButton(
        onClick = { aberto = !aberto },
        modifier = Modifier.heightIn(min = altura).semantics { selected = aberto },
    ) {
        Text(traduz("Aparência"))
    }
    if (!aberto) return

    Surface(
        shape = RoundedCornerShape(paleta.raioDp.dp),
        border = BorderStroke(if (paleta.altoContraste) 2.dp else 1.dp, TemasDoPlayer.cor(paleta.borda)),
        color = TemasDoPlayer.cor(paleta.superficie, config.opacidade),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = traduz("Aparência do Player") },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AjusteDoEspectro()
            Text(traduz("Tema do Player"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (preset in PresetDeTemaDoPlayer.entries) {
                    val escolhido = config.preset == preset
                    val modifier = Modifier.heightIn(min = altura).semantics { selected = escolhido }
                    if (escolhido) {
                        Button(onClick = {}, modifier = modifier) { Text(preset.rotulo) }
                    } else {
                        OutlinedButton(onClick = { aoAlterar(TemasDoPlayer.doPreset(preset, config)) }, modifier = modifier) {
                            Text(preset.rotulo)
                        }
                    }
                }
            }
            Text("${traduz("Raio da borda")}: ${config.raio} dp")
            Slider(
                value = config.raio.toFloat(),
                valueRange = 0f..24f,
                steps = 23,
                onValueChange = { novo ->
                    aoAlterar(config.copy(preset = PresetDeTemaDoPlayer.CUSTOM, raio = novo.roundToInt()))
                },
                modifier = Modifier.semantics { contentDescription = traduz("Raio da borda") },
            )
            Text("${traduz("Opacidade")}: ${(config.opacidade * 100).roundToInt()}%")
            Slider(
                value = config.opacidade,
                valueRange = 0.5f..1f,
                steps = 9,
                onValueChange = { nova ->
                    aoAlterar(config.copy(preset = PresetDeTemaDoPlayer.CUSTOM, opacidade = nova))
                },
                modifier = Modifier.semantics { contentDescription = traduz("Opacidade dos controles") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val proxima = when (config.densidade) {
                            "compact" -> "normal"
                            "normal" -> "comfortable"
                            else -> "compact"
                        }
                        aoAlterar(config.copy(preset = PresetDeTemaDoPlayer.CUSTOM, densidade = proxima))
                    },
                    modifier = Modifier.heightIn(min = altura),
                ) {
                    Text("${traduz("Densidade")}: ${config.densidade}")
                }
                OutlinedButton(
                    onClick = aoRestaurar,
                    modifier = Modifier.heightIn(min = altura),
                ) {
                    Text(traduz("Restaurar tema padrão"))
                }
            }
        }
    }
}

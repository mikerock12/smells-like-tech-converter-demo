package br.com.smellsliketech.converter.musica

import android.content.Context
import org.json.JSONObject

internal class ManifestoRoFormer(contexto: Context, val rock: Boolean) {
    private val json = contexto.assets.open(if (rock) "roformer-rock-precision.json" else "roformer-legado.json")
        .bufferedReader().use { JSONObject(it.readText()) }
    private val stft = json.getJSONObject("stft")
    private val variante = json.getJSONObject("variants").getJSONObject("compact")
    private val entrada = json.getJSONObject("input")
    private val saida = json.getJSONObject("output")
    private val cabecas = json.getJSONArray("heads")
    val id = variante.getString("id")
    val arquivo = variante.getString("file")
    val bytes = variante.getLong("bytes")
    val sha256 = variante.getString("sha256")
    val janela = stft.getInt("fft")
    val passo = stft.getInt("hop")
    val amostras = stft.getInt("windowSamples")
    val zerarDc = stft.getBoolean("zeroDc")
    val nomeEntrada = entrada.getString("name")
    val nomeSaida = saida.getString("name")
    val formaEntrada = forma(entrada)
    val formaSaida = forma(saida)
    val ids = List(cabecas.length()) { cabecas.getJSONObject(it).getString("id") }

    init {
        val licenca = json.getJSONObject("license")
        val hash = Regex("[a-f0-9]{64}")
        val canonicos = listOf("vozes", "bateria", "baixo", "guitarra", "piano", "voz_principal", "backing_vocal")
        val upstream = listOf("vocal", "drums", "bass", "guitar", "piano", "lead-vocal", "back-vocal")
        val obrigatorios = if (rock) 7 else 5
        check(json.getInt("schemaVersion") == 1 && json.getString("architecture") == "bs-roformer" &&
            json.getString("profile") == if (rock) RoFormer.ROCK else "6") { "Manifesto RoFormer inválido." }
        check(json.getInt("sampleRate") == 44100 && json.getInt("channels") == 2 && json.getString("dtype") == "float32" &&
            variante.getString("precision") == "int8-dynamic" && licenca.getString("code") == "MIT" && licenca.getString("weights") == "MIT" &&
            licenca.getString("evidence") == "https://github.com/ZFTurbo/Music-Source-Separation-Training/issues/245" &&
            listOf(sha256, json.getString("sourceCheckpointSha256"), json.getString("sourceConfigSha256")).all(hash::matches) &&
            bytes in 1L until 1_073_741_824L && arquivo.matches(Regex("[a-z0-9][a-z0-9_-]+\\.onnx")) &&
            janela == 2048 && passo == 512 && amostras in 44100..882000 && amostras % 2 == 0 && zerarDc &&
            stft.getDouble("overlap") == 0.5 && stft.getBoolean("center") && !stft.getBoolean("normalized") &&
            stft.getString("padding") == "reflect" && stft.getString("window") == "hann-periodic" &&
            stft.getString("layout") == "bin-channel-complex" && nomeEntrada == "espectro" && nomeSaida == "mascaras" &&
            ids.size in obrigatorios..(if (rock) 11 else 5) && ids.toSet().size == ids.size &&
            formaEntrada.contentEquals(longArrayOf(1, (amostras / passo + 1).toLong(), 4100)) &&
            formaSaida.contentEquals(longArrayOf(1, ids.size.toLong(), formaEntrada[1], formaEntrada[2]))) { "Manifesto RoFormer incompatível." }
        ids.forEachIndexed { i, idDaCabeca ->
            val h = cabecas.getJSONObject(i)
            val papel = when { i < 5 -> "parent"; i < 7 -> "voice-evidence"; else -> "drum-evidence" }
            val nomeCorreto = if (i < obrigatorios) idDaCabeca == canonicos[i] && h.getString("upstream") == upstream[i]
                else idDaCabeca in listOf("kick", "snare", "hh", "toms") && h.getString("upstream") == idDaCabeca
            check(h.getInt("index") == i && h.getString("role") == papel && nomeCorreto) { "Cabeça RoFormer incompatível." }
        }
    }

    private fun forma(tensor: JSONObject): LongArray {
        val valores = tensor.getJSONArray("shape")
        check(valores.length() in 3..4)
        return LongArray(valores.length()) { valores.getLong(it) }
    }
}

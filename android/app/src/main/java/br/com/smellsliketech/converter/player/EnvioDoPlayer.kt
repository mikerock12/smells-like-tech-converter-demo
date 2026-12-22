package br.com.smellsliketech.converter.player

import android.net.Uri

enum class DestinoDoPlayer { VIDEO, IMAGEM, MUSICA }

data class EnvioDoPlayer(
    val uri: Uri,
    val nome: String,
    val destino: DestinoDoPlayer,
    val importado: Boolean = false,
    val handoffId: String? = null,
    val intervalo: IntervaloDoPlayer? = null,
    val trilhas: Map<String, String> = emptyMap(),
)

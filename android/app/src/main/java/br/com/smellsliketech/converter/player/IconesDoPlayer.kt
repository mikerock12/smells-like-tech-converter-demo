package br.com.smellsliketech.converter.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Ícones do Player, preenchidos, no desenho que todo tocador usa (24 × 24). Os mesmos traçados
 * estão na web (`app/player/icones.tsx`) e o Windows usa os glifos equivalentes do Segoe Fluent.
 */
internal enum class IconeDoPlayer(val desenho: String) {
    TOCAR("M8,5v14l11,-7z"),
    PAUSAR("M6,19h4V5H6v14zm8,-14v14h4V5h-4z"),
    PARAR("M6,6h12v12H6z"),
    ANTERIOR("M6,6h2v12H6zm3.5,6l8.5,6V6z"),
    PROXIMO("M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z"),
    VOLTAR_SEGUNDOS("M12,5V1L7,6l5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6H4c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8z"),
    AVANCAR_SEGUNDOS("M12,5V1l5,5 -5,5V7c-3.31,0 -6,2.69 -6,6s2.69,6 6,6 6,-2.69 6,-6h2c0,4.42 -3.58,8 -8,8s-8,-3.58 -8,-8 3.58,-8 8,-8z"),
    TELA_CHEIA("M7,14H5v5h5v-2H7v-3zm-2,-4h2V7h3V5H5v5zm12,7h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z"),
    SAIR_DA_TELA_CHEIA("M5,16h3v3h2v-5H5v2zm3,-8H5v2h5V5H8v3zm6,11h2v-3h3v-2h-5v5zm2,-11V5h-2v5h5V8h-3z"),
    REPETIR("M7,7h10v3l4,-4 -4,-4v3H5v6h2V7zm10,10H7v-3l-4,4 4,4v-3h12v-6h-2v4z"),
    VOLUME("M3,9v6h4l5,5V4L7,9H3zm13.5,3c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z"),
    AUDIO("M12,3v9.28c-0.47,-0.17 -0.97,-0.28 -1.5,-0.28C8.01,12 6,14.01 6,16.5S8.01,21 10.5,21c2.31,0 4.2,-1.75 4.45,-4H15V6h4V3h-7z"),
    LEGENDAS("M19,4H5c-1.11,0 -2,0.9 -2,2v12c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM11,11H9.5v-0.5h-2v3h2V13H11v1c0,0.55 -0.45,1 -1,1H7c-0.55,0 -1,-0.45 -1,-1v-4c0,-0.55 0.45,-1 1,-1h3c0.55,0 1,0.45 1,1v1zM18,11h-1.5v-0.5h-2v3h2V13H18v1c0,0.55 -0.45,1 -1,1h-3c-0.55,0 -1,-0.45 -1,-1v-4c0,-0.55 0.45,-1 1,-1h3c0.55,0 1,0.45 1,1v1z"),
    MUDO("M16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v2.21l2.45,2.45c0.03,-0.2 0.05,-0.41 0.05,-0.63zm2.5,0c0,0.94 -0.2,1.82 -0.54,2.64l1.51,1.51C20.63,14.91 21,13.5 21,12c0,-4.28 -2.99,-7.86 -7,-8.77v2.06c2.89,0.86 5,3.54 5,6.71zM4.27,3L3,4.27 7.73,9H3v6h4l5,5v-6.73l4.25,4.25c-0.67,0.52 -1.42,0.93 -2.25,1.18v2.06c1.38,-0.31 2.63,-0.95 3.69,-1.81L19.73,21 21,19.73l-9,-9L4.27,3zM12,4L9.91,6.09 12,8.18V4z"),
    JANELA_FLUTUANTE("M19,11h-8v6h8v-6zm4,8V4.98C23,3.88 22.1,3 21,3H3c-1.1,0 -2,0.88 -2,1.98V19c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2zm-2,0.02H3V4.97h18v14.05z"),
    VOLTAR("M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z"),
    EDITAR("M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z"),
    PAGINA_ANTERIOR("M15.41,7.41L14,6l-6,6 6,6 1.41,-1.41L10.83,12z"),
    PROXIMA_PAGINA("M10,6L8.59,7.41 13.17,12l-4.58,4.59L10,18l6,-6z"),
    ESTUDIO("M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z"),
    SELECIONAR_TEXTO("M2.5,4v3h5v12h3V7h5V4H2.5zM21.5,9h-9v3h3v7h3v-7h3V9z"),
    AJUSTAR("M15,3l2.3,2.3 -2.89,2.87 1.42,1.42L18.7,6.7 21,9V3zM3,9l2.3,-2.3 2.87,2.89 1.42,-1.42L6.7,5.3 9,3H3zm6,12l-2.3,-2.3 2.89,-2.87 -1.42,-1.42L5.3,17.3 3,15v6zm12,-6l-2.3,2.3 -2.87,-2.89 -1.42,1.42 2.89,2.87L15,21h6z"),
    ABRIR("M20,6h-8l-2,-2H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2zm0,12H4V8h16v10z"),
    COPIAR("M16,1H4c-1.1,0 -2,0.9 -2,2v14h2V3h12V1zm3,4H8c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zm0,16H8V7h11v14z"),
    SELECIONAR_TUDO("M3,5h2V3c-1.1,0 -2,0.9 -2,2zm0,8h2v-2H3v2zm4,8h2v-2H7v2zM3,9h2V7H3v2zm10,-6h-2v2h2V3zm6,0v2h2c0,-1.1 -0.9,-2 -2,-2zM5,21v-2H3c0,1.1 0.9,2 2,2zm-2,-4h2v-2H3v2zM9,3H7v2h2V3zm2,18h2v-2h-2v2zm8,-8h2v-2h-2v2zm0,8c1.1,0 2,-0.9 2,-2h-2v2zm0,-12h2V7h-2v2zm0,8h2v-2h-2v2zm-4,4h2v-2h-2v2zm0,-16h2V3h-2v2zM7,17h10V7H7v10zm2,-8h6v6H9V9z"),
    COMPARTILHAR("M18,16.08c-0.76,0 -1.44,0.3 -1.96,0.77L8.91,12.7c0.05,-0.23 0.09,-0.46 0.09,-0.7s-0.04,-0.47 -0.09,-0.7l7.05,-4.11c0.54,0.5 1.25,0.81 2.04,0.81 1.66,0 3,-1.34 3,-3s-1.34,-3 -3,-3 -3,1.34 -3,3c0,0.24 0.04,0.47 0.09,0.7L8.04,9.81C7.5,9.31 6.79,9 6,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3c0.79,0 1.5,-0.31 2.04,-0.81l7.12,4.16c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.61 1.31,2.92 2.92,2.92 1.61,0 2.92,-1.31 2.92,-2.92s-1.31,-2.92 -2.92,-2.92z"),
    GIRAR("M15.55,5.55L11,1v3.07C7.06,4.56 4,7.92 4,12s3.05,7.44 7,7.93v-2.02c-2.84,-0.48 -5,-2.94 -5,-5.91s2.16,-5.43 5,-5.91V10l4.55,-4.45zM19.93,11c-0.17,-1.39 -0.72,-2.73 -1.62,-3.89l-1.42,1.42c0.54,0.75 0.88,1.6 1.02,2.47h2.02zM13,17.9v2.02c1.39,-0.17 2.74,-0.71 3.9,-1.61l-1.44,-1.44c-0.75,0.54 -1.59,0.89 -2.46,1.03zm3.89,-2.42l1.42,1.41c0.9,-1.16 1.45,-2.5 1.62,-3.89h-2.02c-0.14,0.87 -0.48,1.72 -1.02,2.48z"),
    ESPELHAR("M15,21h2v-2h-2v2zm4,-12h2V7h-2v2zM3,5v14c0,1.1 0.9,2 2,2h4v-2H5V5h4V3H5c-1.1,0 -2,0.9 -2,2zm16,-2v2h2c0,-1.1 -0.9,-2 -2,-2zm-8,20h2V1h-2v22zm8,-6h2v-2h-2v2zM15,5h2V3h-2v2zm4,8h2v-2h-2v2zm0,8c1.1,0 2,-0.9 2,-2h-2v2z"),
    COMPARAR("M10,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h5v2h2V1h-2v2zm0,15H5l5,-6v6zm9,-15h-5v2h5v13l-5,-6v9h5c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2z"),
    VER_PAGINA("M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z"),
    FECHAR("M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z"),
}

@Composable
internal fun vetorDoPlayer(icone: IconeDoPlayer): ImageVector = remember(icone) {
    ImageVector.Builder(icone.name, 24.dp, 24.dp, 24f, 24f).apply {
        addPath(PathParser().parsePathString(icone.desenho).toNodes(), fill = SolidColor(Color.Black))
    }.build()
}

/**
 * Botão de ícone do Player. Claro por cima do vídeo (branco), com a cor do tema no restante.
 * A descrição vai para o TalkBack e para o teste de interface; [rotulo] desenha um número
 * pequeno no centro (os "10" de voltar e avançar).
 */
@Composable
internal fun BotaoDeIcone(
    icone: IconeDoPlayer,
    descricao: String,
    claro: Boolean,
    habilitado: Boolean = true,
    tamanho: Dp = 44.dp,
    rotulo: String? = null,
    destaque: Boolean = false,
    aoTocar: () -> Unit,
) {
    val cor = when {
        claro && habilitado -> Color.White
        claro -> Color.White.copy(alpha = .4f)
        else -> Color.Unspecified
    }
    val conteudo: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            Icon(vetorDoPlayer(icone), contentDescription = null, tint = if (cor == Color.Unspecified) androidx.compose.material3.LocalContentColor.current else cor,
                modifier = Modifier.size(tamanho * .6f))
            if (rotulo != null) Text(rotulo, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                color = if (cor == Color.Unspecified) androidx.compose.material3.LocalContentColor.current else cor,
                modifier = Modifier.align(Alignment.Center).padding(top = 3.dp))
        }
    }
    val mod = Modifier.size(tamanho).semantics { contentDescription = descricao }
    if (destaque) FilledIconButton(onClick = aoTocar, enabled = habilitado, modifier = mod,
        colors = if (claro) IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)
        else IconButtonDefaults.filledIconButtonColors()) {
        Icon(vetorDoPlayer(icone), contentDescription = null, modifier = Modifier.size(tamanho * .6f))
    } else IconButton(onClick = aoTocar, enabled = habilitado, modifier = mod) { conteudo() }
}

/** Botão redondo semitransparente com ícone, por cima da imagem ou do documento em tela cheia. */
@Composable
internal fun BotaoRedondoDeIcone(icone: IconeDoPlayer, descricao: String, habilitado: Boolean = true, aoTocar: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f)),
        contentAlignment = Alignment.Center,
    ) {
        BotaoDeIcone(icone, descricao, claro = true, habilitado = habilitado, tamanho = 52.dp, aoTocar = aoTocar)
    }
}

/** A cor do texto do Player por cima do vídeo ou no tema. */
@Composable
internal fun corDoPlayer(claro: Boolean): Color = if (claro) Color.White else MaterialTheme.colorScheme.onBackground

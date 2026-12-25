package br.com.smellsliketech.converter.conversao

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.R
import br.com.smellsliketech.converter.traduz

/** Aviso na barra quando um trabalho demorado termina com o app fora da frente. Com ele aberto, a tela já mostra. */
internal object AvisoDeConclusao {
    private const val CANAL = "trabalhos-prontos"
    private const val NOTIFICACAO = 49

    fun mostrar(contexto: Context, titulo: String, texto: String, certo: Boolean, abrir: Intent?) {
        val estado = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(estado)
        if (estado.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        val barra = contexto.getSystemService(NotificationManager::class.java)
        barra.createNotificationChannel(NotificationChannel(CANAL, traduz("Trabalhos demorados concluídos"), NotificationManager.IMPORTANCE_DEFAULT))
        val toque = PendingIntent.getActivity(contexto, NOTIFICACAO, abrir ?: Intent(contexto, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        barra.notify(NOTIFICACAO, NotificationCompat.Builder(contexto, CANAL).setSmallIcon(R.drawable.ic_conversao)
            .setContentTitle(traduz(if (certo) "{0}: pronto" else "{0}: parou", traduz(titulo))).setContentText(traduz(texto))
            .setStyle(NotificationCompat.BigTextStyle().bigText(traduz(texto))).setContentIntent(toque).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
    }
}

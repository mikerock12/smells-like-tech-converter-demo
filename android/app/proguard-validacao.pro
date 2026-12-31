# Só na variante "validacao" (e em -PtesteRelease=true): o APK de testes chama o Kotlin, as corrotinas
# e o tracing que estão dentro do aplicativo, e o R8 tiraria o que o app não usa.
# Nunca entra no AAB nem no APK publicados. Antes estava nas regras gerais e custava 11 pontos da nota
# do R8 na Play. Para provar as regras publicadas, use a variante "previa" pela tela.
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.tracing.** { *; }

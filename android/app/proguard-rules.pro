# Regras do R8 para o app para Android.
# JNI acessa estes campos e classes por nome, inclusive no APK otimizado.
-keep class com.k2fsa.sherpa.onnx.** { *; }
# O JNI procura a sobrecarga invoke([F)Ljava/lang/Integer; do callback concreto.
-keep class br.com.smellsliketech.converter.conversao.KokoroCallback { *; }

# A instrumentação assinada testa o APK de publicação, não uma cópia sem otimização.
# Preserva a API dos motores chamada pelo APK de testes. O que só os testes usam do Kotlin e das
# corrotinas fica em proguard-validacao.pro, fora do que é publicado.
-keep class br.com.smellsliketech.converter.conversao.** { *; }
-keep class br.com.smellsliketech.converter.estudio.** { *; }
-keep class br.com.smellsliketech.converter.ui.PlayerImediato { *; }
-keep class br.com.smellsliketech.converter.figurinhas.** { *; }

# PDFBox: as regras de reflexão vêm do proguard.txt da própria biblioteca.
# Não manter pacotes inteiros: isso impedia remover codificadores nunca usados.
# Partes opcionais do PdfBox que o app não usa (JPEG 2000, criptografia do BouncyCastle).
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**

# ML Kit (remoção de fundo e OCR): o Firebase Components cria cada registrador por reflexão,
# pelo nome que está no manifesto, com o construtor sem argumentos. Sem esta regra o R8 tirava
# o construtor, o ML Kit não iniciava e a remoção automática de fundo dava NullPointerException.
-keep class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }

# Criação musical: o teste instrumentado no build R8 usa as classes do núcleo.
-keep class br.com.smellsliketech.converter.musica.** { *; }

# Room (banco interno do WorkManager, que chega pelo ML Kit/Play Services): o Room 2.5 cria a
# classe gerada <Banco>_Impl por reflexão, com o construtor sem argumentos. A regra que a
# biblioteca traz ("-keep class * extends RoomDatabase", sem membros) não preserva o construtor
# no modo completo do R8, e o processo morria na partida, antes da primeira tela
# (InstantiationException em WorkDatabase, 1.0.31).
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# Firebase Auth (conta dos planos unificados): a regra da biblioteca prende todo o pacote
# com.google.android.gms.internal, inclusive ML Kit e Google Play Billing, e derrubou a nota do R8
# na Play de 64% para 48% na 1.0.68. O build.gradle.kts ignora o arquivo dela e a parte necessária
# fica aqui. Não remova: o login cria as respostas do servidor por reflexão, pelo construtor vazio,
# e lê os campos dos protos pelo nome.
-keep class com.google.android.gms.internal.firebase-auth-api.** { *; }

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A assinatura de publicação mora fora do repositório e das worktrees, em
// ~/.smellsliketech/android/ (assinatura.properties + o .jks), com cópia criptografada no
// Drive. Perdê-la é não conseguir mais atualizar o app nos celulares dos clientes. Sem ela,
// o build de release sai sem assinatura; o de depuração e a prévia instalam normalmente.
val assinatura = Properties().apply {
    val arquivo = File(System.getProperty("user.home"), ".smellsliketech/android/assinatura.properties")
    if (arquivo.exists()) arquivo.inputStream().use(::load)
}

// Preenchida depois de criar o app no Play Console; o `npm run android:aab` recusa gerar a
// versão da Play sem ela, porque sem ela nenhuma compra seria reconhecida.
val chaveDaPlay = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA3IGjUBKUseVN2TcmxhmnGoVPOEahBE6nW5ZsKgvdDbRaT27kkH3jFRsIQQLG1zood6JczEOW428M0/nt8t/39xp9bG6sxf5rEXHrqUdC/ic8lew8cQGnUxpFC7ar26ktK09iImgWAPyiRkMP1T2I489drlsZqL+OegizGQvnQODWW4CFqtrqIl1qmXIc/aOZj/wDddD+9abdvLOtYGQUEr7UkJjCw6BbTPgV6ZJVEUOwq4UgiWQ6c9b0AmX/5w7oIQXogoIteClcgm3nLBnWO5DjkaJ4J4qDOpz9B+vaTF0hbiteHdJ+rC4mfP+YceEBn8JC5xmp9UEo9HdC+ohixwIDAQAB"

android {
    // O snapshot dos clientes compila sem o pack proprietário; o build privado exige sua fonte.
    if (rootProject.file("../app/api/motores/ampliador-slti/route.ts").isFile) {
        assetPacks += setOf(":ampliador_slti")
    }
    // Permite verificar o APK oficial (com R8 e assinatura real) no emulador.
    testBuildType = when {
        providers.gradleProperty("validacaoR8").orNull == "true" -> "validacao"
        providers.gradleProperty("testeRelease").orNull == "true" -> "release"
        else -> "debug"
    }
    namespace = "br.com.smellsliketech.converter"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.com.smellsliketech.converter"
        // Android 10: salvar em Downloads pelo MediaStore sem permissão de armazenamento.
        minSdk = 28
        // A Google Play exige o Android 16 como alvo desde 31/08/2026.
        targetSdk = 36
        versionCode = 94
        versionName = "1.0.69"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        if (providers.gradleProperty("validacaoR8").orNull == "true")
            testApplicationId = "br.com.smellsliketech.converter.validacao.test"
        // Injetadas pelo ambiente do build; nunca gravadas nos fontes ou nos logs.
        for ((campo, variavel) in listOf("GIPHY_FIGURINHAS" to "GIPHY_ANDROID_FIGURINHAS_API_KEY", "GIPHY_EDITOR" to "GIPHY_ANDROID_EDITOR_API_KEY")) {
            val chave = providers.environmentVariable(variavel).orNull.orEmpty()
            require(chave.isEmpty() || chave.matches(Regex("[A-Za-z0-9_-]{16,256}")) || chave.matches(Regex("v1\\.[A-Za-z0-9+/=.]{80,2048}"))) { "Configuração GIPHY inválida." }
            buildConfigField("String", campo, "\"$chave\"")
        }
        // As arquiteturas do FFmpeg compilado (android/nativos): celulares ARM e, em x86_64,
        // Chromebooks e o emulador. A Google Play entrega a cada aparelho só a sua.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
    }

    // O mesmo app, vendido de dois jeitos. "site": o APK baixado do site, com a licença
    // comprada lá (Mercado Pago) e colada no app. "play": a Google Play, onde a regra é
    // vender pelo faturamento do Google e não mandar o cliente comprar fora; a chave de
    // quem já comprou pelo site continua valendo. Mesmo pacote e mesma chave de assinatura:
    // um instala por cima do outro sem perder nada.
    flavorDimensions += "loja"
    productFlavors {
        create("site") {
            dimension = "loja"
            buildConfigField("boolean", "PELA_PLAY", "false")
            buildConfigField("String", "CHAVE_DA_PLAY", "\"\"")
        }
        create("play") {
            dimension = "loja"
            buildConfigField("boolean", "PELA_PLAY", "true")
            // A chave pública de licenciamento (Play Console → Monetização → Licenciamento).
            // Pública por natureza: confere os recibos das compras no celular.
            buildConfigField("String", "CHAVE_DA_PLAY", "\"$chaveDaPlay\"")
        }
    }

    signingConfigs {
        if (assinatura.isNotEmpty()) {
            create("publicacao") {
                storeFile = File(assinatura.getProperty("arquivo"))
                storePassword = assinatura.getProperty("senha")
                keyAlias = assinatura.getProperty("apelido")
                keyPassword = assinatura.getProperty("senha")
            }
        }
    }

    buildTypes {
        debug {
            // Testes reais não substituem a instalação oficial nem apagam a licença dela.
            applicationIdSuffix = ".teste"
        }
        release {
            // O R8 tira o que não é usado e encolhe o resto: o APK sai de ~85 MB para uma fração.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // A regra do Firebase Auth prende todo o gms.internal; a parte necessária está em proguard-rules.pro.
            optimization { keepRules { ignoreFrom("com.google.firebase:firebase-auth") } }
            if (providers.gradleProperty("testeRelease").orNull == "true") proguardFile("proguard-validacao.pro")
            testProguardFiles("proguard-test.pro")
            if (assinatura.isNotEmpty()) signingConfig = signingConfigs.getByName("publicacao")
        }
        // Igual ao de publicação, mas assinado com a chave de depuração: para instalar no
        // celular e testar antes da chave oficial. Não vai para os clientes (a assinatura é
        // outra, então o app de verdade não instala por cima dele sem desinstalar).
        create("previa") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        // Exercita as mesmas regras R8 sem substituir a instalação do dono no AVD.
        create("validacao") {
            initWith(getByName("release"))
            applicationIdSuffix = ".validacao"
            proguardFile("proguard-validacao.pro")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    // Inferência da separação de faixas (criação musical): um JNI pequeno em C sobre a API C
    // do ONNX Runtime, ligado no libonnxruntime.so do sherpa-onnx (src/main/cpp).
    ndkVersion = "27.0.12077973"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true
    }
    sourceSets.getByName("main").assets.directories.add("../../packages/converter-core/musica-catalogo")
    sourceSets.getByName("main").assets.directories.add("../../packages/converter-core/idiomas")
    sourceSets.getByName("main").assets.directories.add("../../public/licencas/player")
    // Catálogo do tradutor de legendas do Player (modelos.json, o mesmo do site e do Windows).
    sourceSets.getByName("main").assets.directories.add("../../packages/converter-core/player-traducao")
    sourceSets.getByName("main").assets.directories.add("../../packages/converter-core/dublagem")
    sourceSets.getByName("androidTest").assets.directories.add("../../public/idiomas/v1")
    sourceSets.getByName("androidTest").assets.directories.add("../../fixtures/player/documents")
    sourceSets.getByName("androidTest").assets.directories.add("../../fixtures/player/subtitles")
    sourceSets.getByName("androidTest").assets.directories.add("../../packages/player-contracts/fixtures")
    sourceSets.getByName("androidTest").assets.directories.add("../../fixtures/player/images")
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        // O FFmpeg é um executável (libffmpeg.so): o Android precisa extraí-lo para a pasta
        // das bibliotecas nativas, onde o app tem permissão de executar.
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

abstract class CompilarPlayer : Exec() {
    @get:OutputDirectory abstract val bibliotecas: DirectoryProperty
}

abstract class PrepararVideoPlayer : DefaultTask() {
    @get:InputFiles abstract val videos: ConfigurableFileCollection
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction
    fun copiar() {
        val pasta = assets.get().asFile.apply { mkdirs() }
        for (origem in videos.files) origem.copyTo(pasta.resolve(origem.name), overwrite = true)
    }
}

val prepararVideoPlayer by tasks.registering(PrepararVideoPlayer::class) {
    val fixtures = rootProject.layout.projectDirectory.dir("../fixtures/player")
    videos.from(fixtures.file("two-audio-tracks.webm"), fixtures.file("av/flash.mp4"), fixtures.file("av/flash.webm"),
        fixtures.file("av/hdr-pq.webm"), fixtures.file("av/hdr-hlg.webm"))
    assets.set(layout.buildDirectory.dir("player/test-assets"))
}

val ndkDoPlayer = androidComponents.sdkComponents.ndkDirectory
val compilarPlayer by tasks.registering(CompilarPlayer::class) {
    val repo = rootProject.projectDir.parentFile
    workingDir(repo)
    inputs.files(fileTree(repo.resolve("native/slt-player")) { include("src/**/*.rs", "Cargo.*") })
    inputs.file(repo.resolve("scripts/player/build.mjs"))
    inputs.property("ndkVersion", "27.0.12077973")
    bibliotecas.set(layout.buildDirectory.dir("player/jniLibs"))
    doFirst {
        commandLine("node", "scripts/player/build.mjs", "android", bibliotecas.get().asFile.absolutePath,
            ndkDoPlayer.get().asFile.absolutePath)
    }
}
androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(compilarPlayer, CompilarPlayer::bibliotecas)
    variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(prepararVideoPlayer, PrepararVideoPlayer::assets)
}

val verificarPesosDoEditor by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("node", "scripts/check-image-model-licenses.mjs")
}
tasks.matching { it.name == "prePlayReleaseBuild" || it.name == "preSiteReleaseBuild" }.configureEach {
    dependsOn(verificarPesosDoEditor)
}

dependencies {
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    implementation("com.google.oboe:oboe:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Vídeo, áudio e transcrição: o FFmpeg compilado em android/nativos (npm run android:nativos).
    // OCR no aparelho, com o modelo embutido (funciona sem internet e sem Google Play).
    implementation("io.github.awxkee:jxl-coder:2.6.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Remoção de fundo das figurinhas: segmentação de assunto no aparelho, pelo Google Play Services.
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
    implementation("io.coil-kt.coil3:coil-core:3.3.0")
    implementation("io.coil-kt.coil3:coil-gif:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")

    // PDF: juntar, dividir, girar (o Android só sabe desenhar e criar PDF).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // HTML e EPUB (documentos): um leitor que aguenta HTML malformado.
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("com.caverock:androidsvg:1.4")

    // A compra na versão da Google Play. Fala com a Play Store por IPC: quem acessa a rede é a
    // Play Store, não o app.
    "playImplementation"("com.android.billingclient:billing-ktx:9.1.0")
    "playImplementation"("com.google.android.play:asset-delivery:2.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation(platform("com.google.firebase:firebase-bom:34.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")

    testImplementation("junit:junit:4.13.2")
    // org.json de verdade nos testes do computador (o android.jar só tem a casca).
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // O AGP alinha o classpath da instrumentação com o aplicativo testado.
    constraints {
        implementation("com.google.errorprone:error_prone_annotations:2.36.0")
    }
    androidTestImplementation("com.google.errorprone:error_prone_annotations:2.36.0")
}

// Abrange as duas distribuições, inclusive em CI sem variante explícita.
tasks.register("testDebugUnitTest") {
    group = "verification"
    dependsOn("testPlayDebugUnitTest", "testSiteDebugUnitTest")
}

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Versão única do projeto: vem do Cargo.toml (o mesmo do desktop).
val cargoVersion: String = rootDir.resolve("../Cargo.toml").readLines()
    .first { it.startsWith("version") }.substringAfter('"').substringBefore('"')
val (vMaj, vMin, vPatch) = cargoVersion.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

// ABIs suportadas: celulares (arm64) e emuladores/Chromebooks (x86_64).
val abis = listOf("arm64-v8a", "x86_64")

// Assinatura: keystore.properties (ou variáveis CAPIVARA_KEYSTORE_*) → release assinado
// com a sua chave; sem isso, usa a chave de debug (instala normalmente, mas cada
// máquina gera uma chave diferente).
val ks = Properties().apply {
    rootDir.resolve("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    System.getenv("CAPIVARA_KEYSTORE_FILE")?.let { put("storeFile", it) }
    System.getenv("CAPIVARA_KEYSTORE_PASSWORD")?.let { put("storePassword", it) }
    System.getenv("CAPIVARA_KEY_ALIAS")?.let { put("keyAlias", it) }
    System.getenv("CAPIVARA_KEY_PASSWORD")?.let { put("keyPassword", it) }
}
val hasReleaseKey = ks.getProperty("storeFile")?.let { file(it).exists() } == true

android {
    namespace = "app.capivara"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.capivara"
        minSdk = 24
        targetSdk = 35
        versionCode = vMaj * 10000 + vMin * 100 + vPatch
        versionName = cargoVersion
        ndk { abiFilters += abis }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(ks.getProperty("storeFile"))
                storePassword = ks.getProperty("storePassword")
                keyAlias = ks.getProperty("keyAlias")
                keyPassword = ks.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    // Um APK por arquitetura (menor) + um universal.
    splits {
        abi {
            isEnable = true
            reset()
            include(*abis.toTypedArray())
            isUniversalApk = true
        }
    }

    packaging {
        // Python, ffmpeg e QuickJS são executáveis empacotados como .so: precisam ser
        // extraídos para a pasta nativeLibraryDir, a única onde o Android deixa executar.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}

// Compila o núcleo em Rust (libcapivara.so) para cada ABI antes do build Android.
val buildRust by tasks.registering(Exec::class) {
    description = "Compila libcapivara.so (Rust) com o NDK"
    workingDir = rootDir
    commandLine("bash", "build-rust.sh", *abis.toTypedArray())
    onlyIf { !project.hasProperty("skipRust") }
    inputs.dir(rootDir.resolve("../src"))
    inputs.dir(rootDir.resolve("../ui"))
    inputs.file(rootDir.resolve("../Cargo.toml"))
    outputs.files(abis.map { file("src/main/jniLibs/$it/libcapivara.so") })
}
tasks.named("preBuild") { dependsOn(buildRust) }

dependencies {
    // Python 3 + yt-dlp + QuickJS, e ffmpeg/ffprobe, compilados para Android.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.12.1")
}

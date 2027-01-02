plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "br.fixa.dunkbot"
    compileSdk = 34
    defaultConfig {
        applicationId = "br.fixa.dunkbot"
        minSdk = 26
        targetSdk = 34
        versionCode = 32 // so interno: Android exige subir p/ instalar por cima; sem versao visivel nova
        versionName = "0.30-modelo-rapido"
        // v31: ONNX Runtime so pro Redmi (arm64). Sem isso o APK
        // carregaria .so de 4 ABIs (~90MB); so arm64 = ~18MB bruto,
        // ~7MB comprimido no APK com useLegacyPackaging abaixo.
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        jniLibs {
            // Comprime o .so no APK (extrai na instalacao) em vez de
            // guardar 18MB sem compressao alinhado a pagina.
            useLegacyPackaging = true
        }
    }
}
dependencies {
    // v31: modelo sombra int8 no ONNX Runtime (XNNPACK/CPU).
    // 1.22.0: minSdk 24, sem permissao de internet/telemetria
    // (versoes 1.32+ adicionam INTERNET + provider de telemetria).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
}

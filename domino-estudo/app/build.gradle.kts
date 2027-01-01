plugins {
    id("com.android.application")
}

android {
    namespace = "br.fixa.dominoestudo"
    compileSdk = 34
    defaultConfig {
        applicationId = "br.fixa.dominoestudo"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-estudo"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        encoding = "UTF-8"
    }
}

// Sem dependências externas: só o Android puro (sem AndroidX, sem internet,
// sem acessibilidade). O app só lê a tela com permissão e mostra recomendação.
dependencies {
}

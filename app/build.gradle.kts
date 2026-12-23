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
        versionCode = 3
        versionName = "0.3-treino-movimento-constante"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { }

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
    // Lee app/google-services.json y genera los recursos de Firebase.
    alias(libs.plugins.google.services)
}

// Token de lectura de TMDB. Se lee de local.properties (NO versionado) para no
// acabar escrito en el repositorio. Si falta, la integración se desactiva con
// un valor vacío y la app funciona como hasta ahora.
import java.util.Properties
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val tmdbApiToken: String = (localProperties.getProperty("TMDB_API_TOKEN") ?: "").trim()

android {
    // El namespace es el paquete del código; el applicationId es la identidad
    // en Google Play, que no admite "com.example".
    namespace = "com.example.tvyg"
    compileSdk = 35

    buildFeatures{
        viewBinding = true
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.olympustv.tv"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Token TMDB embebido en BuildConfig (fuera de source control).
        buildConfigField("String", "TMDB_API_TOKEN", "\"$tmdbApiToken\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Pendiente: signingConfig con el keystore de release.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Kotlin 2.x: el destino de la JVM se configura aquí (kotlinOptions quedó obsoleto).
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.gridlayout)
    testImplementation(libs.junit)
    // El org.json de Android es un stub en tests unitarios: sin esto no se puede
    // cubrir el parseo de las respuestas de Xtream.
    testImplementation("org.json:json:20231013")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation( "androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("com.github.bumptech.glide:glide:4.15.1")
    annotationProcessor("com.github.bumptech.glide:compiler:4.15.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha03")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    // Motor JavaScript embebido (sin WebView) para desempaquetar los embeds
    // protegidos de StreamWish/VidHide (packer de Dean Edwards).
    implementation("org.mozilla:rhino:1.7.14")

    // Firebase: la BOM fija las versiones de todos los artefactos.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.auth)
}
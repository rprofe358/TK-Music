import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// La copia para un negocio: TK_NEGOCIO=<carpeta> arma la app con lo que hay en negocios/<carpeta>
// (nombre, color, ícono, logo y banner de TV), como una app aparte que no choca con TK-Music.
// Sin TK_NEGOCIO sale TK-Music de siempre. Ver negocios/LEEME.md.
val negocio: String? = System.getenv("TK_NEGOCIO")?.trim()?.takeIf { it.isNotEmpty() }
val marca = Properties().apply {
    if (negocio != null) {
        val file = rootProject.file("negocios/$negocio/negocio.properties")
        require(file.exists()) { "No existe negocios/$negocio/negocio.properties" }
        file.reader(Charsets.UTF_8).use { load(it) }
    }
}
val marcaNombre: String = marca.getProperty("nombre")?.trim()?.takeIf { it.isNotEmpty() } ?: "TK-Music"
// solo letras y números, para el identificador de la app (org.sonora.mobile.<id>)
val marcaId: String? = negocio?.let { folder ->
    (marca.getProperty("id") ?: folder).lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        .ifEmpty { "negocio" }.let { if (it.first().isDigit()) "n$it" else it }
}
val marcaColor: String = marca.getProperty("color")?.trim()?.removePrefix("#")
    ?.takeIf { it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
    ?.let { "0xFF${it.uppercase()}L" } ?: "0L"

android {
    namespace = "org.sonora.mobile"
    compileSdk = 35

    defaultConfig {
        applicationId = if (marcaId != null) "org.sonora.mobile.$marcaId" else "org.sonora.mobile"
        minSdk = 26
        targetSdk = 35
        // 1000 + compilación: siempre mayor que las del repo anterior (llegaron a 28), para que
        // Android acepte la actualización encima sin desinstalar.
        versionCode = 1000 + (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt()
        // En una versión publicada (etiqueta v1.2.3) el nombre es el de la etiqueta.
        versionName = System.getenv("TK_VERSION") ?: "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"

        resValue("string", "app_name", marcaNombre)
        buildConfigField("String", "BRAND_NAME", "\"${marcaNombre.replace("\\", "").replace("\"", "")}\"")
        buildConfigField("boolean", "BRAND_CUSTOM", "${negocio != null}")
        buildConfigField("long", "BRAND_COLOR", marcaColor)
    }

    // el ícono, el logo y el banner del negocio tapan los de TK-Music
    if (negocio != null) {
        sourceSets.getByName("release").res.srcDir(rootProject.file("negocios/$negocio/res"))
    }

    // Una clave fija, para que cada APK nuevo se instale encima del anterior.
    signingConfigs {
        create("sonora") {
            storeFile = file("../keystore/sonora.jks")
            storePassword = "sonora-android"
            keyAlias = "sonora"
            keyPassword = "sonora-android"
        }
    }

    buildTypes {
        release {
            // R8 aligera y acelera Compose (se nota en los TV); sin renombrar nada, para que el
            // motor en Rust (JNA) siga encontrando las clases. Reglas en proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("sonora")
            // Celulares, TV y proyectores son ARM; TK_ABIS=x86_64 arma la versión para el emulador del PC.
            ndk { abiFilters += (System.getenv("TK_ABIS")?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")) }
        }
        debug {
            signingConfig = signingConfigs.getByName("sonora")
            // En depuración local (Android Studio) incluye x86_64 para que el emulador arranque sin variables extra.
            ndk { abiFilters += (System.getenv("TK_ABIS")?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")) }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    val compose = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("com.airbnb.android:lottie-compose:6.6.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // UniFFI llama al motor en Rust a través de JNA.
    implementation("net.java.dev.jna:jna:5.15.0@aar")
    // Debe coincidir con rustls-platform-verifier-android en Cargo.lock (0.2.0).
    implementation("org.rustls:rustls-platform-verifier:0.2.0")
}

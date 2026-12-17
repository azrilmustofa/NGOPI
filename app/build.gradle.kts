import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    id("com.google.gms.google-services")
}

android {
    namespace = "kelompok.satu.kopiinggil"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        val localProperties = Properties().apply {
            rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
        }
        val wahaApiKey = localProperties.getProperty("waha.apiKey", "")
        // Kunci AES-256 (Base64, 32 byte) untuk enkripsi catatan pesanan; sama dengan VITE_AES_KEY di admin_web.
        val aesKey = localProperties.getProperty("aes.key", "")
        // API key Gemini dari Google AI Studio (https://aistudio.google.com/apikey).
        // Nama kunci tidak peka huruf besar/kecil (gemini.apiKey / gemini.apikey).
        fun localProp(name: String, default: String) = localProperties.stringPropertyNames()
            .firstOrNull { it.equals(name, ignoreCase = true) }
            ?.let { localProperties.getProperty(it).trim() } ?: default
        val geminiApiKey = localProp("gemini.apiKey", "")
        val geminiModel = localProp("gemini.model", "gemini-3.5-flash-lite")

        applicationId = "kelompok.satu.kopiinggil"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "WAHA_API_KEY", "\"$wahaApiKey\"")
        buildConfigField("String", "AES_KEY", "\"$aesKey\"")
        buildConfigField("String", "GEMINI_API_KEY", "\"$geminiApiKey\"")
        buildConfigField("String", "GEMINI_MODEL", "\"$geminiModel\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.1.0"))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-inappmessaging-display")
    implementation(libs.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.zxing.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.osmdroid)
    implementation(libs.coil)

    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.postgrest)
    implementation(libs.supabase.auth)
    implementation(libs.supabase.storage)
    implementation(libs.ktor.client.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}

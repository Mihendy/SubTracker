import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val localProperties = Properties().apply {
    val local = rootProject.file("local.properties")
    if (local.isFile) local.inputStream().use { load(it) }
}
val yandexClientId = localProperties.getProperty("YANDEX_CLIENT_ID", "").trim()

val hiveToken = localProperties.getProperty("HIVE_BEARER_TOKEN", "").trim()
require(hiveToken.all { it.isLetterOrDigit() || it in "._~+-/=" }) {
    "Укажите HIVE_BEARER_TOKEN без префикса Bearer и кавычек"
}

android {
    sourceSets["androidTest"].assets.directories.add("schemas")
    namespace = "ru.mihendy.subtracker"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "ru.mihendy.subtracker"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        // Манифест SDK требует идентификатор даже в сборке без входа через Яндекс.
        manifestPlaceholders["YANDEX_CLIENT_ID"] = yandexClientId.ifEmpty { "subtrackerdisabled" }
        buildConfigField("String", "HIVE_BEARER_TOKEN", "\"$hiveToken\"")
        buildConfigField("boolean", "SYNC_ENABLED", (yandexClientId.isNotEmpty() && hiveToken.isNotEmpty()).toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            val raw = localProperties.getProperty("HIVE_GENERATE_FAILS", "0").trim()
            val probability = raw.toIntOrNull()
            require(probability != null && probability in 0..100) {
                "HIVE_GENERATE_FAILS должен быть целым числом от 0 до 100"
            }
            buildConfigField("int", "HIVE_GENERATE_FAILS", probability.toString())
        }
        release {
            buildConfigField("int", "HIVE_GENERATE_FAILS", "0")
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
    buildFeatures {
        compose = true
        // BuildConfig.DEBUG нужен, чтобы включать логи только в debug-сборке
        buildConfig = true
    }
}

dependencies {
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    // Room MigrationTestHelper использует serialization-json 1.8.1 из тестового APK.
    debugImplementation(libs.serialization.core)
    androidTestImplementation(libs.room.testing)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.splashscreen)
    // Навигация между экранами внутри одной Activity (NavHost, NavController)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.timber)
    implementation(libs.okhttp)
    implementation(libs.yandex.auth)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.junit)
    // Настоящая org.json для юнит-тестов: в android.jar JSONObject — заглушка
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

ksp {
    arg("room.schemaLocation", file("schemas").absolutePath)
}

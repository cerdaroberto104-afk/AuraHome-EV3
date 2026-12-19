import java.util.Properties

// Los secretos (clave AES, API key, topics) se leen de local.properties,
// que Android Studio NO sube a Git. Ver local.properties.example
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun lp(name: String, def: String = ""): String = localProps.getProperty(name) ?: def

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.aurahome.homesecurity"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.aurahome.homesecurity"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"

        buildConfigField("String", "MQTT_HOST", "\"${lp("MQTT_HOST", "broker.hivemq.com")}\"")
        buildConfigField("int", "MQTT_PORT", lp("MQTT_PORT", "8883"))
        buildConfigField("String", "TOPIC_BASE", "\"${lp("TOPIC_BASE")}\"")
        buildConfigField("String", "AES_KEY_HEX", "\"${lp("AES_KEY_HEX")}\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${lp("FIREBASE_PROJECT_ID")}\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${lp("FIREBASE_API_KEY")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    // Necesario para la librería HiveMQ MQTT (usa Netty)
    packaging {
        resources {
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties")
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    // Cliente MQTT (TLS, QoS 0/1/2) - puro Java, funciona en cualquier ABI de Android
    implementation("com.hivemq:hivemq-mqtt-client:1.3.3")
}

import java.net.HttpURLConnection
import java.net.URL

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Subtítulos con IA: sherpa-onnx (Apache 2.0) trae Whisper y el detector de voz Silero para Android.
// Su código Kotlin está copiado en app/src/main/java/com/k2fsa/sherpa/onnx (versión fija);
// aquí se bajan, al compilar, las librerías nativas (.so) y el modelo Silero VAD (MIT, ~2 MB).
val sherpaVersion = "2.0.4"
val sherpaDir = layout.buildDirectory.dir("sherpa-onnx")
val sherpaAbis = listOf("arm64-v8a", "armeabi-v7a")

fun bajar(urls: List<String>, destino: File) {
    if (destino.exists() && destino.length() > 0) return
    destino.parentFile.mkdirs()
    var ultimoError: Exception? = null
    for (url in urls) {
        try {
            var actual = url
            var conn: HttpURLConnection
            var saltos = 0
            while (true) {
                conn = URL(actual).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 30_000
                conn.readTimeout = 120_000
                val code = conn.responseCode
                if (code in 300..399 && saltos++ < 8) {
                    actual = URL(URL(actual), conn.getHeaderField("Location")).toString()
                    conn.disconnect()
                    continue
                }
                if (code !in 200..299) error("HTTP $code en $actual")
                break
            }
            val parcial = File(destino.path + ".part")
            conn.inputStream.use { input -> parcial.outputStream().use { input.copyTo(it) } }
            conn.disconnect()
            parcial.renameTo(destino)
            println("Bajado ${destino.name} (${destino.length() / 1024} KB) desde $url")
            return
        } catch (e: Exception) {
            ultimoError = e
            println("No se pudo bajar $url: ${e.message}")
        }
    }
    throw GradleException("No se pudo bajar ${destino.name}", ultimoError)
}

val bajarSherpaOnnx by tasks.registering {
    description = "Baja las librerías nativas de sherpa-onnx y el modelo Silero VAD"
    val salida = sherpaDir
    outputs.dir(salida)
    doLast {
        val base = salida.get().asFile
        val aar = File(base, "sherpa-onnx-$sherpaVersion.aar")
        bajar(
            listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar",
                "https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/main/android/aar/sherpa-onnx-$sherpaVersion.aar",
                "https://huggingface.co/csukuangfj/sherpa-onnx-libs/resolve/main/android/aar/sherpa-onnx-$sherpaVersion.aar",
            ),
            aar,
        )
        val jni = File(base, "jniLibs")
        if (!jni.exists()) {
            project.copy {
                from(project.zipTree(aar))
                include(sherpaAbis.map { "jni/$it/*.so" })
                eachFile { path = path.removePrefix("jni/") }
                includeEmptyDirs = false
                into(jni)
            }
        }
        val faltan = sherpaAbis.filter { File(jni, it).listFiles().isNullOrEmpty() }
        if (faltan.isNotEmpty()) throw GradleException("El AAR de sherpa-onnx no trae librerías para $faltan")
        bajar(
            listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
                "https://huggingface.co/csukuangfj/vad/resolve/main/silero_vad.onnx",
            ),
            File(base, "assets/silero_vad.onnx"),
        )
    }
}
tasks.named("preBuild") { dependsOn(bajarSherpaOnnx) }

android {
    namespace = "com.wilmer.reproductor"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wilmer.reproductor"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.14.0"

        // Solo teléfonos ARM (casi todos): así el APK no carga librerías de IA que no se usan
        ndk {
            abiFilters += sherpaAbis
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(sherpaDir.get().dir("jniLibs").asFile)
            assets.srcDir(sherpaDir.get().dir("assets").asFile)
        }
    }

    // Llave de depuración fija (guardada en el repo): cada APK de GitHub Actions queda firmado igual,
    // así las actualizaciones se instalan encima de la versión anterior sin desinstalar.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.language.id)
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

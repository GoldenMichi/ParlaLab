import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.parlalab.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.parlalab.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "1.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }

    // Clave de depuración incluida en el proyecto (no es secreta): así cada APK nuevo
    // se instala encima del anterior. Para Google Play hay que crear una clave propia.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // Sin comprimir, el modelo se lee directamente del APK
    androidResources { noCompress += "bin" }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    // La conversación necesita 64 bits: su traductor sobra en los demás teléfonos
    packaging { jniLibs { excludes += "lib/armeabi-v7a/libonnxruntime*.so" } }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("speech-model"))
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("whisper-model"))
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("grammar-model"))
    // Las frases con que se mide el corrector
    sourceSets["androidTest"].assets.srcDirs("src/androidTest/assets", rootProject.file("tools/gramatica"))
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    debugImplementation(libs.compose.ui.test.manifest)
    // Los .aar traen las bibliotecas nativas para Android
    implementation("com.alphacephei:vosk-android:${libs.versions.vosk.get()}@aar")
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:${libs.versions.onnx.get()}")
}

/**
 * Modelo de reconocimiento de inglés de Vosk (Apache 2.0, 39 MB). Pesa demasiado
 * para el repositorio: se descarga una vez al compilar y queda dentro del APK.
 */
val downloadSpeechModel by tasks.registering {
    val modelName = "vosk-model-small-en-us-0.15"
    val md5 = "09ab50ccd62b674cbaa231b825f9c1cb"
    val zip = layout.buildDirectory.file("downloads/$modelName.zip")
    val output = layout.buildDirectory.dir("speech-model")
    outputs.dir(output)
    inputs.property("model", md5)
    doLast {
        fun hash(file: File) = MessageDigest.getInstance("MD5").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val file = zip.get().asFile
        if (!file.exists() || hash(file) != md5) {
            file.parentFile.mkdirs()
            URI("https://alphacephei.com/vosk/models/$modelName.zip").toURL().openStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        check(hash(file) == md5) { "El modelo de voz descargado está dañado. Vuelve a compilar." }
        val target = output.get().asFile
        target.deleteRecursively()
        project.copy {
            from(project.zipTree(file))
            into(target)
            eachFile { path = path.replaceFirst(modelName, "vosk") }
            includeEmptyDirs = false
        }
    }
}

/** Whisper Small para inglés (MIT, 264 MB), convertido por el proyecto whisper.cpp. */
val downloadWhisperModel by tasks.registering {
    val sha256 = "67a179f608ea6114bd3fdb9060e762b588a3fb3bd00c4387971be4d177958067"
    val output = layout.buildDirectory.file("whisper-model/whisper/model.bin")
    outputs.dir(layout.buildDirectory.dir("whisper-model"))
    inputs.property("model", sha256)
    doLast {
        fun hash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 20)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val cached = layout.buildDirectory.file("downloads/whisper-small-en-q8.bin").get().asFile
        if (!cached.exists() || hash(cached) != sha256) {
            cached.parentFile.mkdirs()
            URI("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q8_0.bin").toURL().openStream()
                .use { input -> cached.outputStream().use { input.copyTo(it) } }
        }
        check(hash(cached) == sha256) { "El modelo de Whisper descargado está dañado. Vuelve a compilar." }
        cached.copyTo(output.get().asFile, overwrite = true)
    }
}

/** Corrector gramatical (Apache 2.0, 95 MB). Su autor no lo publica en el formato de la app: lo convierte tools/gramatica/exportar.py. */
val copyGrammarModel by tasks.registering(Copy::class) {
    val converted = layout.buildDirectory.dir("downloads/grammar")
    from(converted) { include("encoder.bin", "decoder.bin", "pieces.spm") }
    into(layout.buildDirectory.dir("grammar-model/grammar"))
    doFirst {
        check(converted.get().file("decoder.bin").asFile.exists()) { "Falta convertir el corrector: python3 tools/gramatica/exportar.py app/build/downloads/grammar" }
    }
}
tasks.named("preBuild") { dependsOn(downloadSpeechModel, downloadWhisperModel, copyGrammarModel) }

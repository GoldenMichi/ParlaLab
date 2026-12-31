import java.net.URI
import java.security.MessageDigest

plugins { alias(libs.plugins.android.application) }

/**
 * APK de datos con la IA de conversación, el traductor y el diccionario. Va aparte para que
 * actualizar ParlaLab no obligue a descargar todo esto otra vez. Cada variante es una app distinta: instalar una nunca reemplaza a la otra.
 */
android {
    namespace = "com.parlalab.ia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.parlalab.ia"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    // La misma clave que la app: ParlaLab solo acepta datos firmados con ella.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    flavorDimensions += "tamano"
    productFlavors {
        create("completa") {
            dimension = "tamano"
            applicationIdSuffix = ".completa"
            manifestPlaceholders["nombre"] = "ParlaLab IA completa"
        }
        create("ligera") {
            dimension = "tamano"
            // -PpaqueteAntiguo imita la IA de la versión 1.3, cuando las dos compartían nombre (para las pruebas)
            if (!providers.gradleProperty("paqueteAntiguo").isPresent) applicationIdSuffix = ".ligera"
            manifestPlaceholders["nombre"] = "ParlaLab IA ligera"
        }
    }
    // Sin comprimir: se leen directamente del APK, sin copiarlos
    androidResources { noCompress += "bin" }
    buildFeatures { buildConfig = false }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("datos/comun"))
    sourceSets["completa"].assets.srcDir(layout.buildDirectory.dir("datos/completa"))
    sourceSets["ligera"].assets.srcDir(layout.buildDirectory.dir("datos/ligera"))
}

/** [sha256] null solo para el diccionario, que su autor actualiza en la misma dirección. */
class Download(val path: String, val url: String, val sha256: String?)

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun downloads(name: String, files: List<Download>) = tasks.register("descargar${name.replaceFirstChar { it.uppercase() }}") {
    val folder = layout.buildDirectory.dir("datos/$name")
    inputs.property("archivos", files.map { "${it.path} ${it.url} ${it.sha256}" })
    outputs.dir(folder)
    doLast {
        for (item in files) {
            val file = folder.get().file(item.path).asFile
            if (file.exists() && (item.sha256 == null || sha256(file) == item.sha256)) continue
            file.parentFile.mkdirs()
            val connection = URI(item.url).toURL().openConnection().apply { setRequestProperty("User-Agent", "ParlaLab") }
            connection.getInputStream().use { input -> file.outputStream().use { input.copyTo(it, 1 shl 20) } }
            check(item.sha256 == null || sha256(file) == item.sha256) { "${item.path} está dañado. Vuelve a compilar." }
        }
    }
}

val huggingFace = "https://huggingface.co"
val translator = "$huggingFace/Xenova/opus-mt-en-es/resolve/4b002a4c7edd54a7ced58877258b87f7efd3f892"

// Traductor OPUS-MT de la Universidad de Helsinki (Apache 2.0) y diccionario WikDict (CC BY-SA)
val common = downloads("comun", listOf(
    Download("translator/encoder.bin", "$translator/onnx/encoder_model_quantized.onnx", "03434edd1147e6c49e22066e9dc5888235e99cc35a6711d1c4ea5b06455d5da9"),
    Download("translator/decoder.bin", "$translator/onnx/decoder_model_quantized.onnx", "2b45074cc819f1d901e40510d7bc0781d99327d16c7eca04518c4ee0c3d6ba10"),
    Download("translator/source.spm", "$translator/source.spm", "4dd547c24816a335e7b0b2e63376a8f1b3cbfc671eda5ab808dd44fdadaa8791"),
    Download("translator/vocab.json", "$translator/vocab.json", "b074b4cca0036ade5a39ea97faabd534e1015482c480fc2cb02c6481983eb163"),
    Download("dictionary/en-es.sqlite3", "https://download.wikdict.com/dictionaries/sqlite/2/en-es.sqlite3", null)
))
// Qwen3.5 (Apache 2.0), cuantizado por Unsloth
val full = downloads("completa", listOf(
    Download("chat/model.bin", "$huggingFace/unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_0.gguf", "cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1")
))
val light = downloads("ligera", listOf(
    Download("chat/model.bin", "$huggingFace/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_0.gguf", "444406ddd926550c724ec18d5120a9d40ded44908a063b0e66e9a7e5464c652c")
))
tasks.named("preBuild") { dependsOn(common) }
tasks.configureEach {
    if (name.startsWith("preCompleta")) dependsOn(full)
    if (name.startsWith("preLigera")) dependsOn(light)
}

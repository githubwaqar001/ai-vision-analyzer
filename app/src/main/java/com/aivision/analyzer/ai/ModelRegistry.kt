package com.aivision.analyzer.ai

import android.content.Context
import android.net.Uri
import com.aivision.core.model.Category
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class ModelSource { BUNDLED, DOWNLOAD, IMPORTED }

data class ModelInfo(
    val id: String,
    val name: String,
    val version: String,
    val source: ModelSource,
    val sizeBytes: Long,
    /** 0 when the model accepts any size that is a multiple of 32. */
    val fixedInput: Int,
    val defaultInput: Int,
    val labels: List<String>,
    val description: String,
    val license: String,
    val url: String? = null,
    val sha256: String? = null
) {
    val categories: List<Category> get() = labels.mapNotNull { Category.fromLabel(it) }.distinct().sortedBy { it.ordinal }
}

val COCO_LABELS: List<String> = (
    "person,bicycle,car,motorcycle,airplane,bus,train,truck,boat,traffic light,fire hydrant,stop sign,parking meter," +
        "bench,bird,cat,dog,horse,sheep,cow,elephant,bear,zebra,giraffe,backpack,umbrella,handbag,tie,suitcase,frisbee," +
        "skis,snowboard,sports ball,kite,baseball bat,baseball glove,skateboard,surfboard,tennis racket,bottle,wine glass," +
        "cup,fork,knife,spoon,bowl,banana,apple,sandwich,orange,broccoli,carrot,hot dog,pizza,donut,cake,chair,couch," +
        "potted plant,bed,dining table,toilet,tv,laptop,mouse,remote,keyboard,cell phone,microwave,oven,toaster,sink," +
        "refrigerator,book,clock,vase,scissors,teddy bear,hair drier,toothbrush"
    ).split(',')

private const val YOLOX_VERSION = "YOLOX 0.1.1rc0 (COCO)"

class ModelRegistry(private val context: Context) {
    private val root = File(context.filesDir, "models").apply { mkdirs() }

    private val builtIn = listOf(
        ModelInfo(
            "yolox_nano", "YOLOX-Nano (fast)", YOLOX_VERSION, ModelSource.BUNDLED, 3_647_726, 0, 416, COCO_LABELS,
            "Smallest model. Best for live camera and older phones; misses more small objects.", "Apache-2.0"
        ),
        ModelInfo(
            "yolox_tiny_int8", "YOLOX-Tiny int8 (balanced)", "$YOLOX_VERSION, int8 quantised", ModelSource.BUNDLED,
            5_401_398, 0, 416, COCO_LABELS, "Quantised to 8-bit. Default choice for recorded video.", "Apache-2.0"
        ),
        ModelInfo(
            "yolox_s", "YOLOX-S (accurate)", YOLOX_VERSION, ModelSource.DOWNLOAD, 35_858_002, 640, 640, COCO_LABELS,
            "Larger and slower, finds more small and distant objects. Downloaded once from the official YOLOX release.",
            "Apache-2.0",
            url = "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_s.onnx",
            sha256 = "c5c2d13e59ae883e6af3b45daea64af4833a4951c92d116ec270d9ddbe998063"
        )
    )

    fun all(): List<ModelInfo> = builtIn + imported()

    fun find(id: String): ModelInfo? = all().firstOrNull { it.id == id }

    fun isInstalled(model: ModelInfo): Boolean = when (model.source) {
        ModelSource.BUNDLED -> true
        else -> File(root, "${model.id}.onnx").exists()
    }

    fun installed(): List<ModelInfo> = all().filter { isInstalled(it) }

    /** Local path of the model, unpacking it from the APK on first use. */
    fun path(model: ModelInfo): String = when (model.source) {
        ModelSource.BUNDLED -> unpack("${model.id}.onnx").path
        else -> File(root, "${model.id}.onnx").also { check(it.exists()) { "${model.name} is not installed." } }.path
    }

    fun posePath(): String = unpack("movenet_lightning.onnx").path

    private fun unpack(name: String): File {
        val target = File(root, "bundled_$name")
        val expected = context.assets.openFd("models/$name").use { it.length }
        if (!target.exists() || target.length() != expected) {
            val temp = File(root, "$name.tmp")
            context.assets.open("models/$name").use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.renameTo(target)) { "Could not unpack $name" }
        }
        return target
    }

    /** Blocking. Only called after the user has agreed to use the network. */
    fun download(model: ModelInfo, progress: (Float) -> Unit) {
        val url = requireNotNull(model.url)
        val temp = File(root, "${model.id}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            check(connection.responseCode == 200) { "Download failed: server answered ${connection.responseCode}" }
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        total += n
                        progress((total.toFloat() / model.sizeBytes).coerceAtMost(1f))
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == model.sha256) { "The downloaded file is damaged or has changed; it was discarded." }
            check(temp.renameTo(File(root, "${model.id}.onnx"))) { "Could not save the model." }
        } finally {
            temp.delete()
            connection.disconnect()
        }
    }

    fun delete(model: ModelInfo) {
        if (model.source == ModelSource.BUNDLED) return
        File(root, "${model.id}.onnx").delete()
        File(root, "${model.id}.labels").delete()
    }

    private fun imported(): List<ModelInfo> = root.listFiles { f -> f.name.startsWith("custom_") && f.name.endsWith(".onnx") }
        .orEmpty().sorted().mapNotNull { file ->
            val id = file.name.removeSuffix(".onnx")
            val labelFile = File(root, "$id.labels")
            if (!labelFile.exists()) return@mapNotNull null
            val lines = labelFile.readLines()
            ModelInfo(
                id, lines.first(), "imported", ModelSource.IMPORTED, file.length(), 0, 640, lines.drop(1),
                "Imported by you. Accuracy depends on how the model was trained.", "your own"
            )
        }

    /**
     * Copies a user supplied YOLOX or YOLOv8/YOLO11 ONNX model. [labels] has one class name per line, in
     * training order. The model is test-loaded so that a mismatch is reported immediately.
     */
    fun import(model: Uri, labels: Uri, name: String): ModelInfo {
        val names = context.contentResolver.openInputStream(labels)!!.bufferedReader().use { reader ->
            reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        }
        require(names.isNotEmpty()) { "The labels file is empty." }
        require(names.any { Category.fromLabel(it) != null }) {
            "None of the labels is a person or vehicle class this app understands."
        }
        val id = "custom_${System.currentTimeMillis()}"
        val target = File(root, "$id.onnx")
        try {
            context.contentResolver.openInputStream(model)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
            InferenceFactory.verify(target.path, names)
            File(root, "$id.labels").writeText((listOf(name.replace('\n', ' ').take(60)) + names).joinToString("\n"))
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        return requireNotNull(find(id))
    }
}

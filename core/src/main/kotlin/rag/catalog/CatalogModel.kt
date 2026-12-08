package rag.catalog

import rag.embed.EmbeddingModel
import kotlin.math.roundToLong

/**
 * Hybrid recall@5 on each evaluation set of SPEC §19.4, at one dimension. Averages are rounded to 6 decimals, so
 * models that tie on the sets tie exactly.
 */
data class EvalScores(
    val spanish: Double,
    val esToEn: Double,
    val enToEs: Double,
    val compose: Double,
    val papers: Double,
    val contracts: Double,
    val code: Double,
    val artOfWar: Double,
) {
    init {
        val all = listOf(spanish, esToEn, enToEs, compose, papers, contracts, code, artOfWar)
        require(all.all { it in 0.0..1.0 }) { "recall must be in 0..1: $all" }
    }

    /** Spanish, es→en and en→es. */
    val multilingual: Double get() = round6((spanish + esToEn + enToEs) / 3)

    /** Compose, papers, contracts, code and Art of War. */
    val english: Double get() = round6((compose + papers + contracts + code + artOfWar) / 5)

    /** All eight sets. */
    val overall: Double get() = round6((spanish + esToEn + enToEs + compose + papers + contracts + code + artOfWar) / 8)

    private fun round6(x: Double): Double = (x * 1e6).roundToLong() / 1e6
}

/** A model's license, and whether the app may download the model's files for the user (SPEC §20.1). */
data class ModelLicense(val id: String, val termsUrl: String, val appMayDownload: Boolean) {
    companion object {
        val APACHE_2 = ModelLicense("Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", appMayDownload = true)
        val MIT = ModelLicense("MIT", "https://opensource.org/license/mit", appMayDownload = true)

        /** Use restrictions that pass on to recipients: the user gets the files themselves. */
        val GEMMA = ModelLicense("Gemma", "https://ai.google.dev/gemma/terms", appMayDownload = false)
    }
}

/** Who fetches a build's files: the app, or the user (who then points the app at them). */
enum class Delivery { DOWNLOAD, USER_SUPPLIED }

/** The tokenizer a build needs; each kind is implemented by `embed-onnx` or a plugin module (SPEC §20.1). */
enum class TokenizerKind { WORDPIECE, SENTENCEPIECE_UNIGRAM, SENTENCEPIECE_BPE }

/** How a build's output becomes one vector: the first token, the mean of all tokens, or the export's own output. */
enum class PoolingKind { CLS, MEAN, SENTENCE_EMBEDDING }

/** One file of a build at its pinned revision. The repository may hold this record, never the file. */
data class ModelFile(val path: String, val bytes: Long, val sha256: String) {
    init {
        require(path.isNotBlank() && !path.startsWith("/") && path.split('/').none { it == ".." || it.isEmpty() }) { "bad path '$path'" }
        require(bytes > 0) { "$path: size must be positive" }
        require(SHA256.matches(sha256)) { "$path: sha256 must be 64 lowercase hex characters" }
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/** Where a model comes from on one platform. */
sealed interface ModelSource

/** The desktop: `ollama pull <name>`. [name] keeps Ollama's tag ("qwen3-embedding:0.6b"). */
data class OllamaSource(val name: String) : ModelSource

/**
 * Files for ONNX Runtime (phones), from a Hugging Face repository at a pinned [revision].
 *
 * @param storedName the model name recorded with its vectors: the Ollama model's name only when [parity] ≥ 0.99,
 *   otherwise a variant ("nomic-embed-text@onnx-int8") whose vectors are never mixed with Ollama's (SPEC §15.8).
 * @param parity average cosine to Ollama's vectors at 512 dimensions, as measured; null when not measured.
 * @param minDeviceMemoryBytes the least total RAM a device needs to run it; 0 for any device, including low-RAM ones.
 */
data class FilesSource(
    val storedName: String,
    val repository: String,
    val revision: String,
    val files: List<ModelFile>,
    val modelFile: String,
    val tokenizerFile: String,
    val tokenizer: TokenizerKind,
    val pooling: PoolingKind,
    val delivery: Delivery,
    val parity: Double?,
    val minDeviceMemoryBytes: Long,
) : ModelSource {
    init {
        require(Regex("[0-9a-f]{40}").matches(revision)) { "$storedName: revision must be a 40-character commit" }
        require(files.isNotEmpty() && files.map { it.path }.toSet().size == files.size) { "$storedName: files must be unique and not empty" }
        require(files.any { it.path == modelFile } && files.any { it.path == tokenizerFile }) { "$storedName: modelFile and tokenizerFile must be among the files" }
        require(minDeviceMemoryBytes >= 0) { "$storedName: minDeviceMemoryBytes must not be negative" }
    }

    /** Total size of the files. */
    val bytes: Long get() = files.sumOf { it.bytes }

    /** The repository's page at the pinned revision: where a user gets [Delivery.USER_SUPPLIED] files. */
    val pageUrl: String get() = "https://huggingface.co/$repository/tree/$revision"

    /** Where [file] is downloaded from, at the pinned revision. */
    fun url(file: ModelFile): String = "https://huggingface.co/$repository/resolve/$revision/${file.path}"
}

/**
 * One embedding model in the catalog (SPEC §20.1): its settings, license, measured scores and sources.
 *
 * @param dimensions the model's full output size.
 * @param multilingual true when it was measured to search Spanish and across languages; false for English models.
 * @param scores512 scores at the default 512 dimensions; null when not measured.
 * @param scoresFull scores at [dimensions]; null when not measured.
 */
data class CatalogModel(
    val embedding: EmbeddingModel,
    val dimensions: Int,
    val multilingual: Boolean,
    val license: ModelLicense,
    val scores512: EvalScores?,
    val scoresFull: EvalScores?,
    val sources: List<ModelSource>,
) {
    val name: String get() = embedding.name

    /** The desktop source, if any. */
    val ollama: OllamaSource? get() = sources.filterIsInstance<OllamaSource>().firstOrNull()

    /** Phone builds, in catalog order. */
    val builds: List<FilesSource> get() = sources.filterIsInstance<FilesSource>()
}

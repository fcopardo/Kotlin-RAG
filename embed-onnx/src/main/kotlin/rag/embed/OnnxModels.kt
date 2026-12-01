package rag.embed

import ai.onnxruntime.OrtSession
import rag.catalog.CatalogModel
import rag.catalog.DefaultCatalog
import rag.catalog.FilesSource
import rag.catalog.PoolingKind
import rag.catalog.TokenizerKind
import java.io.File

/**
 * An ONNX build of an embedding model, as files in a directory (SPEC §15.4, §15.9).
 *
 * [storedName] is the model name recorded with the vectors. It's the Ollama name only when the
 * build passed the parity test against Ollama (average cosine ≥ 0.99); otherwise it names the
 * variant, so its vectors are never mixed with Ollama's.
 */
data class OnnxModel(
    val config: EmbeddingModel,
    val storedName: String,
    val pooling: Pooling,
    /** Hugging Face repository the files come from, and the usual directory name under models/. */
    val repository: String,
    val modelFile: String = "onnx/model_quantized.onnx",
    val vocabFile: String = "vocab.txt",
) {
    val directoryName: String get() = repository.substringAfter('/')

    fun open(dir: File, sessionOptions: OrtSession.SessionOptions = OrtSession.SessionOptions()): OnnxEmbedder {
        val model = dir.resolve(modelFile)
        val vocab = dir.resolve(vocabFile)
        require(model.isFile && vocab.isFile) { "$dir needs $modelFile and $vocabFile (from huggingface.co/$repository)" }
        return OnnxEmbedder(model, WordPieceTokenizer.fromVocabFile(vocab), config, storedName, pooling, sessionOptions = sessionOptions)
    }
}

object OnnxModels {
    /**
     * The [OnnxModel] for a catalog build (SPEC §20.1). Only WordPiece builds with CLS or mean pooling run here so far;
     * SentencePiece builds come with the tokenizer plugin (Phase 12 steps 4–5).
     */
    fun of(build: FilesSource, model: CatalogModel): OnnxModel {
        require(build in model.builds) { "${build.storedName} is not a build of ${model.name}" }
        require(build.tokenizer == TokenizerKind.WORDPIECE) { "${build.storedName} needs a ${build.tokenizer} tokenizer" }
        val pooling = when (build.pooling) {
            PoolingKind.CLS -> Pooling.CLS
            PoolingKind.MEAN -> Pooling.MEAN
            PoolingKind.SENTENCE_EMBEDDING -> throw IllegalArgumentException("${build.storedName}: ${build.pooling} pooling isn't supported yet")
        }
        return OnnxModel(model.embedding, build.storedName, pooling, build.repository, build.modelFile, build.tokenizerFile)
    }

    private fun default(build: FilesSource) = of(build, DefaultCatalog.MODELS.single { build in it.builds })

    /** int8 matches Ollama at cosine 0.997: shares vectors with Ollama-built indexes. */
    val MXBAI_EMBED_LARGE_INT8 = default(DefaultCatalog.MXBAI_EMBED_LARGE_INT8)

    /**
     * int8 is at cosine 0.974 to Ollama (q4: 0.856), under the 0.99 bar: its vectors are their own
     * model, built on the desktop with this same file (`rag embed --onnx-dir`), not by Ollama.
     */
    val NOMIC_EMBED_TEXT_INT8 = default(DefaultCatalog.NOMIC_EMBED_TEXT_INT8)

    /** The default catalog's builds that run here (WordPiece). */
    val ALL = listOf(MXBAI_EMBED_LARGE_INT8, NOMIC_EMBED_TEXT_INT8)

    /** The build for a model name: a stored name ("nomic-embed-text@onnx-int8") or a plain one ("nomic-embed-text"). */
    fun forName(name: String): OnnxModel? =
        ALL.firstOrNull { it.storedName == name } ?: ALL.firstOrNull { it.config.name == name.substringBefore('@') }
}

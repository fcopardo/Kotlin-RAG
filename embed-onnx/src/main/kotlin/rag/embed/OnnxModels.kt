package rag.embed

import ai.onnxruntime.OrtSession
import rag.catalog.CatalogModel
import rag.catalog.DefaultCatalog
import rag.catalog.FilesSource
import rag.catalog.PoolingKind
import rag.catalog.TokenizerKind
import java.io.File

/**
 * Tokenizers for ONNX builds, by kind (SPEC §20.1). WordPiece is built in; plugin modules add theirs (the
 * `tokenizer-sentencepiece` module's `SentencePiece.install()`), so this module depends on none of them.
 */
object OnnxTokenizers {
    private val loaders = java.util.concurrent.ConcurrentHashMap<TokenizerKind, (File) -> Tokenizer>()

    init {
        loaders[TokenizerKind.WORDPIECE] = { WordPieceTokenizer.fromVocabFile(it) }
    }

    /** Makes [kind] loadable from its file. Registering again replaces the loader. */
    fun register(kind: TokenizerKind, loader: (File) -> Tokenizer) {
        loaders[kind] = loader
    }

    fun load(kind: TokenizerKind, file: File): Tokenizer = loaders[kind]?.invoke(file)
        ?: throw IllegalStateException("no tokenizer for $kind: add the tokenizer-sentencepiece module and call SentencePiece.install()")
}

/**
 * An ONNX build of an embedding model, as files in a directory (SPEC §15.4, §15.9, §20.1).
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
    /** The tokenizer's file: `vocab.txt` for WordPiece, `tokenizer.json` for SentencePiece builds. */
    val vocabFile: String = "vocab.txt",
    val tokenizer: TokenizerKind = TokenizerKind.WORDPIECE,
    /** Other files the model needs beside it, e.g. `onnx/model_quantized.onnx_data` (external weights). */
    val extraFiles: List<String> = emptyList(),
) {
    val directoryName: String get() = repository.substringAfter('/')

    /** Every file the build needs, relative to its directory. */
    val files: List<String> get() = listOf(modelFile, vocabFile) + extraFiles

    fun open(dir: File, sessionOptions: OrtSession.SessionOptions = OrtSession.SessionOptions()): OnnxEmbedder {
        val missing = files.filterNot { dir.resolve(it).isFile }
        require(missing.isEmpty()) { "$dir needs ${missing.joinToString()} (from huggingface.co/$repository)" }
        val tokens = OnnxTokenizers.load(tokenizer, dir.resolve(vocabFile))
        return OnnxEmbedder(preparedModelFile(dir), tokens, config, storedName, pooling, sessionOptions = sessionOptions)
    }

    /**
     * The graph to load: for a build whose weights are in [extraFiles] (so its graph file is small), a copy rewritten by
     * [GatherFirst] when it has the pattern, made once next to the original as `<name>.gather-first.onnx` (or a
     * `<name>.onnx.plain` marker when it doesn't); otherwise the original. The user's files are never changed; when the
     * folder can't be written, the original is used.
     */
    internal fun preparedModelFile(dir: File): File {
        val original = dir.resolve(modelFile)
        if (extraFiles.isEmpty()) return original
        val fixed = File(original.parentFile, original.name.removeSuffix(".onnx") + ".gather-first.onnx")
        val plain = File(original.parentFile, original.name + ".plain")
        if (fixed.isFile && fixed.lastModified() >= original.lastModified()) return fixed
        if (plain.isFile && plain.lastModified() >= original.lastModified()) return original
        return try {
            val rewritten = GatherFirst.rewrite(original.readBytes())
            if (rewritten == null) {
                plain.writeText("")
                original
            } else {
                val part = File(fixed.path + ".part")
                part.writeBytes(rewritten)
                fixed.delete()
                if (part.renameTo(fixed)) fixed else original
            }
        } catch (e: java.io.IOException) {
            original
        }
    }
}

object OnnxModels {
    /**
     * The [OnnxModel] for a catalog build (SPEC §20.1). SentencePiece builds open once their tokenizer is registered
     * ([OnnxTokenizers]).
     */
    fun of(build: FilesSource, model: CatalogModel): OnnxModel {
        require(build in model.builds) { "${build.storedName} is not a build of ${model.name}" }
        val pooling = when (build.pooling) {
            PoolingKind.CLS -> Pooling.CLS
            PoolingKind.MEAN -> Pooling.MEAN
            PoolingKind.SENTENCE_EMBEDDING -> Pooling.SENTENCE_EMBEDDING
        }
        val extra = build.files.map { it.path }.filter { it != build.modelFile && it != build.tokenizerFile }
        return OnnxModel(model.embedding, build.storedName, pooling, build.repository, build.modelFile, build.tokenizerFile, build.tokenizer, extra)
    }

    private fun default(build: FilesSource) = of(build, DefaultCatalog.MODELS.single { build in it.builds })

    /** int8 matches Ollama at cosine 0.997: shares vectors with Ollama-built indexes. */
    val MXBAI_EMBED_LARGE_INT8 = default(DefaultCatalog.MXBAI_EMBED_LARGE_INT8)

    /**
     * int8 is at cosine 0.974 to Ollama (q4: 0.856), under the 0.99 bar: its vectors are their own
     * model, built on the desktop with this same file (`rag embed --onnx-dir`), not by Ollama.
     */
    val NOMIC_EMBED_TEXT_INT8 = default(DefaultCatalog.NOMIC_EMBED_TEXT_INT8)

    /** Apache default for large phones (SPEC §20.3); parity 0.98, so its own vectors. Needs the SentencePiece plugin. */
    val SNOWFLAKE_ARCTIC_EMBED2_INT8 = default(DefaultCatalog.SNOWFLAKE_ARCTIC_EMBED2_INT8)

    /** User-supplied (Gemma terms); parity 0.992, so it shares vectors with Ollama. Needs the SentencePiece plugin. */
    val EMBEDDINGGEMMA_INT8 = default(DefaultCatalog.EMBEDDINGGEMMA_INT8)

    /** The default catalog's builds. */
    val ALL = listOf(MXBAI_EMBED_LARGE_INT8, NOMIC_EMBED_TEXT_INT8, SNOWFLAKE_ARCTIC_EMBED2_INT8, EMBEDDINGGEMMA_INT8)

    /** The build for a model name: a stored name ("nomic-embed-text@onnx-int8") or a plain one ("nomic-embed-text"). */
    fun forName(name: String): OnnxModel? =
        ALL.firstOrNull { it.storedName == name } ?: ALL.firstOrNull { it.config.name == name.substringBefore('@') }
}

package rag

import com.github.ajalt.clikt.testing.test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.store.SqliteStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** `rag models` (Phase 12 step 2c). Ollama is a closed port here, so no model is pulled. */
@Timeout(30)
class ModelsCommandTest {
    @TempDir
    lateinit var tmp: File

    private val noOllama = "http://127.0.0.1:9"
    private val unreachable = "Ollama is not reachable at $noOllama: its models count as missing."
    private fun db() = File(tmp, "lib.db").path

    /** Two indexed notes; returns their ids, ascending. */
    private fun library(): Pair<Long, Long> {
        File(tmp, "notes").mkdirs()
        File(tmp, "notes/a.md").writeText("# A\n\nFirst point about gardens.\n")
        File(tmp, "notes/b.md").writeText("# B\n\nSecond point about rivers.\n")
        val r = IndexCommand().test("--dir ${File(tmp, "notes").path} --db ${db()} --no-embed")
        assertEquals(0, r.statusCode, r.stderr)
        val ids = SqliteStore(db()).use { s -> s.books().map { it.id }.sorted() }
        return ids[0] to ids[1]
    }

    @Test
    fun `every model, its books, and how to get it`() {
        val (a, b) = library()
        SqliteStore(db()).use { s ->
            s.setEmbedState(a, "embeddinggemma", 512, "complete")
            s.setEmbedState(a, "mxbai-embed-large", 512, "partial")
            s.setEmbedState(b, "embeddinggemma", 512, "partial")
            s.setEmbedState(b, "nomic-embed-text@onnx-int8", 512, "complete")
            s.setEmbedState(b, "custom-model", 512, "complete")
        }
        val r = ModelsCommand().test("--db ${db()} --ollama-url $noOllama")
        assertEquals(0, r.statusCode, r.stderr)
        assertEquals(
            listOf(
                unreachable,
                "embeddinggemma  books $a, $b  partial  missing",
                "    Run: ollama pull embeddinggemma",
                "mxbai-embed-large  books $a  partial  missing",
                "    Run: ollama pull mxbai-embed-large",
                "nomic-embed-text@onnx-int8  books $b  complete  missing",
                "    'nomic-embed-text@onnx-int8' vectors come from an ONNX build: pass --onnx-dir with the files of " +
                    "https://huggingface.co/nomic-ai/nomic-embed-text-v1.5/tree/e9b6763023c676ca8431644204f50c2b100d9aab",
                "custom-model  books $b  complete  missing",
                "    'custom-model' is not in the model catalog",
            ).joinToString("\n"),
            r.stdout.trimEnd(),
        )
    }

    @Test
    fun `an ONNX build is ready when --onnx-dir holds its files`() {
        val (a, _) = library()
        SqliteStore(db()).use { it.setEmbedState(a, "nomic-embed-text@onnx-int8", 512, "complete") }
        val dir = File(tmp, "nomic").apply { resolve("onnx").mkdirs(); resolve("onnx/model_quantized.onnx").writeText("x"); resolve("vocab.txt").writeText("x") }
        val r = ModelsCommand().test("--db ${db()} --ollama-url $noOllama --onnx-dir ${dir.path}")
        assertEquals(listOf(unreachable, "nomic-embed-text@onnx-int8  books $a  complete  ready").joinToString("\n"), r.stdout.trimEnd())

        // Without the vocabulary it is missing again.
        dir.resolve("vocab.txt").delete()
        val missing = ModelsCommand().test("--db ${db()} --ollama-url $noOllama --onnx-dir ${dir.path}")
        assertEquals("nomic-embed-text@onnx-int8  books $a  complete  missing", missing.stdout.trimEnd().lines()[1])
    }

    @Test
    fun `a library without embeddings`() {
        library()
        val r = ModelsCommand().test("--db ${db()} --ollama-url $noOllama")
        assertEquals(listOf(unreachable, "No embeddings.").joinToString("\n"), r.stdout.trimEnd())
    }
}

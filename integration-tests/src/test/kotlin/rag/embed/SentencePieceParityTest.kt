package rag.embed

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Timeout
import rag.sentencepiece.SentencePiece
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The SentencePiece builds through this project's tokenizer and ONNX Runtime against Ollama (Phase 12 step 5; the
 * parity rule of SPEC §15.8 at 512 dimensions). Needs RAG_OLLAMA=1 and RAG_TOKENIZERS_DIR (the downloaded builds,
 * `.qwen-runs/models`). Texts: 50 *Art of War* paragraphs as documents and every Spanish and cross-language evaluation
 * question as queries, each with its model's prefix.
 */
@Tag("ollama")
@Timeout(900)
class SentencePieceParityTest {
    private fun texts(): Pair<List<String>, List<String>> {
        val epub = ZipFile("src/test/resources/epub/sun-tzu_the-art-of-war_lionel-giles.epub")
        val paragraphs = epub.entries().toList().filter { it.name.endsWith(".xhtml") || it.name.endsWith(".html") }.sortedBy { it.name }
            .flatMap { e -> Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).findAll(epub.getInputStream(e).reader().readText()).map { it.groupValues[1] } }
            .map { unescape(it.replace(Regex("<[^>]+>"), "")).trim() }
            .filter { it.length > 200 }
        val docs = paragraphs.filterIndexed { i, _ -> i % maxOf(1, paragraphs.size / 50) == 0 }.take(50)
        val queries = listOf("hp6-es", "cross-es-en", "cross-en-es").flatMap { set ->
            File("src/test/resources/eval/$set.jsonl").readLines().filter { it.trim().startsWith("{") }
                .map { Json.parseToJsonElement(it).jsonObject["query"]!!.jsonPrimitive.content }
        }
        return docs to queries
    }

    private fun unescape(s: String): String = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-z]+);").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") -> String(Character.toChars(e.drop(2).toInt(16)))
            e.startsWith("#") -> String(Character.toChars(e.drop(1).toInt()))
            else -> mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0")[e] ?: m.value
        }
    }

    private fun cut(v: FloatArray, dim: Int): DoubleArray {
        val c = DoubleArray(minOf(dim, v.size)) { v[it].toDouble() }
        val n = sqrt(c.sumOf { it * it })
        return DoubleArray(c.size) { c[it] / n }
    }

    private fun parity(build: OnnxModel, ollamaName: String): Pair<Double, Double> {
        val root = System.getenv("RAG_TOKENIZERS_DIR")
        assumeTrue(System.getenv("RAG_OLLAMA") == "1" && root != null, "needs RAG_OLLAMA=1 and RAG_TOKENIZERS_DIR")
        SentencePiece.install()
        val (docs, queries) = texts()
        val onnx = build.open(File(root!!, build.directoryName))
        val ollama = OllamaEmbedder(build.config.copy(name = ollamaName))
        val mine = onnx.embedDocuments(docs) + queries.map(onnx::embedQuery)
        val theirs = ollama.embedDocuments(docs) + queries.map(ollama::embedQuery)
        onnx.close()
        val cos = mine.zip(theirs).map { (a, b) -> cut(a, 512).zip(cut(b, 512).toList()).sumOf { (x, y) -> x * y } }
        println("${build.storedName}: ${docs.size} documents, ${queries.size} queries; average cosine at 512 dims %.4f, minimum %.4f".format(cos.average(), cos.min()))
        return cos.average() to cos.min()
    }

    @Test
    fun `embeddinggemma passes parity and keeps the Ollama name`() {
        val (avg, _) = parity(OnnxModels.EMBEDDINGGEMMA_INT8, "embeddinggemma")
        assertTrue(avg >= 0.99, "average $avg")
        assertEquals("embeddinggemma", OnnxModels.EMBEDDINGGEMMA_INT8.storedName)
    }

    @Test
    fun `snowflake-arctic-embed2 is close but under the bar, so a variant`() {
        val (avg, _) = parity(OnnxModels.SNOWFLAKE_ARCTIC_EMBED2_INT8, "snowflake-arctic-embed2")
        assertTrue(avg in 0.97..0.99, "average $avg")
        assertTrue('@' in OnnxModels.SNOWFLAKE_ARCTIC_EMBED2_INT8.storedName)
    }
}

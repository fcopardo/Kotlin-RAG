package rag.sentencepiece

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File

/** Reference data from Hugging Face `tokenizers` 0.22.2 (`.qwen-runs/checks/p12-spm-reference.py`), and the real files. */
internal object TestData {
    class Row(val text: String, val ids: List<Int>?, val normalized: String?)

    fun rows(name: String): List<Row> =
        TestData::class.java.getResourceAsStream("/spm/$name.jsonl")!!.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotBlank() }.map {
            val o = Json.parseToJsonElement(it).jsonObject
            Row(o["text"]!!.jsonPrimitive.content, o["ids"]?.jsonArray?.map { i -> i.jsonPrimitive.int }, o["normalized"]?.jsonPrimitive?.content)
        }

    /** `$RAG_TOKENIZERS_DIR/<dir>/tokenizer.json`; the test is skipped without it (the files are never in the repository). */
    fun tokenizerJson(dir: String): File {
        val root = System.getenv("RAG_TOKENIZERS_DIR")
        assumeTrue(root != null, "RAG_TOKENIZERS_DIR not set")
        val f = File(root!!, "$dir/tokenizer.json")
        assumeTrue(f.isFile, "$f missing")
        return f
    }

    const val XLMR = "snowflake-arctic-embed-l-v2.0"
    const val GEMMA = "embeddinggemma-300m-ONNX"

    fun show(s: String) = s.replace("\n", "\\n").replace("\t", "\\t").take(60)
}

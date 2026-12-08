package rag.android

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.embed.OnnxModels
import rag.sentencepiece.SentencePiece
import rag.sentencepiece.SentencePieceTokenizer
import java.io.File
import kotlin.math.sqrt
import kotlin.test.assertTrue

/**
 * Phase 12 step 5 on a phone: one SentencePiece build (`-e ragModel <stored name>`, files under `-e ragModelsDir`), run
 * in its own process so its memory peak is its own. Measures loading the tokenizer, opening the model, embedding, and
 * checks the vectors against Ollama's (assets `p12/ref-<model>.json`, 512 dimensions).
 */
@RunWith(AndroidJUnit4::class)
class MultilingualModelDeviceTest {
    private val args get() = InstrumentationRegistry.getArguments()

    private fun peakKb(): Long = File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.filter(Char::isDigit).toLong()
    private fun heapMb(): Double { Runtime.getRuntime().gc(); return (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0 }

    private fun cut(v: FloatArray): DoubleArray {
        val c = DoubleArray(512) { v[it].toDouble() }
        val n = sqrt(c.sumOf { it * it })
        return DoubleArray(512) { c[it] / n }
    }

    @Test
    fun loadEmbedAndCompare() {
        val name = args.getString("ragModel"); val root = args.getString("ragModelsDir")
        assumeTrue("ragModel and ragModelsDir not set", name != null && root != null)
        SentencePiece.install()
        val build = OnnxModels.ALL.single { it.storedName == name }
        val dir = File(root!!, build.directoryName)
        assumeTrue("${build.files} missing in $dir", build.files.all { dir.resolve(it).isFile })
        val ollamaName = build.storedName.substringBefore('@')
        val ref = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("p12/ref-$ollamaName.json").reader().readText())
            .getJSONArray("texts").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

        val heap0 = heapMb(); val pss0 = Debug.getPss()
        var t = SystemClock.elapsedRealtime()
        val tokenizer = SentencePieceTokenizer.load(dir.resolve(build.vocabFile))
        val tokenizerMs = SystemClock.elapsedRealtime() - t
        val tokenizerHeap = heapMb() - heap0
        tokenizer.encode("warm")

        t = SystemClock.elapsedRealtime()
        val tier = RagModels.tier(RagModels.memory(InstrumentationRegistry.getInstrumentation().targetContext))
        val embedder = build.open(dir, RagModels.sessionOptions(tier))
        embedder.embedQuery("warm up")
        val openMs = SystemClock.elapsedRealtime() - t

        val docs = ref.filter { !it.getBoolean("query") }
        t = SystemClock.elapsedRealtime()
        val docVectors = docs.map { embedder.embedDocuments(listOf(it.getString("text"))).single() }
        val msPerDoc = (SystemClock.elapsedRealtime() - t).toDouble() / docs.size
        val queryVectors = ref.filter { it.getBoolean("query") }.map { embedder.embedQuery(it.getString("text")) }
        val pss1 = Debug.getPss(); val peak = peakKb()
        embedder.close()

        val mine = docVectors + queryVectors
        val theirs = docs + ref.filter { it.getBoolean("query") }
        val cos = mine.zip(theirs).map { (v, r) ->
            val a = cut(v); val b = r.getJSONArray("v")
            (0 until 512).sumOf { a[it] * b.getDouble(it) }
        }
        Log.i(
            "RagMultilingual",
            ("$name: tokenizer %d ms (+%.0f MB heap), open %d ms, %.0f ms per paragraph, PSS %d→%d MB, peak RSS %d MB, " +
                "cosine to Ollama at 512: average %.4f, minimum %.4f, tier $tier").format(
                tokenizerMs, tokenizerHeap, openMs, msPerDoc, pss0 / 1024, pss1 / 1024, peak / 1024, cos.average(), cos.min(),
            ),
        )
        val bar = if ('@' in build.storedName) 0.97 else 0.99
        assertTrue(cos.average() >= bar, "average cosine ${cos.average()} under $bar")
    }
}

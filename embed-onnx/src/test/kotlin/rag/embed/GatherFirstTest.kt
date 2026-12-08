package rag.embed

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.catalog.TokenizerKind
import java.io.File
import java.nio.LongBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [GatherFirst] (Phase 12 step 5y) on tiny graphs made for it, then embeddinggemma's real graph. */
@Timeout(60)
class GatherFirstTest {
    @TempDir
    lateinit var tmp: File

    private fun graph(name: String) = javaClass.getResourceAsStream("/graphs/$name.pb")!!.readBytes()

    /** "name: inputs -> outputs" per node, in order. */
    private fun nodes(model: ByteArray): List<String> {
        val g = Proto.parse(model).single { it.number == 7 }
        return Proto.parse(g.bytes).filter { it.number == 1 }.map { n ->
            val f = Proto.parse(n.bytes)
            "${f.first { it.number == 3 }.string()}: ${f.filter { it.number == 1 }.map { it.string() }} -> ${f.filter { it.number == 2 }.map { it.string() }}"
        }
    }

    private fun run(model: ByteArray, ids: LongArray): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        env.createSession(model).use { s ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { t ->
                s.run(mapOf("ids" to t)).use { r ->
                    @Suppress("UNCHECKED_CAST")
                    return (r.get(0).value as Array<Array<FloatArray>>)[0].flatMap { it.toList() }.toFloatArray()
                }
            }
        }
    }

    @Test
    fun `the lookup comes first and the numbers stay the same`() {
        val original = graph("dq-gather")
        val rewritten = assertNotNull(GatherFirst.rewrite(original))
        assertEquals(
            listOf("gather: [table_q, ids] -> [emb_gathered]", "dq: [emb_gathered, table_scale, table_zp] -> [emb]", "relu: [emb] -> [out]"),
            nodes(rewritten),
        )
        val ids = longArrayOf(0, 3, 9, 3, 1)
        assertContentEquals(run(original, ids), run(rewritten, ids))
        // Everything but the graph is as it was.
        assertEquals(Proto.parse(original).filter { it.number != 7 }, Proto.parse(rewritten).filter { it.number != 7 })
    }

    @Test
    fun `without a zero point`() {
        val rewritten = assertNotNull(GatherFirst.rewrite(graph("dq-gather-nozp")))
        assertEquals("dq: [emb_gathered, table_scale] -> [emb]", nodes(rewritten)[1])
        assertContentEquals(run(graph("dq-gather-nozp"), longArrayOf(2, 4)), run(rewritten, longArrayOf(2, 4)))
    }

    @Test
    fun `graphs it must leave alone`() {
        assertNull(GatherFirst.rewrite(graph("dq-perrow")), "per-row scales")
        assertNull(GatherFirst.rewrite(graph("dq-shared")), "the table is also a graph output")
        assertNull(GatherFirst.rewrite(graph("gather-dq")), "already gather-first")
    }

    @Test
    fun `an ONNX build with external weights is opened through a rewritten copy, made once`() {
        val dir = File(tmp, "m").apply { mkdirs() }
        dir.resolve("model.onnx").writeBytes(graph("dq-gather"))
        dir.resolve("vocab.txt").writeText("x")
        dir.resolve("model.onnx_data").writeText("x")
        val m = OnnxModel(EmbeddingModel("t"), "t", Pooling.MEAN, "org/t", "model.onnx", "vocab.txt", TokenizerKind.WORDPIECE, listOf("model.onnx_data"))
        val fixed = m.preparedModelFile(dir)
        assertEquals("model.gather-first.onnx", fixed.name)
        val stamp = fixed.lastModified()
        Thread.sleep(20)
        assertEquals(fixed, m.preparedModelFile(dir))
        assertEquals(stamp, fixed.lastModified(), "made once")
        // A graph without the pattern: the original, remembered with a marker.
        dir.resolve("model.onnx").writeBytes(graph("gather-dq")); dir.resolve("model.onnx").setLastModified(stamp + 10_000)
        assertEquals(dir.resolve("model.onnx"), m.preparedModelFile(dir))
        assertTrue(dir.resolve("model.onnx.plain").isFile)
        // Weights inside the graph file: never read here.
        assertEquals(dir.resolve("model.onnx"), m.copy(extraFiles = emptyList()).preparedModelFile(dir))
    }

    @Test
    fun `embeddinggemma's graph has the pattern once`() {
        val root = System.getenv("RAG_TOKENIZERS_DIR")
        assumeTrue(root != null, "RAG_TOKENIZERS_DIR not set")
        val file = File(root!!, "embeddinggemma-300m-ONNX/onnx/model_quantized.onnx")
        assumeTrue(file.isFile)
        val original = file.readBytes()
        val rewritten = assertNotNull(GatherFirst.rewrite(original))
        val before = nodes(original); val after = nodes(rewritten)
        assertEquals(before.size, after.size)
        assertEquals(2, (after - before.toSet()).size, "two nodes rewritten")
        assertEquals(2, (before - after.toSet()).size)
        assertTrue(after.any { it.startsWith("/model/embed_tokens/Gather: [model.embed_tokens.weight_quantized, ") }, after.take(5).toString())
        assertNull(GatherFirst.rewrite(rewritten), "nothing left to rewrite")
    }
}

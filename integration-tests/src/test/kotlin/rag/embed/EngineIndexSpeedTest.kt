package rag.embed

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.index.Indexer
import rag.platform.jvm.index
import rag.sentencepiece.SentencePiece
import rag.store.SqliteStore
import java.io.File
import kotlin.test.Test

/**
 * The JVM side of the Phase 12 step 6 diagnosis: the same book through [Indexer] with the same ONNX build, the baseline
 * for [rag.android.EngineIndexSpeedDeviceTest]. Needs RAG_TOKENIZERS_DIR; RAG_SPEED_MODEL picks the build (embeddinggemma).
 */
@Timeout(1800)
class EngineIndexSpeedTest {
    @TempDir
    lateinit var tmp: File

    @Test
    fun `one book, timed per batch`() {
        val root = System.getenv("RAG_TOKENIZERS_DIR")
        assumeTrue(root != null && System.getenv("RAG_SPEED_MODEL") != null, "needs RAG_TOKENIZERS_DIR and RAG_SPEED_MODEL")
        SentencePiece.install()
        val build = OnnxModels.ALL.single { it.storedName == System.getenv("RAG_SPEED_MODEL") }
        val embedder = build.open(File(root!!, build.directoryName))
        val book = File("src/test/resources/epub/sun-tzu_the-art-of-war_lionel-giles.epub")
        val marks = ArrayList<Pair<Long, Int>>()
        val t0 = System.nanoTime()
        SqliteStore(File(tmp, "speed.db").path).use { store ->
            Indexer(store).index(book, embedder = embedder) { done, _ -> marks += (System.nanoTime() - t0) / 1_000_000 to done }
        }
        embedder.close()
        val (firstT, firstDone) = marks.first(); val (lastT, lastDone) = marks.last()
        println(
            "${build.storedName}: ${book.name}, $lastDone paragraphs in %.1f s; first batch after %.1f s; then %.0f ms per paragraph (JVM, M2 Max)"
                .format(lastT / 1000.0, firstT / 1000.0, (lastT - firstT).toDouble() / (lastDone - firstDone)),
        )
    }
}

package rag

import rag.search.EvalQuestion
import rag.search.Evaluation
import rag.search.Mode
import rag.search.Searcher
import java.io.File

/**
 * Phase 13 step 0: writes each evaluation question's top hybrid hits for re-ranking experiments, when the folder
 * `RAG_DUMP_CANDIDATES` is set (otherwise does nothing). One JSON line per question in `<folder>/<set>.jsonl`: the
 * question, and per hit its rank, match type, paragraph text and whether it answers the question
 * ([Evaluation.answers], and only hits from [answerBookId] can when it is set).
 */
object CandidateDump {
    fun write(set: String, searcher: Searcher, questions: List<EvalQuestion>, bookId: Long? = null, answerBookId: Long? = bookId, k: Int = 20) {
        val dir = System.getenv("RAG_DUMP_CANDIDATES")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, "$set.jsonl").bufferedWriter().use { out ->
            for (q in questions) {
                val hits = searcher.search(q.query, k, bookId, Mode.HYBRID)
                val items = hits.mapIndexed { i, h ->
                    val answers = (answerBookId == null || h.bookId == answerBookId) && Evaluation.answers(h, q)
                    """{"rank":${i + 1},"match":"${h.matchType}","summary":${h.summary != null},"answers":$answers,"text":${str(h.summary ?: h.paragraph.text)}}"""
                }
                out.write("""{"set":${str(set)},"id":${str(q.id)},"kind":${str(q.kind)},"query":${str(q.query)},"hits":[${items.joinToString(",")}]}""")
                out.newLine()
            }
        }
    }

    private fun str(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}

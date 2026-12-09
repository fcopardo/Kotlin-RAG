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
 *
 * With `RAG_REWRITE_MODEL` (an Ollama generation model, e.g. `llama3.2:3b`), each question also gets 3 rewrites and a
 * hypothetical answer ([rag.rewrite.LlmRewriter]); each is searched the same way and written under `variants`, with
 * the generation time in `gen_ms` (Phase 13 step 5). Every hit carries its paragraph id (`pid`) so lists can be fused.
 */
object CandidateDump {
    fun write(set: String, searcher: Searcher, questions: List<EvalQuestion>, bookId: Long? = null, answerBookId: Long? = bookId, k: Int = 20) {
        val dir = System.getenv("RAG_DUMP_CANDIDATES")?.let(::File) ?: return
        dir.mkdirs()
        val rewriter = System.getenv("RAG_REWRITE_MODEL")?.takeIf { it.isNotBlank() }
            ?.let { rag.rewrite.LlmRewriter(rag.summarize.OllamaSummarizer(it)::complete) }
        File(dir, "$set.jsonl").bufferedWriter().use { out ->
            for (q in questions) {
                fun hits(query: String) = searcher.search(query, k, bookId, Mode.HYBRID).mapIndexed { i, h ->
                    val answers = (answerBookId == null || h.bookId == answerBookId) && Evaluation.answers(h, q)
                    """{"rank":${i + 1},"pid":${str("${h.bookId}:${h.paragraph.unitKey}")},"match":"${h.matchType}","summary":${h.summary != null},"answers":$answers,"text":${str(h.summary ?: h.paragraph.text)}}"""
                }.joinToString(",")
                var variants = ""
                if (rewriter != null) {
                    val t0 = System.nanoTime()
                    val rewrites = rewriter.rewrites(q.query, 3)
                    val t1 = System.nanoTime()
                    val hyde = rewriter.hypotheticalAnswer(q.query)
                    val t2 = System.nanoTime()
                    val lists = rewrites.map { "rewrite" to it } + listOfNotNull(hyde?.let { "hyde" to it })
                    variants = ""","gen_ms":{"rewrites":${(t1 - t0) / 1_000_000},"hyde":${(t2 - t1) / 1_000_000}},"variants":[""" +
                        lists.joinToString(",") { (kind, text) -> """{"kind":"$kind","text":${str(text)},"hits":[${hits(text)}]}""" } + "]"
                }
                out.write("""{"set":${str(set)},"id":${str(q.id)},"kind":${str(q.kind)},"query":${str(q.query)},"hits":[${hits(q.query)}]$variants}""")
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

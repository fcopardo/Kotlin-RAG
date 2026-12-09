package rag.rewrite

/**
 * Other wordings of a question, for searching it several ways and fusing the results (SPEC §21.3, Phase 13). Pure
 * interface: the text comes from a language model behind [LlmRewriter]'s `complete`, so it is tested without one.
 */
interface QueryRewriter {
    /** Up to [n] rewrites of [query], in its language; never [query] itself; empty when none could be made. */
    fun rewrites(query: String, n: Int = 3): List<String>

    /** A short passage that would answer [query] (searched as if it were the question); null when none could be made. */
    fun hypotheticalAnswer(query: String): String?
}

/**
 * [QueryRewriter] over a text-generation call, e.g. `OllamaSummarizer(model)::complete`.
 *
 * @param complete generates text from a system prompt, a prompt and a token limit; may throw (model missing,
 *   unreachable), which this class turns into "nothing made".
 *
 * Rules for [rewrites]:
 * 1. Call `complete(REWRITE_SYSTEM, rewritePrompt(query, n), 60 * n)` once.
 * 2. Split its answer into lines. For each line: trim it; remove a leading number or bullet followed by spaces
 *    (`1.`, `2)`, `-`, `*`, `•`); remove one pair of surrounding quotes (`"…"`, `“…”`, `'…'`); trim again.
 * 3. Drop a line that is empty, that ends with `:` (a preamble such as "Here are three ways:"), or that equals [query]
 *    ignoring case, surrounding spaces and a trailing `?`.
 * 4. Keep the first occurrence of lines that are equal ignoring case; return the first [n].
 * 5. If `complete` throws any exception, return an empty list. [n] < 1 returns an empty list without calling it.
 *
 * Rules for [hypotheticalAnswer]:
 * 1. Call `complete(HYDE_SYSTEM, hydePrompt(query), 150)` once.
 * 2. Return its answer trimmed; null if that is empty, or if `complete` throws any exception.
 */
class LlmRewriter(private val complete: (system: String, prompt: String, maxTokens: Int) -> String) : QueryRewriter {
    private val listPrefix = Regex("^(?:\\d+[.)]|[-*•])\\s+")

    override fun rewrites(query: String, n: Int): List<String> {
        if (n < 1) return emptyList()
        val answer = try {
            complete(REWRITE_SYSTEM, rewritePrompt(query, n), 60 * n)
        } catch (_: Exception) {
            return emptyList()
        }
        val seen = mutableSetOf<String>()
        val result = mutableListOf<String>()
        for (raw in answer.lines()) {
            val line = clean(raw)
            if (line.isEmpty() || line.endsWith(":") || isQuery(line, query)) continue
            if (seen.add(line.lowercase())) result += line
        }
        return result.take(n)
    }

    override fun hypotheticalAnswer(query: String): String? {
        val answer = try {
            complete(HYDE_SYSTEM, hydePrompt(query), 150)
        } catch (_: Exception) {
            return null
        }
        val trimmed = answer.trim()
        return if (trimmed.isEmpty()) null else trimmed
    }

    /** Trims a line, removes one leading number or bullet, one pair of surrounding quotes, and trims again. */
    private fun clean(line: String): String = unquote(line.trim().replaceFirst(listPrefix, "")).trim()

    /** Removes one pair of surrounding quotes when the text both starts and ends with `"…"`, `“…”` or `'…'`. */
    private fun unquote(text: String): String {
        if (text.length < 2) return text
        val quoted = (text.first() == '"' && text.last() == '"') ||
            (text.first() == '\u201C' && text.last() == '\u201D') ||
            (text.first() == '\'' && text.last() == '\'')
        return if (quoted) text.substring(1, text.length - 1) else text
    }

    /** True when [line] equals [query] ignoring case, surrounding spaces and a trailing `?`. */
    private fun isQuery(line: String, query: String): Boolean =
        line.trim().trimEnd('?').trimEnd().equals(query.trim().trimEnd('?').trimEnd(), ignoreCase = true)

    companion object {
        const val REWRITE_SYSTEM = "You rewrite search questions. Answer with the rewrites only, one per line, " +
            "without numbering or explanations, in the same language as the question."
        const val HYDE_SYSTEM = "You write short passages that answer questions, as a book would. Answer with the " +
            "passage only, in the same language as the question."

        fun rewritePrompt(query: String, n: Int) = "Write $n different ways to ask this question, with different words and the same meaning:\n$query"

        fun hydePrompt(query: String) = "Write a passage of 2 or 3 sentences that answers this question:\n$query"
    }
}

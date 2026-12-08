package rag.catalog

import rag.store.BookRow

/**
 * Which model's vectors a search uses while a library changes model (SPEC §20.1, Phase 12 step 7). The model the
 * policy wants is used once its vectors are complete; until then the old vectors keep searching. Pure; decided from the
 * books' stored vectors alone, so nothing about the switch is stored.
 */
object ModelSwitch {
    /**
     * Rules, with `E` = the books of [books] that have at least one [rag.store.BookModel] (books indexed without vectors
     * don't count), and `complete(m)` = how many books of `E` have a model `m` with status `"complete"`:
     * 1. [wanted] null: null (keyword search).
     * 2. `E` empty: [wanted].
     * 3. Every book of `E` has [wanted] complete: [wanted].
     * 4. Otherwise, among the stored names (other than [wanted]) that some book of `E` has complete and for which
     *    [available] is true, take the one with the largest `complete(m)` (ties: the name first in alphabetical order).
     *    If its `complete(m)` is larger than `complete(wanted)`, return it.
     * 5. Otherwise [wanted].
     * [available] is called at most once per stored name.
     */
    fun searchModel(wanted: String?, books: List<BookRow>, available: (String) -> Boolean): String? {
        // Rule 1: wanted null → null
        if (wanted == null) return null

        // E = books that have at least one BookModel
        val e = books.filter { it.models.isNotEmpty() }
        // Rule 2: E empty → wanted
        if (e.isEmpty()) return wanted

        fun complete(m: String) = e.count { b -> b.models.any { it.model == m && it.status == "complete" } }

        // Rule 3: every book of E has wanted complete → wanted
        val wantedCount = complete(wanted)
        if (wantedCount == e.size) return wanted

        // Rule 4: among other stored names that some book has complete and available, take the one with largest complete(m),
        // ties: alphabetically first name. If its complete(m) > complete(wanted), return it.
        val others = e.flatMap { b -> b.models.filter { it.status == "complete" }.map { it.model } }
            .distinct().filter { it != wanted }.sorted()

        val best = others.filter { available(it) }
            .maxWithOrNull(compareBy<String> { complete(it) }.thenByDescending { it })

        return if (best != null && complete(best) > wantedCount) best else wanted
    }

    /**
     * The stored names whose vectors can be removed from the library without taking away what any search uses
     * (SPEC §20.1, Phase 12 step 7d): what an app offers to free once a switch has finished. Pure.
     *
     * Rules, with `needed(b)` = the stored names the policy wants for book `b`:
     * 1. Candidates: every stored name some book of [books] has a [rag.store.BookModel] for, whatever its status.
     * 2. A candidate `m` is droppable when both hold:
     *    a. no book of [books] needs it (`m !in needed(b)` for every `b`), and
     *    b. every book that has `m` has each of its own `needed(b)` models with status `"complete"` (the switch is
     *       over for that book). Books that don't have `m` don't matter here.
     * 3. The result is sorted by name, each name once.
     * [needed] is called at most once per book.
     */
    fun droppable(books: List<BookRow>, needed: (BookRow) -> Set<String>): List<String> {
        // Rule 1: every stored name some book has, whatever its status; rule 3: sorted, each name once
        val candidates = books.flatMap { b -> b.models.map { bm -> bm.model } }.distinct().sorted()
        if (candidates.isEmpty()) return emptyList()

        // Rules 2a and 2b read [needed] once per book, in the order of [books]
        val wants = books.map { needed(it) }

        return candidates.filter { m ->
            // Rule 2a: no book of the library needs it
            wants.none { m in it } && books.withIndex().all { (i, b) ->
                // Rule 2b: a book that has it has each of its own needed models complete, so its switch is over
                b.models.none { bm -> bm.model == m } || wants[i].all { n -> b.model(n)?.status == "complete" }
            }
        }
    }
}

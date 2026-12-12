package rag.search

import kotlinx.serialization.Serializable
import rag.DocumentKinds
import rag.RagException
import rag.embed.Embedder
import rag.embed.Quantizer
import rag.embed.Vectors
import rag.extract.Normalizer
import rag.index.UnitKind
import rag.language.DocumentLanguages
import rag.language.LanguageDetector
import rag.language.KeywordAnalysis
import rag.platform.defaultPlatform
import rag.store.BookRow
import rag.store.SqliteStore
import rag.store.StoredUnit
import rag.summarize.Subjects
import rag.util.BinaryHeap

enum class Mode { HYBRID, LEXICAL, VECTOR }

enum class MatchType { EXACT_BOOK, EXACT_CHAPTER, EXACT_PARAGRAPH, EXACT_PHRASE, LEXICAL, VECTOR, HYBRID, SUMMARY }

/** Pages are ordinals into the book's pages; labels are what to cite ("13", "xii", "loc 4"). */
@Serializable
data class UnitRef(
    val unitKey: String,
    val text: String,
    val pageStart: Int,
    val pageEnd: Int,
    val pageStartLabel: String,
    val pageEndLabel: String,
)

@Serializable
data class ChapterRef(
    val number: Int,
    val title: String,
    val pageStart: Int,
    val pageEnd: Int,
    val unitKey: String,
    val pageStartLabel: String,
    val pageEndLabel: String,
)

/** One search result (SPEC §8.2). The JSON form is the contract for LLM tools. */
@Serializable
data class Hit(
    val score: Double,
    val matchType: MatchType,
    val phrase: UnitRef,
    val paragraph: UnitRef,
    val chapter: ChapterRef,
    val bookId: Long,
    val bookTitle: String?,
    /** "pdf", "print", "location" or "file": how to read the page labels (SPEC §16.5, §18.2). */
    val pageKind: String,
    /** The kind of the document hit: "book", "paper", "contract" or "code" (SPEC §18.3). */
    val kind: String,
    val summary: String? = null,
    /** For SUMMARY hits: "section", "group", "chapter" or "book". */
    val summaryLevel: String? = null,
    /** ISO 639 code of the document's language (SPEC §19.4): "en", "es"…, "und" if unknown, "zxx" for code. */
    val language: String = "und",
)

/**
 * Search (SPEC §8.3): exact hash lookup, BM25 over paragraphs, binary-then-int8 vector search,
 * reciprocal rank fusion, then the closest phrase inside each paragraph.
 *
 * Memory: only the binary vectors of searched books (64 bytes per paragraph at 512 dims) and the
 * text of at most [textCacheBooks] books stay in RAM.
 */
class Searcher(
    private val store: SqliteStore,
    private val embedder: Embedder?,
    private val textCacheBooks: Int = 2,
    private val warn: (String) -> Unit = { defaultPlatform.log.warn("Warning: $it") },
    /** Weight of the keyword list in the fusion (SPEC §8.3); the vector list has 1. */
    private val lexicalWeight: Double = LEXICAL_WEIGHT,
    /** Reciprocal rank fusion constant: smaller makes rank matter more (SPEC §8.3). */
    private val rrfK: Int = RRF_K,
    /** Whether summaries (SPEC §5.7) take part in search when a book has them. */
    private val includeSummaries: Boolean = true,
    /** Multiplies the fused score of front-matter (chapter 0) and boilerplate-chapter paragraphs; 1 turns it off (SPEC §8.3, §22). */
    private val frontMatterWeight: Double = FRONT_MATTER_WEIGHT,
    /** Weight of the summary list in the fusion (SPEC §8.3). */
    private val summaryWeight: Double = SUMMARY_WEIGHT,
    /** At most this many SUMMARY hits per query, so passages aren't crowded out. */
    private val maxSummaryHits: Int = MAX_SUMMARY_HITS,
    /**
     * A book embedded with another model than [embedder]'s: false throws [RagException.ModelMismatch]
     * (the CLI); true searches that book by keywords only, with a warning (phones whose tier model
     * differs from the one a copied index was built with, SPEC §15.9).
     */
    private val keywordsOnModelMismatch: Boolean = false,
    /**
     * RAM for cached 1-bit vectors (paragraphs and summaries, least recently used first out). Books
     * beyond it are read from SQLite on each query instead, so memory stays flat as books are added.
     */
    private val bitsCacheBytes: Long = BITS_CACHE_BYTES,
    /**
     * Cosine from which a subject filter matches a book's subject by meaning (SPEC §8.5). Null uses
     * the calibrated value for the embedder's model ([SUBJECT_MATCH]); without one, names only.
     */
    private val subjectMatch: Double? = null,
    /**
     * The language queries are written in when a search doesn't say (SPEC §19.4): counts as the caller stating it.
     * Null: a one-language search uses that language, else the query's detected language, else English.
     */
    private val defaultLanguage: String? = null,
) {
    private val mismatchWarned = HashSet<Long>()

    private val texts = object : LinkedHashMap<Long, String>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>) = size > textCacheBooks
    }
    private val bitsCache = BitsCache(bitsCacheBytes)
    private val pageLabels = HashMap<Long, List<String>>()

    private class BinaryIndex(val unitIds: LongArray, val bits: Array<LongArray>) {
        /** Approximate heap size: ids, plus each vector's longs and array header. */
        val bytes: Long = unitIds.size * 8L + bits.sumOf { it.size * 8L + 16 }
    }

    /** LRU of binary indexes, bounded by their total size in bytes. */
    private class BitsCache(private val maxBytes: Long) {
        private val entries = LinkedHashMap<String, BinaryIndex>(16, 0.75f, true)
        private var bytes = 0L

        fun get(key: String, load: () -> BinaryIndex): BinaryIndex {
            entries[key]?.let { return it }
            val index = load()
            if (index.bytes > maxBytes) return index // too big to keep: used for this query only
            entries[key] = index
            bytes += index.bytes
            val it = entries.entries.iterator()
            while (bytes > maxBytes && it.hasNext()) {
                val eldest = it.next()
                if (eldest.key == key) continue
                bytes -= eldest.value.bytes
                it.remove()
            }
            return index
        }

        val size: Long get() = bytes
    }

    /** Bytes of 1-bit vectors cached right now (for tests and memory reports). */
    val cachedBitsBytes: Long get() = bitsCache.size

    /**
     * [terms]: the any-term query for the English keyword tables; [termsX]: for the other languages' tables, in the
     * query's language (null when no book in scope uses them); [languages]: each book in scope's language.
     */
    private class QueryContext(
        val text: String,
        val terms: String?,
        val vector: FloatArray?,
        val termsX: String? = null,
        val languages: Map<Long, String> = emptyMap(),
    )

    /**
     * The language [query] is written in (SPEC §19.4): the caller's [stated] one, else [defaultLanguage], else the only
     * language searched (code aside), else the only language of the [books] in scope, else the detected one, else
     * English.
     */
    private fun queryLanguage(query: String, stated: String?, wanted: Set<String>?, books: List<BookRow>): String =
        stated?.let(DocumentLanguages::normalize)
            ?: defaultLanguage?.let(DocumentLanguages::normalize)
            ?: wanted?.filter { it != DocumentLanguages.NONE }?.singleOrNull()
            ?: books.map { it.language }.filter { it != DocumentLanguages.NONE && it != LanguageDetector.UNDETERMINED }.distinct().singleOrNull()
            ?: LanguageDetector.detect(query).takeIf { it != LanguageDetector.UNDETERMINED }
            ?: "en"

    private fun context(query: String, vector: FloatArray?, books: List<BookRow>, stated: String?, wanted: Set<String>?): QueryContext {
        val other = books.any { !KeywordAnalysis.usesEnglishTables(it.language) }
        val termsX = if (other) KeywordAnalysis.anyTerm(query, queryLanguage(query, stated, wanted, books)) else null
        return QueryContext(query, FtsQuery.anyTerm(query), vector, termsX, books.associate { it.id to it.language })
    }

    /**
     * @param subject only books about this (SPEC §8.5): a subject named by these words, or close in
     *   meaning to one of the book's subjects when there's an embedder ("android" finds "Jetpack Compose").
     */
    fun search(
        query: String,
        k: Int = 5,
        bookId: Long? = null,
        mode: Mode = Mode.HYBRID,
        subject: String? = null,
        /** Only documents of this kind: "book", "paper", "contract", "code" (SPEC §18.3). */
        kind: String? = null,
        /** Only documents in these languages (ISO 639 codes); code projects ("zxx") always match. Null: all (SPEC §19.4). */
        languages: Collection<String>? = null,
        /** The language [query] is written in, for keyword search in other languages than English (SPEC §19.4). */
        queryLanguage: String? = null,
    ): List<Hit> {
        require(k > 0) { "k must be positive" }
        val inScope = if (bookId != null) listOfNotNull(store.book(bookId)) else store.books()
        val wanted = languageSet(languages)
        val all = inScope.filter { (kind == null || it.kind == kind) && inLanguages(it, wanted) }
        val books = if (subject == null) all else booksAbout(subject, all.map { it.id }.toSet()).let { ids -> all.filter { it.id in ids } }
        if (books.isEmpty()) return emptyList()
        val n = maxOf(4 * k, 20)

        val vector = if (mode == Mode.LEXICAL) null else queryVector(query, books, required = mode == Mode.VECTOR)
        val context = context(query, vector, books, queryLanguage, wanted)

        val bookIds = if (books.size < inScope.size) books.map { it.id } else null
        return rankHits(query, books, vector, context.terms, bookId, k, n, mode, context, bookIds)
    }

    /**
     * The best [kPerKind] hits of each kind of document, searched separately (plan "Phase 9 app update", step 1):
     * "coroutines" returns the book's passages and the code's functions side by side, and one kind never crowds
     * another out. Kinds come in the order of `DocumentKinds.ALL` (book, paper, contract, code); a kind with no
     * hits is left out. [kinds] = the kinds to search (null: every kind in the database).
     *
     * **What it must give.** For every kind K, exactly what `search(query, kPerKind, mode = mode, subject = subject,
     * kind = K)` gives (same hits, same order, same scores), but with the query embedded once for all kinds, not
     * once per kind.
     *
     * **How.** Move the part of [search] that ranks once the query's vector and keyword terms are known into a
     * private function that takes them (with the books to rank) as arguments; [search] then calls it once, and this
     * function builds the vector and terms once and calls it per kind with that kind's books. Build the vector from
     * all the books being searched, so the model check covers every kind.
     */
    fun searchByKind(
        query: String,
        kPerKind: Int = 3,
        kinds: List<String>? = null,
        mode: Mode = Mode.HYBRID,
        subject: String? = null,
        /** Only documents in these languages, as in [search]. */
        languages: Collection<String>? = null,
        /** The language [query] is written in, as in [search]. */
        queryLanguage: String? = null,
    ): Map<String, List<Hit>> {
        require(kPerKind > 0) { "kPerKind must be positive" }

        // 1. Determine all books in scope (all books in the languages asked for, narrowed by subject).
        val wanted = languageSet(languages)
        val allBooks = store.books().filter { inLanguages(it, wanted) }
        val booksInScope = if (subject == null) allBooks
        else booksAbout(subject, allBooks.map { it.id }.toSet()).let { ids -> allBooks.filter { it.id in ids } }
        if (booksInScope.isEmpty()) return emptyMap()

        // 2. Build the query vector and keyword terms once over all books in scope.
        val vector = if (mode == Mode.LEXICAL) null else queryVector(query, booksInScope, required = mode == Mode.VECTOR)
        val context = context(query, vector, booksInScope, queryLanguage, wanted)
        val terms = context.terms

        // 3. Determine which kinds to search, in DocumentKinds.ALL order, narrowed by [kinds].
        val searchKinds = if (kinds == null) DocumentKinds.ALL
        else DocumentKinds.ALL.filter { it.name in kinds }

        // 4. Rank for each kind separately.
        val n = maxOf(4 * kPerKind, 20)
        val result = LinkedHashMap<String, List<Hit>>()
        for (dk in searchKinds) {
            val kindBooks = booksInScope.filter { it.kind == dk.name }
            if (kindBooks.isEmpty()) continue
            val hits = rankHits(query, kindBooks, vector, terms, null, kPerKind, n, mode, context, kindBooks.map { it.id })
            if (hits.isNotEmpty()) result[dk.name] = hits
        }
        return result
    }

    /**
     * Keyword hits, best first. Books in English, undetermined or code: one BM25 query over the porter tables, as before
     * (when every book in scope is one of those, this is exactly the old search). Books in other languages: one query over
     * the "_x" tables with the query prepared in its language. The two lists' BM25 scores aren't comparable, so they are
     * merged by rank, alternating, starting with the English list.
     */
    private fun lexicalSearch(books: List<BookRow>, terms: String?, termsX: String?, bookId: Long?, n: Int, bookIds: List<Long>?): List<Long> {
        val (english, other) = books.partition { KeywordAnalysis.usesEnglishTables(it.language) }
        if (other.isEmpty()) {
            // One query over every book in scope, so hits are ranked by relevance, not by book.
            return if (terms == null) emptyList() else store.ftsSearch("para_fts", terms, bookId = bookId, limit = n, bookIds = bookIds)
        }
        val a = if (terms == null || english.isEmpty()) emptyList()
        else store.ftsSearch("para_fts", terms, bookId = bookId, limit = n, bookIds = english.map { it.id })
        val b = if (termsX == null) emptyList() else store.ftsSearch("para_fts_x", termsX, bookId = bookId, limit = n, bookIds = other.map { it.id })
        return (0 until maxOf(a.size, b.size)).flatMap { i -> listOfNotNull(a.getOrNull(i), b.getOrNull(i)) }.distinct().take(n)
    }

    private fun languageSet(languages: Collection<String>?): Set<String>? =
        languages?.map(DocumentLanguages::normalize)?.toSet()

    /** A code project has no language, so it passes every language filter. */
    private fun inLanguages(book: BookRow, wanted: Set<String>?) =
        wanted == null || book.language == DocumentLanguages.NONE || book.language in wanted

    /**
     * Rank documents from [books] using the query's vector and keyword terms.
     * This is the shared ranking logic extracted from [search] and used by [searchByKind].
     */
    private fun rankHits(
        query: String,
        books: List<BookRow>,
        vector: FloatArray?,
        terms: String?,
        bookId: Long?,
        k: Int,
        n: Int,
        mode: Mode,
        context: QueryContext,
        bookIds: List<Long>? = null,
    ): List<Hit> {
        // A one-sentence paragraph and its phrase share a hash: keep one hit per paragraph.
        val exact = exactHits(query, books, context).distinctBy { it.second }

        val lexical = if (mode == Mode.VECTOR) emptyList() else lexicalSearch(books, terms, context.termsX, bookId, n, bookIds)
        val dense = vector?.let { v -> vectorSearch(v, books, n) }.orEmpty()

        val summaries = if (includeSummaries) summaryRanking(context, books, mode, n) else emptyList()

        val lexicalSet = lexical.toSet()
        val denseSet = dense.toSet()
        // Paragraphs and summaries are fused together: keys say which is which.
        val fused = Fusion.rrf(
            listOf(lexical.map { Key.Paragraph(it) }, dense.map { Key.Paragraph(it) }, summaries.map { Key.Summary(it) }),
            k = rrfK, weights = listOf(lexicalWeight, 1.0, summaryWeight),
        ).let(::downWeightFrontMatter)

        // k passages, exactly as without summaries; summary hits are added on top of them (up to
        // maxSummaryHits, when they rank within the first k), so they never crowd passages out.
        val seen = exact.map { it.second }.toMutableSet()
        val hits = exact.map { it.first }.toMutableList()
        var passages = hits.size
        var summaryHits = 0
        for ((position, entry) in fused.withIndex()) {
            val (key, score) = entry
            if (passages >= k) break
            when (key) {
                is Key.Paragraph -> {
                    if (!seen.add(key.id)) continue
                    val paragraph = store.unit(key.id) ?: continue
                    val type = when {
                        key.id in lexicalSet && key.id in denseSet -> MatchType.HYBRID
                        key.id in lexicalSet -> MatchType.LEXICAL
                        else -> MatchType.VECTOR
                    }
                    hits += hit(paragraph, null, type, score, context)
                    passages++
                }
                is Key.Summary -> {
                    if (summaryHits >= maxSummaryHits || position >= k) continue
                    summaryHit(key.id, score, context)?.let { hits += it; summaryHits++ }
                }
            }
        }
        return hits
    }

    /**
     * Front matter (copyright, "for sale at", dedications) and boilerplate chapters (title pages, imprints, colophons,
     * licenses; SPEC §22) match generic questions; lower them (SPEC §8.3).
     *
     * Rules:
     * 1. If `frontMatterWeight == 1.0`, return [fused] unchanged (the same list object).
     * 2. A key is lowered when it is a [Key.Paragraph] whose unit (`store.unit(key.id)`) exists and either its
     *    `chapter` is 0, or its `chapter` is in `store.boilerplateChapters(unit.bookId)`. Summary keys, and paragraphs
     *    whose unit is missing or has a null chapter, are never lowered.
     * 3. Call `store.boilerplateChapters` at most once per book within one call of this function (cache it in a local
     *    map keyed by book id).
     * 4. A lowered key's score is multiplied by `frontMatterWeight`; other scores are unchanged.
     * 5. Return the pairs sorted by score, highest first; equal scores keep their order in [fused] (a stable sort,
     *    such as `sortedByDescending`).
     */
    private fun downWeightFrontMatter(fused: List<Pair<Key, Double>>): List<Pair<Key, Double>> {
        if (frontMatterWeight == 1.0) return fused
        val boilerplate = HashMap<Long, Set<Int>>()
        return fused.map { (key, score) ->
            val unit = (key as? Key.Paragraph)?.let { store.unit(it.id) }
            val chapter = unit?.chapter
            val lowered = unit != null && chapter != null &&
                (chapter == 0 || chapter in boilerplate.getOrPut(unit.bookId) { store.boilerplateChapters(unit.bookId) })
            key to if (lowered) score * frontMatterWeight else score
        }.sortedByDescending { it.second }
    }

    private sealed interface Key {
        data class Paragraph(val id: Long) : Key
        data class Summary(val id: Long) : Key
    }

    // --- summaries (SPEC §5.7, §8.3) ---

    /** Summary ids, best first: their own fusion of keyword and vector rankings. */
    private fun summaryRanking(context: QueryContext, books: List<BookRow>, mode: Mode, n: Int): List<Long> {
        val withSummaries = books.filter { it.summaryStatus != "none" }
        if (withSummaries.isEmpty()) return emptyList()
        val lexical = if (mode == Mode.VECTOR || context.terms == null) emptyList()
        else store.summaryFtsSearch(context.terms, withSummaries.map { it.id }, limit = n)
        val dense = context.vector?.let { v ->
            denseSearch(v, withSummaries, n, { id -> summaryIndex(id) }, store::summaryVectors)
        }.orEmpty()
        return Fusion.rrf(listOf(lexical, dense), k = rrfK, weights = listOf(lexicalWeight, 1.0)).map { it.first }
    }

    /** A SUMMARY hit: the summary, the best paragraph inside its span, and its chapter. */
    private fun summaryHit(id: Long, score: Double, context: QueryContext): Hit? {
        val summary = store.summary(id) ?: return null
        val paragraph = context.terms?.let { store.paragraphsInSpan(it, summary.bookId, summary.charStart, summary.charEnd).firstOrNull() }
            ?.let(store::unit)
            ?: store.firstParagraphInSpan(summary.bookId, summary.charStart, summary.charEnd)
            ?: return null
        return hit(paragraph, null, MatchType.SUMMARY, score, context).copy(summary = summary.text, summaryLevel = summary.level)
    }

    private fun summaryIndex(bookId: Long): BinaryIndex = bitsCache.get("s$bookId") {
        val rows = store.summaryBinaryVectors(bookId, embedder!!.model)
        BinaryIndex(LongArray(rows.size) { rows[it].first }, Array(rows.size) { rows[it].second })
    }

    // --- subjects (SPEC §8.5) ---

    /** Books in [scope] with a subject named by [subject], or close to it in meaning. */
    fun booksAbout(subject: String, scope: Set<Long>? = null): Set<Long> {
        val byName = store.allSubjects().filter { (book, subjects) ->
            (scope == null || book in scope) && subjects.any { Subjects.nameMatches(subject, it.subject) }
        }.keys
        val e = embedder ?: return byName
        val threshold = subjectMatch ?: SUBJECT_MATCH[e.model.substringBefore('@')] ?: return byName
        val rows = store.subjectVectors(e.model).filter { scope == null || it.first in scope }
        if (rows.isEmpty()) return byName
        val full = try {
            Vectors.l2Normalize(e.embedDocuments(listOf(subject)).single())
        } catch (ex: RagException.EmbeddingBackendUnavailable) {
            warn("${ex.message}; matching subjects by name only")
            return byName
        }
        val close = rows.filter { (_, _, v) -> Quantizer.dot(Quantizer.truncate(full, v.int8.size), v.int8, v.scale) >= threshold }
        return byName + close.map { it.first }
    }

    // --- exact path ---

    /** Hits for units whose text equals the query, book → chapter → paragraph → phrase. Pairs are (hit, paragraph id). */
    private fun exactHits(query: String, books: List<BookRow>, context: QueryContext): List<Pair<Hit, Long>> {
        if (Normalizer.hashNormalize(query).isEmpty()) return emptyList()
        val bookIds = books.map { it.id }.toSet()
        val order = listOf(UnitKind.BOOK, UnitKind.CHAPTER, UnitKind.PARAGRAPH, UnitKind.PHRASE)
        val matches = store.unitsByHash(Normalizer.hash(query))
            .filter { it.bookId in bookIds }
            .sortedBy { order.indexOf(it.kind) }
        return matches.mapNotNull { u ->
            when (u.kind) {
                UnitKind.PHRASE -> store.unit(u.parentId!!)?.let { hit(it, u, MatchType.EXACT_PHRASE, 1.0, context) to it.id }
                UnitKind.PARAGRAPH -> hit(u, null, MatchType.EXACT_PARAGRAPH, 1.0, context) to u.id
                UnitKind.CHAPTER -> firstParagraph(u)?.let { hit(it, null, MatchType.EXACT_CHAPTER, 1.0, context) to it.id }
                UnitKind.BOOK -> store.children(u.id).firstNotNullOfOrNull(::firstParagraph)
                    ?.let { hit(it, null, MatchType.EXACT_BOOK, 1.0, context) to it.id }
            }
        }
    }

    private fun firstParagraph(chapter: StoredUnit): StoredUnit? = store.children(chapter.id).firstOrNull()

    // --- vector path ---

    /** The query's full-length vector, or null if the backend is down and vectors aren't required. */
    private fun queryVector(query: String, books: List<BookRow>, required: Boolean): FloatArray? {
        val embedded = books.filter { it.models.isNotEmpty() }
        if (embedded.isEmpty()) {
            if (required) throw RagException.EmbeddingBackendUnavailable("No embeddings in scope. Run `rag embed` first.")
            return null
        }
        if (embedder == null) {
            if (required) throw RagException.EmbeddingBackendUnavailable("Vector search needs an embedding backend")
            return null
        }
        val mismatched = embedded.filter { it.model(embedder.model) == null }
        fun names(b: BookRow) = b.models.joinToString(", ") { "'${it.model}'" }
        mismatched.firstOrNull()?.let {
            val message = "Book ${it.id} was embedded with ${names(it)}, not '${embedder.model}'."
            if (!keywordsOnModelMismatch || (required && mismatched.size == embedded.size)) throw RagException.ModelMismatch(
                "$message Search with --embed-model ${it.embedModel}, or run `rag embed --book ${it.id}` (add --add to keep the current vectors)."
            )
            mismatched.filter { b -> mismatchWarned.add(b.id) }.forEach { b ->
                warn("Book ${b.id} was embedded with ${names(b)}, not '${embedder.model}'; searching it by keywords only")
            }
            if (mismatched.size == embedded.size) return null
        }
        return try {
            Vectors.l2Normalize(embedder.embedQuery(query))
        } catch (e: RagException.EmbeddingBackendUnavailable) {
            if (required) throw e
            warn("${e.message}; using keyword search only")
            null
        }
    }

    /** Binary Hamming first pass, then int8 rescoring of the closest candidates. Unit ids, best first. */
    private fun vectorSearch(full: FloatArray, books: List<BookRow>, n: Int): List<Long> =
        denseSearch(full, books, n, ::binaryIndex) { ids -> store.vectors(ids, embedder!!.model) }

    /** Binary first pass over [indexOf], then int8 rescoring of the closest candidates from [fetch]. */
    private fun denseSearch(
        full: FloatArray,
        books: List<BookRow>,
        n: Int,
        indexOf: (Long) -> BinaryIndex,
        fetch: (Collection<Long>) -> List<rag.store.StoredVector>,
    ): List<Long> {
        // Measured on the eval set: 200 candidates make 1-bit + int8 match float search; 100 lost a hit.
        val rescoreCount = maxOf(10 * n / 4, 200)
        // Only books embedded with this model: others were rejected or left to keywords (queryVector).
        val model = embedder?.model ?: return emptyList()
        // One pool of rescoreCount candidates across all books, so a query reads the same number of
        // vectors back whatever the number of books. Distances are divided by the dimension, since
        // books may store different ones; for a single book that's the same order as raw distances.
        class Candidate(val distance: Double, val unitId: Long, val query: FloatArray)
        val heap = BinaryHeap<Candidate>(compareByDescending { it.distance })
        for (book in books.filter { it.model(model) != null }) {
            val dim = book.model(model)!!.dim
            if (dim > full.size) throw RagException.ModelMismatch("Book ${book.id} has $dim-dim vectors; the query has ${full.size}")
            val query = Quantizer.truncate(full, dim)
            val queryBits = Quantizer.bits(query)
            val index = indexOf(book.id)
            for (i in index.unitIds.indices) {
                val distance = Quantizer.hamming(queryBits, index.bits[i]).toDouble() / dim
                // Most vectors can't enter a full pool: skip them before allocating anything.
                if (heap.size >= rescoreCount && distance >= heap.peek()!!.distance) continue
                heap += Candidate(distance, index.unitIds[i], query)
                if (heap.size > rescoreCount) heap.poll()
            }
        }
        // Rescore with int8, using each book's truncated query.
        val scored = heap.groupBy { it.query }.flatMap { (query, candidates) ->
            fetch(candidates.map { it.unitId }).map { v -> v.unitId to Quantizer.dot(query, v.int8, v.scale) }
        }
        return scored.sortedByDescending { it.second }.take(n).map { it.first }
    }

    private fun binaryIndex(bookId: Long): BinaryIndex = bitsCache.get("p$bookId") {
        val rows = store.binaryVectors(bookId, embedder!!.model)
        BinaryIndex(LongArray(rows.size) { rows[it].first }, Array(rows.size) { rows[it].second })
    }

    // --- building hits ---

    private fun hit(paragraph: StoredUnit, phrase: StoredUnit?, type: MatchType, score: Double, context: QueryContext): Hit {
        val chapter = store.unit(paragraph.parentId!!)!!
        val book = store.book(paragraph.bookId)!!
        val closest = phrase ?: closestPhrase(paragraph, context)
        return Hit(score, type, ref(closest), ref(paragraph), chapterRef(chapter), book.id, book.title, book.pageKind, book.kind, language = book.language)
    }

    /** Best BM25 phrase in the paragraph; else the phrase most similar to the query; else the first. */
    private fun closestPhrase(paragraph: StoredUnit, context: QueryContext): StoredUnit {
        val phrases = store.children(paragraph.id)
        if (phrases.size <= 1) return phrases.firstOrNull() ?: paragraph
        val english = KeywordAnalysis.usesEnglishTables(context.languages[paragraph.bookId] ?: LanguageDetector.UNDETERMINED)
        (if (english) context.terms else context.termsX)?.let { terms ->
            val rowids = phrases.minOf { it.id }..phrases.maxOf { it.id }
            store.ftsSearch(if (english) "phrase_fts" else "phrase_fts_x", terms, parentId = paragraph.id, limit = 1, rowids = rowids).firstOrNull()?.let { id ->
                return phrases.first { it.id == id }
            }
        }
        val vector = context.vector
        if (vector != null && embedder != null) {
            val text = text(paragraph.bookId)
            try {
                val vectors = embedder.embedDocuments(phrases.map { text.substring(it.start, it.end + 1) })
                return phrases[vectors.indices.maxBy { Vectors.dot(vector, Vectors.l2Normalize(vectors[it])) }]
            } catch (e: RagException.EmbeddingBackendUnavailable) {
                warn("${e.message}; using the paragraph's first phrase")
            }
        }
        return phrases.first()
    }

    private fun ref(u: StoredUnit) = UnitRef(
        u.key, text(u.bookId).substring(u.start, u.end + 1), u.pageStart, u.pageEnd, label(u.bookId, u.pageStart), label(u.bookId, u.pageEnd),
    )

    private fun chapterRef(c: StoredUnit) =
        ChapterRef(c.ordinal, c.title ?: "", c.pageStart, c.pageEnd, c.key, label(c.bookId, c.pageStart), label(c.bookId, c.pageEnd))

    private fun label(bookId: Long, page: Int): String =
        pageLabels.getOrPut(bookId) { store.pageLabels(bookId) }.getOrNull(page - 1) ?: page.toString()

    private fun text(bookId: Long): String = texts.getOrPut(bookId) { store.bookText(bookId) }

    companion object {
        /**
         * Weight of the keyword list in the fusion; the vector list has 1. On questions that share no
         * words with the answer, keyword hits are noise and at full weight they push out good vector
         * hits (mxbai-embed-large hybrid recall@5 0.65 at 1.0). The eval set showed a flat optimum from
         * 0.2 to 0.7 for both models tested (0.80 mxbai, 0.75 nomic); 0.5 is its middle (SPEC §8.3).
         */
        const val LEXICAL_WEIGHT = 0.5

        /**
         * The usual 60 flattens ranks so much that a paragraph found by both lists, even 20th in each,
         * outscores the vector list's first hit. Measured on three evaluation sets (SPEC §11, §16.8):
         * k = 5 was better or equal everywhere (Compose 0.80/MRR 0.69, Art of War SE 0.75, Gutenberg 0.65).
         */
        const val RRF_K = 5

        /** Calibrated on the evaluation sets and "what does this book cover" (SPEC §8.3). */
        const val FRONT_MATTER_WEIGHT = 0.5

        const val SUMMARY_WEIGHT = 1.0

        /** Summary hits per query, so passages aren't crowded out (SPEC §8.3). */
        const val MAX_SUMMARY_HITS = 2

        /** 16 MB: ~88 bytes per paragraph at 512 dims, so ~190k paragraphs (~115 books like *Compose internals*). */
        const val BITS_CACHE_BYTES = 16L * 1024 * 1024

        /**
         * Subject-filter cosine per model, calibrated on four real books' subjects (SPEC §8.5): unrelated
         * pairs reach 0.56 with mxbai, 0.79 with nomic and 0.69 with embeddinggemma; good matches start at
         * 0.67, 0.84 and 0.75.
         */
        val SUBJECT_MATCH = mapOf("mxbai-embed-large" to 0.65, "nomic-embed-text" to 0.83, "embeddinggemma" to 0.72)
    }
}

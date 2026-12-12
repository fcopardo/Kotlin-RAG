package rag

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.groups.mutuallyExclusiveOptions
import com.github.ajalt.clikt.parameters.groups.single
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.double
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import rag.embed.EmbeddingModel
import rag.embed.Embedder
import rag.embed.OllamaEmbedder
import rag.DocumentKinds
import rag.embed.OnnxModels
import rag.platform.jvm.index
import rag.platform.jvm.indexFolder
import rag.platform.jvm.load
import rag.platform.jvm.read
import rag.summarize.SubjectIndexer
import rag.summarize.Subjects
import rag.index.EmbedResult
import rag.index.FolderOutcome
import rag.index.Indexer
import rag.index.UnitKind
import kotlinx.serialization.json.Json
import rag.language.DocumentLanguages
import rag.search.Evaluation
import rag.summarize.OllamaSummarizer
import rag.summarize.SummaryIndexer
import rag.search.Mode
import rag.search.Searcher
import rag.store.SqliteStore
import java.sql.SQLException
import kotlin.system.exitProcess

internal fun CliktCommand.onnxDirOption() =
    option("--onnx-dir", help = "Embed with ONNX Runtime from this model directory instead of Ollama (e.g. models/nomic-embed-text-v1.5)")
        .file(mustExist = true, canBeFile = false)

/**
 * Ollama, or with [onnxDir] the ONNX build phones use (SPEC §15.9). Models only built with ONNX
 * ("…@onnx-int8") need [onnxDir].
 */
internal fun embedderFor(model: String, ollamaUrl: String, onnxDir: java.io.File?): Embedder {
    if (onnxDir == null) {
        if ('@' in model) throw UsageError("'$model' vectors come from an ONNX build: pass --onnx-dir with its files")
        return OllamaEmbedder(EmbeddingModel.forName(model), ollamaUrl)
    }
    val onnx = OnnxModels.forName(model)
        ?: throw UsageError("no ONNX build known for '$model' (known: ${OnnxModels.ALL.joinToString { it.storedName }})")
    return try {
        onnx.open(onnxDir)
    } catch (e: UnsatisfiedLinkError) {
        // ONNX Runtime ships natives for macOS arm64, Linux x64/arm64 and Windows x64 only.
        throw UsageError("ONNX Runtime has no native library for this JVM (${System.getProperty("os.name")} ${System.getProperty("os.arch")}). " +
            "On Apple silicon, run with an arm64 JDK (JAVA_HOME), not an Intel one under Rosetta.")
    }
}

private class Rag : CliktCommand(name = "rag") {
    override fun help(context: Context) = "Digest PDF books into a low-memory local RAG index."
    override fun run() = Unit
}

/** Options shared by commands that talk to Ollama. */
internal abstract class EmbeddingCommand(name: String) : CliktCommand(name = name) {
    val ollamaUrl by option("--ollama-url", help = "Ollama base URL").default(OllamaEmbedder.DEFAULT_URL)
    val embedModel by option("--embed-model", help = "Ollama embedding model").default(EmbeddingModel.DEFAULT.name)
    val embedDim by option("--embed-dim", help = "Dimensions kept after Matryoshka truncation (multiple of 64)")
        .int().default(Indexer.DEFAULT_DIM)

    val onnxDir by onnxDirOption()

    fun embedder() = embedderFor(embedModel, ollamaUrl, onnxDir)

    fun report(result: EmbedResult) =
        echo("Embeddings: ${result.embedded} embedded, ${result.copied} reused from identical text, status ${result.status}")
}

internal class IndexCommand : EmbeddingCommand("index") {
    override fun help(context: Context) = "Parse a book, document or page (PDF, EPUB, Word, HTML, Markdown, text) or a code project folder (--project), store its units, and embed its passages."
    val file by option("--file", "--pdf", help = "The file to index; its format is detected from the content").file(mustExist = true, canBeDir = false)
    val project by option("--project", help = "A project folder to index as one project").file(mustExist = true, canBeDir = true)
    val dir by option("--dir", help = "A folder of documents to index, one per file").file(mustExist = true, canBeDir = true)
    val db by option("--db", help = "SQLite database file").required()
    val tocPages by option("--toc-pages", help = "PDF only: pages with the table of contents, e.g. 5-8")
        .convert { BookReader.parsePageRanges(it) }
    val locationSize by option("--location-size", help = "EPUB without a page list: characters per location")
        .int()
    val reindex by option("--reindex", help = "Rebuild the book if it's already indexed").flag()
    val noEmbed by option("--no-embed", help = "Skip embedding (run `rag embed` later)").flag()
    val language by option("--language", help = "The document's language as an ISO 639 code (en, es…), instead of detecting it")
        .convert { runCatching { DocumentLanguages.normalize(it) }.getOrElse { e -> fail(e.message!!) } }

    override fun run() {
        val isProject = project != null
        val isDir = dir != null
        val count = listOfNotNull(file, project, dir).size
        if (count != 1) throw UsageError("specify exactly one of --file, --project, --dir")
        val target = project ?: file ?: dir!!
        if (isProject) {
            if (!target.isDirectory) throw UsageError("--project must be a directory")
            if (tocPages != null) throw UsageError("--toc-pages is not supported with --project")
            if (locationSize != null) throw UsageError("--location-size is not supported with --project")
        }
        if (isDir) {
            if (!target.isDirectory) throw UsageError("--dir must be a directory")
            if (tocPages != null) throw UsageError("--toc-pages is not supported with --dir")
        }
        val locSize = locationSize ?: ReadOptions.DEFAULT_LOCATION_SIZE
        SqliteStore(db).use { store ->
            if (isDir) {
                val indexer = Indexer(store)
                val results = indexer.indexFolder(target, reindex, if (noEmbed) null else embedder(), embedDim, locSize, language) { ff ->
                    when (ff.outcome) {
                        FolderOutcome.INDEXED -> {
                            val bookId = ff.bookId!!
                            val book = store.book(bookId)!!
                            val levels = DocumentKinds.of(book.kind).levels
                            echo("Indexed ${levels.root} $bookId: ${ff.path}")
                        }
                        FolderOutcome.ALREADY_INDEXED -> {
                            val bookId = ff.bookId!!
                            val book = store.book(bookId)!!
                            val levels = DocumentKinds.of(book.kind).levels
                            echo("Already indexed: ${ff.path} (${levels.root} $bookId)")
                        }
                        FolderOutcome.NOT_A_DOCUMENT -> echo("Skipped: ${ff.path} (${ff.detail})")
                        FolderOutcome.FAILED -> echo("Failed: ${ff.path} (${ff.detail})")
                    }
                }
                val indexed = results.count { it.outcome == FolderOutcome.INDEXED }
                val already = results.count { it.outcome == FolderOutcome.ALREADY_INDEXED }
                val skipped = results.count { it.outcome == FolderOutcome.NOT_A_DOCUMENT }
                val failed = results.count { it.outcome == FolderOutcome.FAILED }
                echo("Folder: $indexed indexed, $already already indexed, $skipped skipped, $failed failed")
                if (failed > 0) throw ProgramResult(3)
            } else {
                val result = Indexer(store).index(target, tocPages, reindex, if (noEmbed) null else embedder(), embedDim, locSize, language)
                val book = store.book(result.bookId)!!
                val levels = DocumentKinds.of(book.kind).levels
                if (result.skipped) {
                    echo("Already indexed as ${levels.root} ${result.bookId} (embeddings: ${book.embedStatus}). Use --reindex to rebuild.")
                    if (book.embedStatus != "complete") echo("Run `rag embed --db $db --book ${result.bookId}` to finish embedding.")
                    return@use
                }
                val units = store.units(result.bookId).groupingBy { it.kind }.eachCount()
                echo("Indexed ${levels.root} ${result.bookId}: ${book.title ?: target.name} (${book.kind}, ${book.format}, pages: ${book.pageKind})")
                echo("${units[UnitKind.CHAPTER] ?: 0} ${levels.section}s by ${book.chapterStrategy}, " +
                    "${units[UnitKind.PARAGRAPH] ?: 0} ${levels.passage}s, ${units[UnitKind.PHRASE] ?: 0} ${levels.fragment}s")
                if (isProject) {
                    val skipped = result.skippedFiles
                    val listed = if (skipped.isEmpty()) "" else
                        " (" + skipped.take(5).joinToString(", ") + (if (skipped.size > 5) ", …" else "") + ")"
                    echo("Files: ${store.projectFiles(result.bookId).size} read, ${skipped.size} skipped$listed")
                }
                result.embedded?.let(::report)
            }
        }
    }
}

/**
 * `rag structure` (SPEC §18.4, plan step 5, part 5b): shows what `rag index` would store, through the same
 * `BookReader`, without writing anything. See the task file for the options.
 */
internal class StructureCommand : CliktCommand(name = "structure") {
    override fun help(context: Context) = "Show what `rag index` would store for a file or a code project, without storing it."
    val file by option("--file", help = "The file to inspect").file(mustExist = true, canBeDir = false)
    val project by option("--project", help = "A project folder to inspect").file(mustExist = true, canBeDir = true)
    val tocPages by option("--toc-pages", help = "PDF only: pages with the table of contents, e.g. 5-8")
        .convert { BookReader.parsePageRanges(it) }
    val locationSize by option("--location-size", help = "EPUB without a page list: characters per location")
        .int()
    val depth by option("--depth", help = "How deep to show (0 = summary only)").int().default(2)
    val json by option("--json", help = "Print JSON report").flag()

    override fun run() {
        val isProject = project != null
        if (isProject) {
            if (file != null) throw UsageError("specify --file or --project, not both")
        } else {
            if (file == null) throw UsageError("specify --file or --project")
        }
        val target = project ?: file!!
        if (isProject) {
            if (!target.isDirectory) throw UsageError("--project must be a directory")
            if (tocPages != null) throw UsageError("--toc-pages is not supported with --project")
            if (locationSize != null) throw UsageError("--location-size is not supported with --project")
        }
        if (depth < 0) throw UsageError("--depth must be 0 or more")
        val locSize = locationSize ?: ReadOptions.DEFAULT_LOCATION_SIZE
        val book = BookReader().read(target, tocPages, ReadOptions(tocPages = tocPages, locationSize = locSize))
        val fallbackTitle = target.name
        val structure = StructureReport.of(book, fallbackTitle)
        if (json) {
            echo(StructureReport.json(structure).trimEnd('\n'))
        } else {
            echo(StructureReport.text(structure, depth).trimEnd('\n'))
        }
    }
}

private class EmbedCommand : EmbeddingCommand("embed") {
    override fun help(context: Context) = "Embed (or finish embedding) an indexed book's paragraphs."
    val db by option("--db").required()
    val book by option("--book", help = "Book id (see `rag books`)").long().required()
    val add by option("--add", help = "Keep the book's other models' vectors, so it can be searched with either (e.g. for phones, SPEC §15.9)").flag()

    override fun run() = SqliteStore(db).use { store ->
        val embedder = embedder().also { it.checkAvailable() }
        report(Indexer(store).embed(book, embedder, embedDim, add = add))
    }
}

internal class SearchCommand : CliktCommand(name = "search") {
    override fun help(context: Context) = "Search indexed books: exact, keyword and meaning-based."
    val db by option("--db").required()
    val query by option("--query", "-q", help = "What to look for").required()
    val k by option("--k", help = "Number of results").int().default(5)
    val book by option("--book", help = "Only this book id").long()
    val mode by option("--mode", help = "hybrid | lexical | vector").choice("hybrid", "lexical", "vector").default("hybrid")
    val subject by option("--subject", help = "Only books about this subject (see `rag books`, `rag subjects`)")
    val kind by option("--kind", help = "Only documents of this kind: ${DocumentKinds.ALL.joinToString(", ") { it.name }}")
    val queryLanguage by option("--query-language", help = "The language the query is written in (ISO 639), for keyword search in other languages than English; default: detected")
        .convert { runCatching { DocumentLanguages.normalize(it) }.getOrElse { e -> fail(e.message!!) } }
    val languages by option("--language", help = "Only documents in these languages: ISO 639 codes, comma-separated (e.g. en,es); code always matches")
        .convert { v -> v.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { runCatching { DocumentLanguages.normalize(it) }.getOrElse { e -> fail(e.message!!) } } }
    val json by option("--json", help = "Print results as JSON").flag()
    val noSummaries by option("--no-summaries", help = "Search paragraphs only").flag()
    val ollamaUrl by option("--ollama-url").default(OllamaEmbedder.DEFAULT_URL)
    val embedModel by option("--embed-model", help = "Defaults to the model the books were embedded with")
    val onnxDir by onnxDirOption()
    val lexicalWeight by option("--lexical-weight", help = "Keyword weight in hybrid fusion (vector = 1)").double().default(Searcher.LEXICAL_WEIGHT)
    val rrfK by option("--rrf-k", help = "Rank fusion constant; smaller makes rank matter more").int().default(Searcher.RRF_K)
    val frontMatterWeight by option("--front-matter-weight", help = "Score factor for front-matter paragraphs (1 = off)").double().default(Searcher.FRONT_MATTER_WEIGHT)
    val summaryWeight by option("--summary-weight", help = "Weight of summaries in hybrid fusion").double().default(Searcher.SUMMARY_WEIGHT)
    val maxSummaryHits by option("--max-summary-hits", help = "At most this many summary hits per query").int().default(Searcher.MAX_SUMMARY_HITS)

    override fun run() = SqliteStore(db).use { store ->
        val scope = if (book != null) listOfNotNull(store.book(book!!)) else store.books()
        if (scope.isEmpty()) throw UsageError(if (book != null) "no book with id $book" else "no books indexed")
        val model = embedModel ?: scope.mapNotNull { it.embedModel }.distinct().let { models ->
            if (models.size > 1) throw UsageError("books use different models ($models): pass --book or --embed-model")
            models.firstOrNull()
        }
        val embedder = if (mode == "lexical" || model == null) null else embedderFor(model, ollamaUrl, onnxDir)
        val hits = Searcher(store, embedder, lexicalWeight = lexicalWeight, rrfK = rrfK, includeSummaries = !noSummaries, frontMatterWeight = frontMatterWeight, summaryWeight = summaryWeight, maxSummaryHits = maxSummaryHits)
            .search(query, k, book, Mode.valueOf(mode.uppercase()), subject, kind, languages, queryLanguage)
        if (json) {
            echo(Json { prettyPrint = true }.encodeToString(hits))
            return@use
        }
        if (hits.isEmpty()) echo("No results.")
        hits.forEachIndexed { i, h ->
            val type = h.summaryLevel?.let { "${h.matchType} $it" } ?: h.matchType.name
            echo("${i + 1}. [$type] ${h.chapter.title} · ${pages(h.pageKind, h.paragraph.pageStartLabel, h.paragraph.pageEndLabel)}  (score %.4f)".format(h.score))
            h.summary?.let { echo("   summary: ${it.replace('\n', ' ')}") }
            echo("   phrase: ${h.phrase.text.replace('\n', ' ')}")
            if (h.paragraph.text != h.phrase.text) echo("   paragraph: ${h.paragraph.text.replace('\n', ' ').take(300)}")
            echo("   key: ${h.phrase.unitKey}")
        }
    }

    private fun pages(kind: String, start: String, end: String) = citation(kind, start, end)
}

private class EvalCommand : CliktCommand(name = "eval") {
    override fun help(context: Context) = "Measure search quality with an evaluation set (JSON Lines)."
    val db by option("--db").required()
    val set by option("--set", help = "Evaluation set, one JSON question per line").file(mustExist = true, canBeDir = false).required()
    val book by option("--book", help = "Only this book id").long()
    val answerBook by option("--answer-book", help = "The book the answers are in, when searching several (defaults to --book)").long()
    val k by option("--k", help = "Results considered per question").int().default(5)
    val mode by option("--mode", help = "all | hybrid | lexical | vector").choice("all", "hybrid", "lexical", "vector").default("all")
    val details by option("--details", help = "Show the rank of every question").flag()
    val ollamaUrl by option("--ollama-url").default(OllamaEmbedder.DEFAULT_URL)
    val embedModel by option("--embed-model", help = "Defaults to the model the books were embedded with")
    val onnxDir by onnxDirOption()
    val lexicalWeight by option("--lexical-weight", help = "Keyword weight in hybrid fusion (vector = 1)").double().default(Searcher.LEXICAL_WEIGHT)
    val rrfK by option("--rrf-k", help = "Rank fusion constant; smaller makes rank matter more").int().default(Searcher.RRF_K)
    val frontMatterWeight by option("--front-matter-weight", help = "Score factor for front-matter paragraphs (1 = off)").double().default(Searcher.FRONT_MATTER_WEIGHT)
    val summaryWeight by option("--summary-weight", help = "Weight of summaries in hybrid fusion").double().default(Searcher.SUMMARY_WEIGHT)
    val maxSummaryHits by option("--max-summary-hits", help = "At most this many summary hits per query").int().default(Searcher.MAX_SUMMARY_HITS)

    override fun run() = SqliteStore(db).use { store ->
        val questions = Evaluation.load(set)
        val scope = if (book != null) listOfNotNull(store.book(book!!)) else store.books()
        if (scope.isEmpty()) throw UsageError("no books to evaluate")
        val model = embedModel ?: scope.mapNotNull { it.embedModel }.distinct().singleOrNull()
        val embedder = model?.let { embedderFor(it, ollamaUrl, onnxDir) }
        val modes = if (mode == "all") listOf(Mode.LEXICAL, Mode.VECTOR, Mode.HYBRID) else listOf(Mode.valueOf(mode.uppercase()))
        val results = Evaluation.run(Searcher(store, embedder, lexicalWeight = lexicalWeight, rrfK = rrfK, frontMatterWeight = frontMatterWeight, summaryWeight = summaryWeight, maxSummaryHits = maxSummaryHits), questions, modes, k, book, answerBook ?: book)
        val kinds = questions.groupingBy { it.kind }.eachCount().toSortedMap()

        echo("${questions.size} questions (${kinds.entries.joinToString { "${it.value} ${it.key}" }}), top $k")
        echo("%-8s %9s %6s %10s  %s".format("mode", "recall@$k", "MRR", "chapter@$k", "recall by kind"))
        Evaluation.summarize(results, k).forEach { s ->
            val byKind = s.recallByKind.entries.joinToString("  ") { "%s %.2f".format(it.key, it.value) }
            echo("%-8s %9.2f %6.2f %10.2f  %s".format(s.mode.name.lowercase(), s.recall, s.mrr, s.chapterRecall, byKind))
        }
        if (details) {
            echo("")
            echo("%-5s %-10s %s  query".format("id", "kind", modes.joinToString(" ") { "%-7s".format(it.name.lowercase()) }))
            questions.forEach { q ->
                val ranks = modes.joinToString(" ") { m ->
                    val r = results.first { it.question == q && it.mode == m }
                    "%-7s".format(r.pageRank?.let { "#$it" } ?: "-")
                }
                echo("%-5s %-10s %s  %s  (p. %s)".format(q.id, q.kind, ranks, q.query, q.expectedPages.joinToString(",")))
            }
        }
    }
}

private class SubjectsCommand : CliktCommand(name = "subjects") {
    override fun help(context: Context) = "Ask a local model what a book is about: weighted subjects for filtering searches."
    val db by option("--db").required()
    val book by option("--book", help = "Book id (see `rag books`)").long().required()
    val summaryModel by option("--summary-model", help = "Ollama model that names the subjects").default(OllamaSummarizer.DEFAULT_MODEL)
    val ollamaUrl by option("--ollama-url").default(OllamaEmbedder.DEFAULT_URL)
    val onnxDir by onnxDirOption()

    override fun run() = SqliteStore(db).use { store ->
        val row = store.book(book) ?: throw UsageError("no book with id $book")
        // Subject vectors for each model the book has, so a filter matches by meaning with any of them.
        val embedders = row.models.mapNotNull { m ->
            if ('@' in m.model && onnxDir == null) { echo("Skipping ${m.model} vectors (needs --onnx-dir)."); null }
            else embedderFor(m.model, ollamaUrl, onnxDir) to m.dim
        }
        val subjects = SubjectIndexer(store, OllamaSummarizer(summaryModel, ollamaUrl), embedders).describe(book)
        subjects.forEach { echo("  ${it.subject} (${weightName(it.weight)})") }
    }
}

private fun weightName(weight: Double) = when {
    weight >= Subjects.MAIN -> "main"
    weight >= Subjects.TANGENTIAL -> "tangential"
    else -> "broad"
}

private class SummarizeCommand : CliktCommand(name = "summarize") {
    override fun help(context: Context) = "Summarize a book's sections, chapters and the whole book with a local model (Phase 6)."
    val db by option("--db").required()
    val book by option("--book", help = "Book id (see `rag books`)").long().required()
    val summaryModel by option("--summary-model", help = "Ollama model that writes the summaries").default(OllamaSummarizer.DEFAULT_MODEL)
    val ollamaUrl by option("--ollama-url").default(OllamaEmbedder.DEFAULT_URL)
    val redo by option("--redo", help = "Delete this book's summaries and start over").flag()

    override fun run() = SqliteStore(db).use { store ->
        val row = store.book(book) ?: throw UsageError("no book with id $book")
        // Summary vectors use the book's own embedding model, so they're comparable with its paragraphs.
        val embedder = row.embedModel?.let { OllamaEmbedder(EmbeddingModel.forName(it), ollamaUrl) }
        if (embedder == null) echo("Book $book has no embeddings: summaries will be searchable by keywords only.")
        var done = 0
        val indexer = SummaryIndexer(store, OllamaSummarizer(summaryModel, ollamaUrl), embedder, progress = { what ->
            done++
            echo("  [$done] $what")
        })
        val started = System.nanoTime()
        val result = indexer.summarize(book, redo)
        val seconds = (System.nanoTime() - started) / 1_000_000_000
        echo("Summaries: ${result.generated} written, ${result.reused} reused, ${result.embedded} embedded, status ${result.status} (${seconds}s)")
    }
}

internal class BooksCommand : CliktCommand(name = "books") {
    override fun help(context: Context) = "List indexed books."
    val db by option("--db").required()

    override fun run() = SqliteStore(db).use { store ->
        val books = store.books()
        if (books.isEmpty()) echo("No books indexed.")
        books.forEach { b ->
            val vectors = b.models.joinToString(", ") { "${it.model}@${it.dim}d ${it.status}" }.ifEmpty { "no embeddings" }
            val summaries = b.summaryModel?.let { "summaries ${it} ${b.summaryStatus}" } ?: "no summaries"
            val subjects = store.subjects(b.id).joinToString(", ") { "${it.subject} (${weightName(it.weight)})" }.ifEmpty { "no subjects" }
            val levels = DocumentKinds.of(b.kind).levels
            val sections = store.units(b.id, UnitKind.CHAPTER).size
            echo("${b.id}  ${b.title ?: "(untitled)"}  [${b.kind}, ${b.language}, ${b.format}, pages: ${b.pageKind}; " +
                "$sections ${levels.section}s by ${b.chapterStrategy}; $vectors; $summaries]")
            echo("    subjects: $subjects")
        }
    }
}

private class DumpCommand : CliktCommand(name = "dump") {
    override fun help(context: Context) = "Show a book's chapters, or one chapter's text."
    val db by option("--db").required()
    val book by option("--book").long().required()
    val what by mutuallyExclusiveOptions(
        option("--chapters", help = "List chapters (default)").flag().convert { null as Int? },
        option("--chapter", help = "Print chapter N's text").int(),
    ).single()
    val summaries by option("--summaries", help = "Print the book's summaries").flag()

    override fun run() = SqliteStore(db).use { store ->
        val row = store.book(book) ?: throw UsageError("no book with id $book")
        val chapters = store.units(book, UnitKind.CHAPTER)
        val labels = store.pageLabels(book)
        if (summaries) {
            val titles = chapters.associate { it.id to it.title.orEmpty() }
            val all = store.summaries(book)
            if (all.isEmpty()) echo("No summaries. Run `rag summarize --db $db --book $book`.")
            all.sortedWith(compareBy({ it.level == "book" }, { it.charStart }, { listOf("section", "group", "chapter").indexOf(it.level) }, { it.depth }))
                .forEach { s ->
                    val span = citation(row.pageKind, labels.getOrElse(s.pageStart - 1) { "${s.pageStart}" }, labels.getOrElse(s.pageEnd - 1) { "${s.pageEnd}" })
                    val where = if (s.level == "book") "book" else titles[s.unitId].orEmpty()
                    echo("[${s.level}${if (s.level == "group") " d${s.depth}" else ""} #${s.ordinal}] $where · $span\n${s.text}\n")
                }
            return@use
        }
        val number = what
        if (number == null) {
            chapters.forEach { c ->
                val span = citation(row.pageKind, labels.getOrElse(c.pageStart - 1) { "${c.pageStart}" }, labels.getOrElse(c.pageEnd - 1) { "${c.pageEnd}" })
                echo("%2d  %-16s  %s".format(c.ordinal, span, c.title))
            }
        } else {
            val chapter = chapters.firstOrNull { it.ordinal == number } ?: throw UsageError("no chapter $number in book $book")
            echo(store.bookText(book).substring(chapter.start, chapter.end + 1))
        }
    }
}

/** Options shared by the long-running servers (`rag mcp`, `rag serve`). */
private abstract class ServerCommand(name: String) : CliktCommand(name = name) {
    val db by option("--db", help = "SQLite database file").required()
    val embedModel by option("--embed-model", help = "Query model; by default the first model of the books searched")
    val ollamaUrl by option("--ollama-url").default(OllamaEmbedder.DEFAULT_URL)
    val onnxDir by onnxDirOption()

    fun service(store: SqliteStore) = rag.server.RagService(store, { model -> embedderFor(model, ollamaUrl, onnxDir) }, embedModel)
}

private class McpCommand : ServerCommand("mcp") {
    override fun help(context: Context) =
        "Serve the books to agents over the Model Context Protocol (stdio): search_books, list_books, list_chapters, read_chapter."

    override fun run() = SqliteStore(db).use { store ->
        System.err.println("rag mcp: serving $db over stdio")
        rag.server.McpServer(service(store), System.`in`.bufferedReader(), System.out.bufferedWriter()).run()
    }
}

private class ServeCommand : ServerCommand("serve") {
    override fun help(context: Context) = "Serve the books over a local HTTP JSON API: /search, /books, /books/{id}/chapters."
    val host by option("--host", help = "Address to listen on; anything but localhost exposes your books to the network").default("127.0.0.1")
    val port by option("--port").int().default(8765)

    override fun run() = SqliteStore(db).use { store ->
        rag.server.HttpApi(service(store), host, port).use { api ->
            api.start()
            echo("rag serve: http://$host:${api.port}/ (Ctrl-C to stop)")
            Thread.currentThread().join()
        }
    }
}

/** "p. 13", "p. 13-15", "loc 3-loc 5" → shortened to "loc 3-5". */
internal fun citation(kind: String, start: String, end: String): String = when {
    kind == "location" -> if (start == end) start else "$start-${end.removePrefix("loc ")}"
    kind == "file" -> if (start == end) start else "$start–$end"  // en dash U+2013
    start == end -> "p. $start"
    else -> "p. $start-$end"
}

fun main(args: Array<String>) {
    // SentencePiece builds (snowflake-arctic-embed2, embeddinggemma) with --onnx-dir (SPEC §20.1).
    rag.sentencepiece.SentencePiece.install()
    val command = Rag().subcommands(IndexCommand(), StructureCommand(), EmbedCommand(), SearchCommand(), EvalCommand(), SummarizeCommand(), SubjectsCommand(), BooksCommand(), ModelsCommand(), DumpCommand(), McpCommand(), ServeCommand())
    val exitCode = try {
        command.parse(args)
        0
    } catch (e: CliktError) {
        command.echoFormattedHelp(e)
        // Clikt uses 1 for usage errors; the spec reserves 2 for bad arguments.
        if (e is UsageError) 2 else e.statusCode
    } catch (e: RagException) {
        System.err.println("Error: ${e.message}")
        e.exitCode
    } catch (e: SQLException) {
        System.err.println("Database error: ${e.message}")
        4
    } catch (e: androidx.sqlite.SQLiteException) {
        System.err.println("Database error: ${e.message}")
        4
    } catch (e: IllegalArgumentException) {
        System.err.println("Error: ${e.message}")
        2
    }
    exitProcess(exitCode)
}

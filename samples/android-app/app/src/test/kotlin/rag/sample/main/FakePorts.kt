package rag.sample.main

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import rag.RagException
import rag.catalog.FilesSource
import rag.catalog.FirstRunOffer
import rag.catalog.ModelOption
import rag.search.ChapterRef
import rag.search.Hit
import rag.search.MatchType
import rag.search.UnitRef

/** [MainPorts] for tests: answers set by the test, calls recorded in [calls] (and log lines in [logs]). */
class FakePorts : MainPorts {
    var setup = "Tier test, keyword search only"
    var chosen = false
    var offerAnswer = CompletableDeferred(FirstRunOffer(ModelOption.KeywordsOnly, emptyList()))
    var importProblems = emptyList<String>()
    var droppable = emptyList<String>() to 0
    var filesToIndex = true
    var results: Map<String, List<Hit>> = emptyMap()
    var searchError: RagException? = null
    val calls = mutableListOf<String>()
    val logs = mutableListOf<String>()
    override val jobs = MutableSharedFlow<JobsStatus>()

    override fun describeSetup() = setup
    override fun hasChosenModel() = chosen
    override suspend fun offer() = offerAnswer.await()
    override fun forgetChoice() { calls += "forgetChoice"; chosen = false }
    override fun download(storedName: String) { calls += "download $storedName" }
    override fun startImport(build: FilesSource) { calls += "startImport ${build.storedName}" }
    override fun use(storedName: String) { calls += "use $storedName"; chosen = true }
    override fun keywordsOnly() { calls += "keywordsOnly"; chosen = true }
    override fun embedLibrary() { calls += "embedLibrary" }
    override suspend fun importDir(build: FilesSource, path: String): List<String> { calls += "importDir ${build.storedName} $path"; return importProblems }
    override suspend fun dropOldModels() = droppable
    override fun booksDir() = "/books"
    override suspend fun hasFilesToIndex() = filesToIndex
    override fun indexBooks() { calls += "indexBooks" }
    override fun pickFile() { calls += "pickFile" }
    override suspend fun search(query: String, subject: String?, kind: String?, languages: List<String>?): Map<String, List<Hit>> {
        calls += "search '$query' subject $subject kind $kind languages $languages"
        searchError?.let { throw it }
        return results
    }
    override suspend fun open(hit: Hit, citation: String) { calls += "open $citation" }
    override fun log(message: String) { logs += message }

    companion object {
        /** A hit in [book] › [chapter], on pages [start]–[end] (labels as given), of [kind] ("file" pages for code). */
        fun hit(book: String, chapter: String, start: String, end: String = start, kind: String = "book", text: String = "Text of $chapter.") = Hit(
            score = 1.0, matchType = MatchType.LEXICAL,
            phrase = UnitRef("p", text, 1, 1, start, end),
            paragraph = UnitRef("g", text, 1, 2, start, end),
            chapter = ChapterRef(1, chapter, 1, 2, "c", start, end),
            bookId = 1, bookTitle = book, pageKind = if (kind == "code") "file" else "location", kind = kind, language = "en",
        )
    }
}

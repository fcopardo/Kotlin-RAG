package rag

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import rag.catalog.DefaultCatalog
import rag.catalog.LibraryModels
import rag.catalog.Platform
import rag.embed.OllamaEmbedder
import rag.embed.OnnxModels
import rag.store.SqliteStore

/** `rag models`: the embedding models a library needs, whether this machine has them, and how to get them (SPEC §20.1). */
internal class ModelsCommand : CliktCommand(name = "models") {
    override fun help(context: Context) = "List the embedding models a library needs, and how to get the missing ones."
    val db by option("--db").required()
    val ollamaUrl by option("--ollama-url", help = "Ollama base URL").default(OllamaEmbedder.DEFAULT_URL)
    val onnxDir by onnxDirOption()

    /**
     * Rules:
     * 1. `pulled = OllamaEmbedder.pulledModels(ollamaUrl)`. When it is null, echo first:
     *    `Ollama is not reachable at <ollamaUrl>: its models count as missing.`
     * 2. A stored name `s` is available when:
     *    - `s` contains `@`: [onnxDir] is given, `OnnxModels.forName(s)` is a build `m` with `m.storedName == s`, and both
     *      `onnxDir.resolve(m.modelFile)` and `onnxDir.resolve(m.vocabFile)` are files;
     *    - otherwise: `pulled` is not null and some name `p` in it has `OllamaEmbedder.serves(p, s)`.
     * 3. Open [db] with `SqliteStore(db).use { … }` and take
     *    `LibraryModels.needed(store.books(), DefaultCatalog.CATALOG, Platform.DESKTOP, ::available)`.
     * 4. No needed models: echo `No embeddings.`
     * 5. Otherwise, per needed model `n`, echo one line:
     *    `<n.storedName>  books <n.bookIds joined with ", ">  <complete or partial>  <ready or missing>`
     *    (two spaces between fields; `complete` when `n.complete`, `ready` when `n.available`), then, when `n.hint` is not
     *    null, a second line: four spaces and the hint.
     */
    override fun run() {
        val pulled = OllamaEmbedder.pulledModels(ollamaUrl)
        if (pulled == null) echo("Ollama is not reachable at $ollamaUrl: its models count as missing.")

        fun available(s: String): Boolean {
            if ('@' in s) {
                val dir = onnxDir ?: return false
                val m = OnnxModels.forName(s)?.takeIf { it.storedName == s } ?: return false
                return dir.resolve(m.modelFile).isFile && dir.resolve(m.vocabFile).isFile
            }
            return pulled != null && pulled.any { OllamaEmbedder.serves(it, s) }
        }

        val needed = SqliteStore(db).use { store ->
            LibraryModels.needed(store.books(), DefaultCatalog.CATALOG, Platform.DESKTOP, ::available)
        }

        if (needed.isEmpty()) {
            echo("No embeddings.")
            return
        }

        for (n in needed) {
            echo("${n.storedName}  books ${n.bookIds.joinToString(", ")}  ${if (n.complete) "complete" else "partial"}  ${if (n.available) "ready" else "missing"}")
            n.hint?.let { echo("    $it") }
        }
    }
}

package rag.catalog

import rag.store.BookModel
import rag.store.BookRow
import java.util.LinkedHashMap
import java.util.HashMap

/** Where a library is opened: the desktop (Ollama, or ONNX with `--onnx-dir`) or a phone (catalog builds). */
enum class Platform { DESKTOP, PHONE }

/**
 * One model a library has vectors from (SPEC §20.1).
 *
 * @param storedName the name recorded with the vectors ([rag.store.BookModel.model]).
 * @param model its catalog entry ([ModelCatalog.byName]), or null when the catalog doesn't know it.
 * @param bookIds the books with vectors from it, ascending.
 * @param complete whether all of those books' vectors from it are complete.
 * @param available whether this device can embed queries with it.
 * @param hint what to do to get it ([LibraryModels.hint]); null when [available].
 */
data class NeededModel(
    val storedName: String,
    val model: CatalogModel?,
    val bookIds: List<Long>,
    val complete: Boolean,
    val available: Boolean,
    val hint: String?,
)

/** The models a library needs, and how to get the missing ones (SPEC §20.1). Knows no model by name. */
object LibraryModels {
    /**
     * Rules:
     * 1. Go through [books] in order and each book's [BookRow.models] in order; one [NeededModel] per distinct
     *    [rag.store.BookModel.model] (the stored name), in the order stored names first appear.
     * 2. `bookIds`: the ids of the books that have it, ascending, without repeats.
     * 3. `complete`: true when every one of those [rag.store.BookModel]s has status `"complete"`.
     * 4. `model`: `catalog.byName(storedName)`.
     * 5. `available`: `isAvailable(storedName)`, called once per stored name. `hint`: null when available, else
     *    `hint(storedName, catalog, platform)`.
     */
    fun needed(books: List<BookRow>, catalog: ModelCatalog, platform: Platform, isAvailable: (String) -> Boolean): List<NeededModel> {
        val order = LinkedHashMap<String, MutableList<BookModel>>()
        val ids = HashMap<String, java.util.TreeSet<Long>>()
        for (book in books) for (bm in book.models) {
            order.getOrPut(bm.model) { mutableListOf() } += bm
            ids.getOrPut(bm.model) { java.util.TreeSet() } += book.id
        }
        return order.map { (s, bms) ->
            val available = isAvailable(s)
            NeededModel(
                s,
                catalog.byName(s),
                ids.getValue(s).toList(),
                bms.all { it.status == "complete" },
                available,
                if (available) null else hint(s, catalog, platform),
            )
        }
    }

    /**
     * What to do to search vectors stored as [storedName] on [platform]. `s` is [storedName], `model` is
     * `catalog.byName(s)`, `MB` is `(bytes + 500_000) / 1_000_000` with Long arithmetic.
     *
     * [Platform.DESKTOP], the first rule that applies:
     * 1. `model` is null: `'<s>' is not in the model catalog`
     * 2. `s` contains `@` and `catalog.build(s)` is a build `b`:
     *    `'<s>' vectors come from an ONNX build: pass --onnx-dir with the files of <b.pageUrl>`
     * 3. `s` contains `@` (no such build): `'<s>' vectors come from an ONNX build the catalog doesn't know`
     * 4. `model.ollama` is a source `o`: `Run: ollama pull <o.name>`
     * 5. Otherwise: `'<s>' has no Ollama source`
     *
     * [Platform.PHONE], with `b = catalog.build(s)`, the first rule that applies:
     * 1. `b` is null and `model` is null: `'<s>' is not in the model catalog`
     * 2. `b` is null: `<model.name> has no phone build for '<s>' vectors: search by keywords, or embed the library with a phone model`
     * 3. `b.delivery` is [Delivery.DOWNLOAD] and `catalog.modelOf(b).license.appMayDownload`:
     *    `Download <catalog.modelOf(b).name> (<MB of b.bytes> MB)`
     * 4. Otherwise, with `m = catalog.modelOf(b)`:
     *    `Get <m.name> from <b.pageUrl> and choose its folder (<m.license.id> license: <m.license.termsUrl>)`
     *
     * Text in angle brackets is replaced by its value, without the brackets; everything else is literal.
     */
    fun hint(storedName: String, catalog: ModelCatalog, platform: Platform): String {
        val s = storedName
        val model = catalog.byName(s)
        return when (platform) {
            Platform.DESKTOP -> when {
                model == null -> "'$s' is not in the model catalog"
                '@' in s && catalog.build(s) != null -> "'$s' vectors come from an ONNX build: pass --onnx-dir with the files of ${catalog.build(s)!!.pageUrl}"
                '@' in s -> "'$s' vectors come from an ONNX build the catalog doesn't know"
                model.ollama != null -> "Run: ollama pull ${model.ollama!!.name}"
                else -> "'$s' has no Ollama source"
            }
            Platform.PHONE -> {
                val b = catalog.build(s)
                when {
                    b == null && model == null -> "'$s' is not in the model catalog"
                    b == null -> "${model!!.name} has no phone build for '$s' vectors: search by keywords, or embed the library with a phone model"
                    else -> {
                        val m = catalog.modelOf(b)
                        if (b.delivery == Delivery.DOWNLOAD && m.license.appMayDownload) "Download ${m.name} (${(b.bytes + 500_000) / 1_000_000} MB)"
                        else "Get ${m.name} from ${b.pageUrl} and choose its folder (${m.license.id} license: ${m.license.termsUrl})"
                    }
                }
            }
        }
    }
}

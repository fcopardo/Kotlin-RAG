package rag.catalog

/** One choice on the first-run screen (SPEC §20.1). */
sealed interface ModelOption {
    /** The app downloads [build] (an Apache or MIT model). */
    data class Download(val build: FilesSource) : ModelOption

    /** The user gets [build] from its page and picks the folder (e.g. embeddinggemma, Gemma terms). */
    data class Import(val build: FilesSource) : ModelOption

    /** [build]'s files are already on the device. */
    data class UseInstalled(val build: FilesSource) : ModelOption

    /** No model: keyword search only. */
    data object KeywordsOnly : ModelOption
}

/** What the first-run screen shows: one recommended option, then the others in order. */
data class FirstRunOffer(val recommended: ModelOption, val others: List<ModelOption>)

/** Turns a [Recommendation] into the first-run screen's options (SPEC §20.1). Pure; knows no model by name. */
object FirstRun {
    /**
     * Rules. `rec` is the [Recommendation]; a build "is installed" when its stored name is in [installed].
     * 1. The builds considered, in this order, without repeats: `rec.download` (when not null), then `rec.userSupplied`,
     *    then `rec.alternatives`.
     * 2. Each becomes one option: [ModelOption.UseInstalled] when installed; otherwise [ModelOption.Download] for a build
     *    with [Delivery.DOWNLOAD] (only when [online]: offline it is left out), and [ModelOption.Import] for a build
     *    with [Delivery.USER_SUPPLIED] (online or not: importing needs no network).
     * 3. [ModelOption.KeywordsOnly] is always the last option.
     * 4. `recommended` is the first option of the list; `others` the rest. So with nothing at all,
     *    `FirstRunOffer(KeywordsOnly, emptyList())`.
     * 5. One exception to the order of rule 1: when `rec.download` is null or not installed, and some other considered
     *    build that covers the languages ([Recommendation.coversLanguages] for the download; for the others, a
     *    multilingual model, or [languagesNeedMultilingual] is false) IS installed, that installed build moves first
     *    (the first such in rule 1's order): a model already on the phone beats a download.
     *
     * @param languagesNeedMultilingual `ModelCatalog.needsMultilingual(<the documents' languages>)`, as given to the recommender.
     */
    fun offer(
        rec: Recommendation,
        catalog: ModelCatalog,
        installed: Set<String>,
        online: Boolean,
        languagesNeedMultilingual: Boolean,
    ): FirstRunOffer {
        // rule 1: the builds considered, in order, no repeats
        val considered = (listOfNotNull(rec.download) + rec.userSupplied + rec.alternatives).distinctBy { it.storedName }
        fun isInstalled(b: FilesSource) = b.storedName in installed
        fun covers(b: FilesSource) =
            if (b == rec.download) rec.coversLanguages else (catalog.modelOf(b).multilingual || !languagesNeedMultilingual)
        // rule 5: an installed build that covers the languages moves first, when the download isn't installed
        val ordered = if (rec.download == null || !isInstalled(rec.download)) {
            val first = considered.firstOrNull { it != rec.download && isInstalled(it) && covers(it) }
            if (first == null) considered else listOf(first) + considered.filter { it != first }
        } else considered
        // rule 2: one option per build
        val options = ordered.mapNotNull { b ->
            when {
                isInstalled(b) -> ModelOption.UseInstalled(b)
                b.delivery == Delivery.DOWNLOAD -> if (online) ModelOption.Download(b) else null
                else -> ModelOption.Import(b)
            }
        } + ModelOption.KeywordsOnly                                         // rule 3
        return FirstRunOffer(options.first(), options.drop(1))               // rule 4
    }
}

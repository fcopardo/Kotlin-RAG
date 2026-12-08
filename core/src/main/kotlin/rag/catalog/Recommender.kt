package rag.catalog

/**
 * What a device is offered at first run (SPEC §20.1).
 *
 * @param download the build the app downloads by default, or null when no downloadable build fits the device.
 * @param coversLanguages whether [download] serves the documents' languages: true when it is multilingual or only
 *   English (or code) is needed; false when [download] is null.
 * @param alternatives the other downloadable builds that fit, best first (the "use another model" list).
 * @param userSupplied builds the user gets themselves that rank above [download] (all that fit when [download] is
 *   null), best first, e.g. embeddinggemma.
 */
data class Recommendation(
    val download: FilesSource?,
    val coversLanguages: Boolean,
    val alternatives: List<FilesSource>,
    val userSupplied: List<FilesSource>,
)

/**
 * Picks the builds to offer on a device from a [ModelCatalog]. Pure: memory and languages are inputs, so rules are
 * tested with made-up devices. Knows no particular model; everything comes from the catalog's data.
 */
class Recommender(private val catalog: ModelCatalog) {
    /**
     * Rules:
     * 1. A build fits when `build.minDeviceMemoryBytes <= totalMemoryBytes`, and, on a [lowRam] device, only when
     *    `build.minDeviceMemoryBytes == 0`.
     * 2. Candidates: every build of [ModelCatalog.builds] that fits and whose model has [CatalogModel.scores512];
     *    the others are left out.
     * 3. `multi = ModelCatalog.needsMultilingual(languages)`. A candidate covers the languages when `!multi` or its
     *    model is [CatalogModel.multilingual]. Its score is its model's `scores512.multilingual` when `multi`, else
     *    `scores512.english`.
     * 4. Order the candidates by: covering first, then score descending, then the model's `scores512.overall`
     *    descending, then [FilesSource.storedName] ascending.
     * 5. Downloadable: candidates with [Delivery.DOWNLOAD] whose model's [ModelLicense.appMayDownload] is true, in
     *    that order. [Recommendation.download] is the first (or null); [Recommendation.alternatives] the rest.
     * 6. [Recommendation.coversLanguages]: whether `download` covers the languages (false when it is null).
     * 7. [Recommendation.userSupplied]: candidates with [Delivery.USER_SUPPLIED] that come before `download` in the
     *    order of rule 4 (every one of them when `download` is null), in that order.
     */
    fun recommend(totalMemoryBytes: Long, lowRam: Boolean, languages: Set<String>): Recommendation {
        val multi = ModelCatalog.needsMultilingual(languages)

        fun fits(b: FilesSource): Boolean =
            b.minDeviceMemoryBytes <= totalMemoryBytes && (!lowRam || b.minDeviceMemoryBytes == 0L)

        fun covers(b: FilesSource): Boolean =
            !multi || catalog.modelOf(b).multilingual

        fun score(b: FilesSource): Double {
            val s = catalog.modelOf(b).scores512!!
            return if (multi) s.multilingual else s.english
        }

        val ordered = catalog.builds()
            .filter { fits(it) && catalog.modelOf(it).scores512 != null }
            .sortedWith(
                compareByDescending<FilesSource> { covers(it) }
                    .thenByDescending { score(it) }
                    .thenByDescending { catalog.modelOf(it).scores512!!.overall }
                    .thenBy { it.storedName }
            )

        val downloadable = ordered.filter {
            it.delivery == Delivery.DOWNLOAD && catalog.modelOf(it).license.appMayDownload
        }

        val download = downloadable.firstOrNull()
        val alternatives = downloadable.drop(1)

        val userSupplied = ordered
            .filter { it.delivery == Delivery.USER_SUPPLIED }
            .filter { download == null || ordered.indexOf(it) < ordered.indexOf(download) }

        return Recommendation(
            download,
            download != null && covers(download),
            alternatives,
            userSupplied,
        )
    }
}

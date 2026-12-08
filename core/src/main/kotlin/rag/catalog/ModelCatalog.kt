package rag.catalog

/**
 * Queries over a list of [CatalogModel]s (SPEC §20.1). Knows no particular model: [DefaultCatalog] is one instance,
 * and an app may build its own.
 *
 * Construction rules (each failure is an IllegalArgumentException):
 * 1. Model names ([CatalogModel.name]) are unique; otherwise the message is `duplicate model name: <name>`.
 * 2. Build stored names ([FilesSource.storedName]) are unique across the whole catalog; otherwise the message is
 *    `duplicate stored name: <storedName>`. Rule 1 is checked first.
 */
class ModelCatalog(val models: List<CatalogModel>) {
    init {
        // Rule 1: check model names are unique
        val seenNames = mutableSetOf<String>()
        for (model in models) {
            require(!seenNames.contains(model.name)) { "duplicate model name: ${model.name}" }
            seenNames.add(model.name)
        }
        // Rule 2: check stored names are unique across all builds
        val seenStored = mutableSetOf<String>()
        for (model in models) {
            for (build in model.builds) {
                require(!seenStored.contains(build.storedName)) { "duplicate stored name: ${build.storedName}" }
                seenStored.add(build.storedName)
            }
        }
    }

    /**
     * The model a stored or typed name refers to, or null.
     * 1. [name] is trimmed; a blank name gives null.
     * 2. A build whose [FilesSource.storedName] equals the name exactly gives that build's model
     *    ("nomic-embed-text@onnx-int8" → nomic-embed-text).
     * 3. Otherwise the name is cut at its first `@`, then at its first `:` (an Ollama tag), and the model whose
     *    [CatalogModel.name] equals what is left is returned ("qwen3-embedding:0.6b" → qwen3-embedding,
     *    "mxbai-embed-large@other" → mxbai-embed-large).
     * 4. Otherwise null. Matching is case-sensitive.
     */
    fun byName(name: String): CatalogModel? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null

        // Rule 2: exact match against stored names
        for (model in models) {
            for (build in model.builds) {
                if (build.storedName == trimmed) return model
            }
        }

        // Rule 3: cut at first '@', then at first ':'
        val base = trimmed.substringBefore('@').substringBefore(':')
        if (base.isEmpty()) return null
        return models.firstOrNull { it.name == base }
    }

    /** The build whose stored name equals [storedName] (trimmed) exactly, or null. */
    fun build(storedName: String): FilesSource? {
        val trimmed = storedName.trim()
        for (model in models) {
            for (b in model.builds) {
                if (b.storedName == trimmed) return b
            }
        }
        return null
    }

    /** Every build of every model: models in catalog order, each model's builds in its order. */
    fun builds(): List<FilesSource> = models.flatMap { it.builds }

    /** The model [build] belongs to (compared with `==`); IllegalArgumentException `not in the catalog: <storedName>` otherwise. */
    fun modelOf(build: FilesSource): CatalogModel {
        for (model in models) {
            if (model.builds.any { it == build }) return model
        }
        throw IllegalArgumentException("not in the catalog: ${build.storedName}")
    }

    /**
     * Models ranked for documents in [languages], best first.
     * 1. Scores are [CatalogModel.scoresFull] when [full], else [CatalogModel.scores512]; models without them are left out.
     * 2. When [needsMultilingual] (languages): only models with [CatalogModel.multilingual], ordered by
     *    [EvalScores.multilingual] descending.
     * 3. Otherwise every model with scores, ordered by [EvalScores.english] descending.
     * 4. Ties: [EvalScores.overall] descending, then [CatalogModel.name] ascending.
     */
    fun ranked(languages: Set<String>, full: Boolean = false): List<CatalogModel> {
        val multi = needsMultilingual(languages)
        return models
            .filter { scores(it, full) != null && (!multi || it.multilingual) }
            .sortedWith(
                compareByDescending<CatalogModel> { if (multi) scores(it, full)!!.multilingual else scores(it, full)!!.english }
                    .thenByDescending { scores(it, full)!!.overall }
                    .thenBy { it.name }
            )
    }

    private fun scores(m: CatalogModel, full: Boolean) = if (full) m.scoresFull else m.scores512

    companion object {
        /**
         * Whether documents in [languages] (ISO 639 codes) need a multilingual model: true when any code, trimmed and
         * lower-cased, is not blank and not `en`, `zxx` (code) or `und` (undetermined). An empty set gives false.
         */
        fun needsMultilingual(languages: Set<String>): Boolean {
            val allowed = setOf("en", "zxx", "und")
            for (lang in languages) {
                val trimmed = lang.trim().lowercase()
                if (trimmed.isNotEmpty() && trimmed !in allowed) return true
            }
            return false
        }
    }
}

package rag.catalog

import rag.embed.EmbeddingModel

/** Small catalogs for the tests: valid files and scores, only what a test is about varies. */
internal object CatalogFixtures {
    const val GIB = 1024L * 1024 * 1024
    private const val REV = "0123456789abcdef0123456789abcdef01234567"
    private val FILE = ModelFile("onnx/model.onnx", 100, "a".repeat(64))
    private val VOCAB = ModelFile("vocab.txt", 10, "b".repeat(64))

    /** Every set at [english] except the three multilingual ones at [multilingual]. */
    fun scores(multilingual: Double, english: Double) =
        EvalScores(multilingual, multilingual, multilingual, english, english, english, english, english)

    fun build(storedName: String, delivery: Delivery = Delivery.DOWNLOAD, minBytes: Long = 0) = FilesSource(
        storedName = storedName, repository = "org/$storedName", revision = REV, files = listOf(FILE, VOCAB),
        modelFile = FILE.path, tokenizerFile = VOCAB.path, tokenizer = TokenizerKind.WORDPIECE, pooling = PoolingKind.MEAN,
        delivery = delivery, parity = null, minDeviceMemoryBytes = minBytes,
    )

    fun model(
        name: String,
        multilingual: Boolean = true,
        scores512: EvalScores? = scores(0.5, 0.5),
        scoresFull: EvalScores? = scores512,
        license: ModelLicense = ModelLicense.APACHE_2,
        builds: List<FilesSource> = emptyList(),
    ) = CatalogModel(EmbeddingModel(name), 768, multilingual, license, scores512, scoresFull, listOf(OllamaSource(name)) + builds)
}

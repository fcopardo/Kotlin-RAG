package rag.catalog

import rag.embed.EmbeddingModel

/**
 * The models measured in Phases 11–12 (SPEC §19.4, §20.3). Scores are hybrid recall@5 from `.qwen-runs/eval/full.tsv`
 * (*Compose*: the 40-question English set). Phone builds are pinned to the revision their parity was measured on.
 * An app may pass its own [ModelCatalog] instead.
 */
object DefaultCatalog {
    private const val GIB = 1024L * 1024 * 1024

    /** Total RAM of the large tier (§15.9): phones sold as 6 GB report about 5.3–5.6 GiB. */
    const val LARGE_DEVICE_BYTES = 5L * GIB

    private fun s(vararg v: Double) = EvalScores(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])

    val MXBAI_EMBED_LARGE_INT8 = FilesSource(
        storedName = "mxbai-embed-large",
        repository = "mixedbread-ai/mxbai-embed-large-v1",
        revision = "b33106f585b9ce46904ad7443a3b52b7a63e231c",
        files = listOf(
            ModelFile("onnx/model_quantized.onnx", 336_983_163, "11bda26d2ee754b20d46c90d0fae7eb5a71e0f947e74261afd6ad640ebbcfa7f"),
            ModelFile("vocab.txt", 231_508, "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3"),
        ),
        modelFile = "onnx/model_quantized.onnx",
        tokenizerFile = "vocab.txt",
        tokenizer = TokenizerKind.WORDPIECE,
        pooling = PoolingKind.CLS,
        delivery = Delivery.DOWNLOAD,
        parity = 0.9973,
        minDeviceMemoryBytes = LARGE_DEVICE_BYTES,
    )

    val NOMIC_EMBED_TEXT_INT8 = FilesSource(
        storedName = "nomic-embed-text@onnx-int8",
        repository = "nomic-ai/nomic-embed-text-v1.5",
        revision = "e9b6763023c676ca8431644204f50c2b100d9aab",
        files = listOf(
            ModelFile("onnx/model_quantized.onnx", 137_296_292, "b4342336debaea79de872370664b0aaeb67dea4605513d00ee236ea871a81f27"),
            ModelFile("vocab.txt", 231_508, "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3"),
        ),
        modelFile = "onnx/model_quantized.onnx",
        tokenizerFile = "vocab.txt",
        tokenizer = TokenizerKind.WORDPIECE,
        pooling = PoolingKind.MEAN,
        delivery = Delivery.DOWNLOAD,
        parity = 0.974,
        minDeviceMemoryBytes = 0,
    )

    /** Apache default for large phones (§20.3); under the parity bar, so a variant. Memory confirmed in step 5. */
    val SNOWFLAKE_ARCTIC_EMBED2_INT8 = FilesSource(
        storedName = "snowflake-arctic-embed2@onnx-int8",
        repository = "Snowflake/snowflake-arctic-embed-l-v2.0",
        revision = "ac6544c8a46e00af67e330e85a9028c66b8cfd9a",
        files = listOf(
            ModelFile("onnx/model_quantized.onnx", 569_721_975, "4b164a8bd09dd9806e035bdf3c34a2d81848b3db9642ba2e342b8367c00872d8"),
            ModelFile("tokenizer.json", 17_083_074, "39feb9863a378165ab9c5c689047203d789422966c0c58721c5309fd039a8edc"),
        ),
        modelFile = "onnx/model_quantized.onnx",
        tokenizerFile = "tokenizer.json",
        tokenizer = TokenizerKind.SENTENCEPIECE_UNIGRAM,
        pooling = PoolingKind.CLS,
        delivery = Delivery.DOWNLOAD,
        parity = 0.9795,
        minDeviceMemoryBytes = LARGE_DEVICE_BYTES,
    )

    /** User-supplied (Gemma terms); passes parity, so it shares vectors with Ollama. Memory confirmed in step 5. */
    val EMBEDDINGGEMMA_INT8 = FilesSource(
        storedName = "embeddinggemma",
        repository = "onnx-community/embeddinggemma-300m-ONNX",
        revision = "5090578d9565bb06545b4552f76e6bc2c93e4a66",
        files = listOf(
            ModelFile("onnx/model_quantized.onnx", 567_874, "172efde319fe1542dc41f31be6154910b05b78f7a861c265c4600eec906bd6d8"),
            ModelFile("onnx/model_quantized.onnx_data", 308_890_624, "705626e28e4c23c82ade34566b4197d97f534c12275fa406dfb71e9937d388c0"),
            ModelFile("tokenizer.json", 20_323_312, "4dda02faaf32bc91031dc8c88457ac272b00c1016cc679757d1c441b248b9c47"),
        ),
        modelFile = "onnx/model_quantized.onnx",
        tokenizerFile = "tokenizer.json",
        tokenizer = TokenizerKind.SENTENCEPIECE_BPE,
        pooling = PoolingKind.SENTENCE_EMBEDDING,
        delivery = Delivery.USER_SUPPLIED,
        parity = 0.9924,
        minDeviceMemoryBytes = 0,
    )

    val MODELS: List<CatalogModel> = listOf(
        CatalogModel(
            EmbeddingModel.EMBEDDINGGEMMA, 768, multilingual = true, ModelLicense.GEMMA,
            s(0.7, 0.7, 0.7, 0.775, 1.0, 0.95, 0.95, 0.95), s(0.7, 0.7, 0.8, 0.85, 1.0, 0.95, 0.95, 0.9),
            listOf(OllamaSource("embeddinggemma"), EMBEDDINGGEMMA_INT8),
        ),
        CatalogModel(
            EmbeddingModel.SNOWFLAKE_ARCTIC_EMBED2, 1024, multilingual = true, ModelLicense.APACHE_2,
            s(0.6, 0.6, 0.8, 0.725, 1.0, 1.0, 0.9, 0.85), s(0.55, 0.7, 0.8, 0.75, 1.0, 1.0, 0.9, 0.9),
            listOf(OllamaSource("snowflake-arctic-embed2"), SNOWFLAKE_ARCTIC_EMBED2_INT8),
        ),
        CatalogModel(
            EmbeddingModel.BGE_M3, 1024, multilingual = true, ModelLicense.MIT,
            s(0.55, 0.9, 0.7, 0.7, 0.9, 0.95, 0.9, 0.85), s(0.55, 0.7, 0.7, 0.75, 1.0, 0.95, 0.95, 0.8),
            listOf(OllamaSource("bge-m3")),
        ),
        CatalogModel(
            EmbeddingModel.QWEN3_EMBEDDING, 1024, multilingual = true, ModelLicense.APACHE_2,
            s(0.6, 0.7, 0.7, 0.7, 0.95, 1.0, 0.9, 0.85), s(0.65, 0.8, 0.7, 0.775, 0.95, 0.95, 0.9, 0.85),
            listOf(OllamaSource("qwen3-embedding:0.6b")),
        ),
        CatalogModel(
            EmbeddingModel.NOMIC_EMBED_TEXT_V2, 768, multilingual = true, ModelLicense.APACHE_2,
            s(0.6, 0.7, 0.7, 0.725, 0.9, 0.95, 0.9, 0.8), s(0.55, 0.8, 0.7, 0.725, 0.9, 0.95, 0.9, 0.8),
            listOf(OllamaSource("nomic-embed-text-v2-moe")),
        ),
        CatalogModel(
            EmbeddingModel.GRANITE_EMBEDDING, 768, multilingual = true, ModelLicense.APACHE_2,
            s(0.3, 0.7, 0.4, 0.8, 0.9, 1.0, 0.9, 0.8), s(0.35, 0.6, 0.4, 0.8, 0.9, 1.0, 0.9, 0.8),
            listOf(OllamaSource("granite-embedding:278m")),
        ),
        CatalogModel(
            EmbeddingModel.MXBAI_EMBED_LARGE, 1024, multilingual = false, ModelLicense.APACHE_2,
            s(0.4, 0.1, 0.2, 0.8, 0.95, 0.95, 0.9, 0.75), s(0.4, 0.1, 0.4, 0.775, 0.95, 1.0, 0.9, 0.9),
            listOf(OllamaSource("mxbai-embed-large"), MXBAI_EMBED_LARGE_INT8),
        ),
        CatalogModel(
            EmbeddingModel.NOMIC_EMBED_TEXT, 768, multilingual = false, ModelLicense.APACHE_2,
            s(0.4, 0.1, 0.4, 0.725, 0.85, 0.95, 0.9, 0.85), s(0.45, 0.1, 0.5, 0.75, 0.85, 0.95, 0.9, 0.8),
            listOf(OllamaSource("nomic-embed-text"), NOMIC_EMBED_TEXT_INT8),
        ),
    )

    val CATALOG: ModelCatalog by lazy { ModelCatalog(MODELS) }
}

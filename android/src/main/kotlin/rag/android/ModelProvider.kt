package rag.android

import rag.embed.Embedder
import rag.embed.OnnxModel
import rag.embed.OnnxModels
import java.io.Closeable

/**
 * Loads and unloads embedding models for a [RagEngine] (SPEC §19.2). The engine hands it its [ModelPolicy]
 * with [bind], then asks it for what each operation needs. It owns what it loads; which model, and how many
 * at once, the policy decides.
 */
interface ModelProvider : Closeable {
    /** The policy to follow; the engine calls this once, before anything else. */
    fun bind(policy: ModelPolicy)

    /** The embedder for indexing and searching on this device, loading it if needed; null means keywords only. */
    fun embedder(): Embedder?

    /**
     * The models a document in [language] is embedded with, in order (SPEC §19.4); empty: just [embedder]'s.
     * The engine asks [embedderFor] each in turn, so a provider that holds one model at a time can swap between them.
     */
    fun indexModels(language: String): List<OnnxModel> = emptyList()

    /** The model a search over documents in [languages] uses; null: [embedder]'s. */
    fun searchModel(languages: Set<String>): OnnxModel? = null

    /** The embedder for [model], loading it as the policy allows; null when it can't be had. Default: [embedder]. */
    fun embedderFor(model: OnnxModel): Embedder? = embedder()

    /**
     * Whether vectors stored as [storedName] can be searched here: the provider could open that model now (its files
     * are on the device), without loading it (SPEC §20.1, [RagEngine.modelStatus]). Default: false.
     */
    fun has(storedName: String): Boolean = false

    /** The model [embedder] would load, without loading it; null when unknown (a fixed embedder) or none. */
    fun defaultModel(): OnnxModel? = null
}

/** One embedder chosen by the caller, or none: what `RagEngine(context, dbFile, embedder)` uses. Never closes it. */
class FixedModelProvider(private val embedder: Embedder?) : ModelProvider {
    override fun bind(policy: ModelPolicy) {}

    override fun embedder(): Embedder? = embedder

    override fun has(storedName: String): Boolean = embedder?.model == storedName

    /** The embedder belongs to the caller. */
    override fun close() {}
}

/**
 * Opens models through [open] (which returns null when a model's files are missing), keeps them loaded, and never
 * holds more than the bound policy's [ModelPolicy.maxLoadedModels] for [memory] at once: asking for one more
 * closes the least recently used first. [embedder] is the bound policy's model for this device's tier.
 *
 * @param open opens a model for a tier under a policy (whose [ModelPolicy.sessionOptions] it applies); the result
 *   is closed when evicted if it is [AutoCloseable].
 * @param present whether a known build's files are on the device, for [has]; never loads anything.
 */
class CachingModelProvider(
    private val memory: DeviceMemory,
    private val present: (OnnxModel) -> Boolean,
    private val open: (OnnxModel, DeviceTier, ModelPolicy) -> Embedder?,
) : ModelProvider {
    /** Without a way to tell which files are present: [has] is always false. */
    constructor(memory: DeviceMemory, open: (OnnxModel, DeviceTier, ModelPolicy) -> Embedder?) : this(memory, { false }, open)

    private var policy: ModelPolicy? = null

    /** Loaded embedders in access order: least recently used first. */
    private val loaded = LinkedHashMap<OnnxModel, Embedder>(0, 0.75f, true)

    /**
     * Rules:
     * 1. [bind] stores the policy. [embedder] and [embedderFor] before [bind] fail with IllegalStateException.
     * 2. [embedder] = `embedderFor(policy.model(policy.tier(memory)))`.
     * 3. [embedderFor] returns the loaded embedder for [model] if there is one (and marks it most recently used).
     *    Otherwise it first closes least recently used embedders until fewer than `policy.maxLoadedModels(memory)`
     *    remain (BEFORE opening: loading takes the memory, so the limit holds while the new one loads), then opens
     *    it with `open(model, policy.tier(memory), policy)` and keeps it as the most recently used. A null result
     *    is returned and not remembered (the files may arrive later); what was closed to make room stays closed.
     * 4. Closing means calling `close()` when the embedder is [AutoCloseable], and forgetting it.
     * 5. [loaded] lists the loaded models' `storedName`s, least recently used first.
     * 6. [close] closes every loaded embedder; the provider can be used again afterwards (it reopens on demand).
     */
    override fun bind(policy: ModelPolicy) {
        this.policy = policy
    }

    private fun requireBound() {
        check(policy != null) { "bind() must be called before using CachingModelProvider" }
    }

    override fun embedder(): Embedder? {
        requireBound()
        val p = policy!!
        return embedderFor(p.model(p.tier(memory)))
    }

    override fun indexModels(language: String): List<OnnxModel> {
        requireBound()
        return ModelRoutes.indexModels(policy!!, policy!!.tier(memory), language)
    }

    override fun searchModel(languages: Set<String>): OnnxModel? {
        requireBound()
        return ModelRoutes.searchModel(policy!!, policy!!.tier(memory), languages)
    }

    /** The embedder for [model], loading it (and unloading others) as the policy allows. */
    override fun embedderFor(model: OnnxModel): Embedder? {
        requireBound()
        // A read moves it to the newest position (access order).
        loaded[model]?.let { return it }
        // Need to open: make room first by evicting least recently used
        val max = policy!!.maxLoadedModels(memory)
        while (loaded.size >= max) {
            val oldest = loaded.entries.first()
            loaded.remove(oldest.key)
            oldest.value.closeSilent()
        }
        // Open the model
        val embedder = open(model, policy!!.tier(memory), policy!!)
        if (embedder != null) {
            loaded[model] = embedder
        }
        return embedder
    }

    override fun defaultModel(): OnnxModel? {
        requireBound()
        return policy!!.model(policy!!.tier(memory))
    }

    /** True when [storedName] is a known build ([OnnxModels.forName], same stored name) whose files are [present]. */
    override fun has(storedName: String): Boolean =
        OnnxModels.forName(storedName)?.takeIf { it.storedName == storedName }?.let(present) ?: false

    /** Stored names of the loaded models, least recently used first. */
    fun loaded(): List<String> = loaded.keys.map { it.storedName }

    override fun close() {
        loaded.values.forEach { it.closeSilent() }
        loaded.clear()
    }
}

private fun Embedder.closeSilent() {
    if (this is AutoCloseable) close()
}

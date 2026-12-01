package rag.sentencepiece

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.util.Base64

/**
 * Reads a Hugging Face tokenizer.json into an [SpmModel] (SPEC §20.1). Only the two pipelines of [SpmModel] are
 * accepted; anything else fails with `unsupported tokenizer.json: <what>`, so a new model's tokenizer is never run
 * half understood.
 */
object TokenizerJson {
    private const val META = "▁"

    /** Default for a tokenizer.json without truncation: embeddinggemma's context length. */
    const val DEFAULT_MAX_LENGTH = 2048

    fun load(file: File): SpmModel = file.inputStream().buffered().use(::load)

    @OptIn(ExperimentalSerializationApi::class)
    fun load(input: InputStream): SpmModel = parse(Json.decodeFromStream<JsonObject>(input))

    private fun unsupported(what: String): Nothing = throw IllegalArgumentException("unsupported tokenizer.json: $what")

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.obj(): JsonObject? = if (this == null || this is JsonNull) null else jsonObject

    fun parse(root: JsonObject): SpmModel {
        val model = root["model"].obj() ?: unsupported("no model")
        val kind = when (model.str("type")) {
            "Unigram" -> SpmKind.UNIGRAM
            "BPE" -> SpmKind.BPE
            else -> unsupported("model ${model.str("type")}")
        }
        val pieces: Array<String>
        var scores = DoubleArray(0)
        var merges = emptyList<Pair<String, String>>()
        var unkId: Int
        if (kind == SpmKind.UNIGRAM) {
            val vocab = model["vocab"]!!.jsonArray
            pieces = Array(vocab.size) { vocab[it].jsonArray[0].jsonPrimitive.content }
            scores = DoubleArray(vocab.size) { vocab[it].jsonArray[1].jsonPrimitive.double }
            unkId = model["unk_id"]?.jsonPrimitive?.intOrNull ?: -1
        } else {
            if (model.str("continuing_subword_prefix") != null || model.str("end_of_word_suffix") != null) unsupported("BPE affixes")
            if (model["dropout"].let { it != null && it !is JsonNull }) unsupported("BPE dropout")
            if (model["ignore_merges"]?.jsonPrimitive?.booleanOrNull == true) unsupported("BPE ignore_merges")
            val vocab = model["vocab"]!!.jsonObject
            val byId = arrayOfNulls<String>(vocab.size)
            for ((piece, id) in vocab) {
                val i = id.jsonPrimitive.int
                if (i !in byId.indices || byId[i] != null) unsupported("BPE vocabulary ids must be 0 until ${vocab.size}")
                byId[i] = piece
            }
            pieces = Array(byId.size) { byId[it]!! }
            merges = model["merges"]!!.jsonArray.map { m ->
                if (m is JsonArray) m[0].jsonPrimitive.content to m[1].jsonPrimitive.content
                else m.jsonPrimitive.content.let { it.substringBefore(' ') to it.substringAfter(' ') }
            }
            unkId = model.str("unk_token")?.let { vocab[it]?.jsonPrimitive?.int } ?: -1
        }
        val byteFallback = model["byte_fallback"]?.jsonPrimitive?.booleanOrNull ?: false

        // Normalizer: Precompiled, Replace " {2,}" -> " " (Unigram), Replace " " -> "▁" (BPE), alone or in a Sequence.
        var charsmap: ByteArray? = null
        var collapseSpaces = false
        var spaceToMeta = false
        val normalizers = root["normalizer"].obj()?.let { n ->
            if (n.str("type") == "Sequence") n["normalizers"]!!.jsonArray.map { it.jsonObject } else listOf(n)
        }.orEmpty()
        for (n in normalizers) {
            val pattern = n["pattern"].obj()
            when {
                n.str("type") == "Precompiled" -> charsmap = Base64.getDecoder().decode(n.str("precompiled_charsmap") ?: unsupported("empty charsmap"))
                n.str("type") == "Replace" && pattern?.str("Regex") == " {2,}" && n.str("content") == " " -> collapseSpaces = true
                n.str("type") == "Replace" && pattern?.str("String") == " " && n.str("content") == META -> spaceToMeta = true
                else -> unsupported("normalizer $n")
            }
        }

        // Pre-tokenizer: Metaspace (always prepend, split), or Split on " " which does nothing once spaces are "▁".
        var metaspace = false
        root["pre_tokenizer"].obj()?.let { p ->
            when {
                p.str("type") == "Metaspace" && p.str("replacement") == META &&
                    (p.str("prepend_scheme") == "always" || (p.str("prepend_scheme") == null && p["add_prefix_space"]?.jsonPrimitive?.boolean == true)) &&
                    p["split"]?.jsonPrimitive?.booleanOrNull != false -> metaspace = true
                p.str("type") == "Split" && p["pattern"].obj()?.str("String") == " " && spaceToMeta -> Unit
                else -> unsupported("pre_tokenizer $p")
            }
        }

        // Post-processor: <bos> $A <eos>.
        val post = root["post_processor"].obj() ?: unsupported("no post_processor")
        if (post.str("type") != "TemplateProcessing") unsupported("post_processor ${post.str("type")}")
        val single = post["single"]!!.jsonArray.map { it.jsonObject }
        if (single.size != 3 || single[0]["SpecialToken"] == null || single[1]["Sequence"] == null || single[2]["SpecialToken"] == null) {
            unsupported("post_processor template $single")
        }
        val specials = post["special_tokens"]!!.jsonObject
        fun special(i: Int): Int {
            val name = single[i]["SpecialToken"]!!.jsonObject.str("id")!!
            return specials[name]!!.jsonObject["ids"]!!.jsonArray.single().jsonPrimitive.int
        }

        val added = root["added_tokens"]?.jsonArray.orEmpty().map { it.jsonObject }.map { a ->
            if (a["normalized"]?.jsonPrimitive?.booleanOrNull == true) unsupported("normalized added token ${a.str("content")}")
            if (a["single_word"]?.jsonPrimitive?.booleanOrNull == true) unsupported("single_word added token ${a.str("content")}")
            AddedToken(
                a.str("content")!!, a["id"]!!.jsonPrimitive.int,
                lstrip = a["lstrip"]?.jsonPrimitive?.booleanOrNull == true, rstrip = a["rstrip"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }
        val maxLength = root["truncation"].obj()?.get("max_length")?.jsonPrimitive?.int ?: DEFAULT_MAX_LENGTH

        if (kind == SpmKind.UNIGRAM && !metaspace) unsupported("Unigram without Metaspace")
        if (kind == SpmKind.BPE && (!spaceToMeta || metaspace || charsmap != null)) unsupported("BPE normalizer")
        return SpmModel(kind, pieces, scores, merges, unkId, byteFallback, added, charsmap, collapseSpaces, metaspace, spaceToMeta, special(0), special(2), maxLength)
    }
}

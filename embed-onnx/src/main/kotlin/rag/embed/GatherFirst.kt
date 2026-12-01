package rag.embed

/**
 * Moves per-tensor dequantization after an embedding lookup in an ONNX graph (SPEC §20.1, Phase 12 step 5).
 *
 * Some int8 exports (embeddinggemma's) dequantize the whole embedding table before the `Gather` that picks the rows of a
 * text's tokens, so every call turns 262,144 × 768 weights into floats (805 MB). With one scale and zero point for the
 * whole table, dequantizing only the gathered rows gives the same numbers. Knows no model: it rewrites the pattern.
 *
 * ONNX field numbers used: ModelProto.graph 7; GraphProto.node 1, initializer 5, output 12; NodeProto.input 1,
 * output 2, op_type 4, domain 7; TensorProto.dims 1 (int64, packed as [Proto.LEN] or repeated [Proto.VARINT]),
 * TensorProto.name 8; ValueInfoProto.name 1.
 */
object GatherFirst {
    /**
     * [model] (an ONNX ModelProto) with every match rewritten, or null when nothing matches. Rules:
     * 1. Parse the model; its graph is the single field 7 ([Proto.LEN]); none: null. Parse the graph: nodes are its
     *    fields 1, initializers its fields 5 (name: field 8; dims: every int64 in its fields 1), graph outputs its fields
     *    12 (name: field 1). A node's inputs are its fields 1 and outputs its fields 2, as strings, in order; op_type
     *    field 4; domain field 7 (absent means "").
     * 2. A match is a node `dq` and a node `g` where: `dq.op_type == "DequantizeLinear"` and `g.op_type == "Gather"`,
     *    both with domain "" or "ai.onnx"; `dq` has 2 or 3 inputs; `dq.inputs[0]` is an initializer; `dq.inputs[1]`
     *    (and `dq.inputs[2]` when present) are initializers whose dims multiply to 1 (no dims counts as 1); `d = dq.outputs[0]`
     *    is not a graph output; the only node with `d` among its inputs is `g`, and only as `g.inputs[0]`.
     * 3. Rewrite a match, with `x = dq.inputs[0]`, `e = g.outputs[0]` and `r = e + "_gathered"`: `g` gets `inputs[0] = x`
     *    and `outputs[0] = r`; `dq` gets `inputs[0] = r` and `outputs[0] = e`. Every other field of both nodes stays as
     *    it was, in its place. Node order: remove `dq` from where it was, and put it right after `g`.
     * 4. Write the graph back with its fields in their order, the nodes as rearranged, and the model with its graph
     *    field replaced; every other field is written as it was read.
     */
    fun rewrite(model: ByteArray): ByteArray? {
        val top = Proto.parse(model)
        val graphField = top.filter { it.number == 7 && it.wireType == Proto.LEN }.singleOrNull() ?: return null
        val graph = Proto.parse(graphField.bytes).toMutableList()

        fun strings(fields: List<ProtoField>, n: Int) = fields.filter { it.number == n }.map { it.string() }

        fun packed(bytes: ByteArray): List<Long> {
            val out = mutableListOf<Long>()
            var p = 0
            fun need(n: Int) { require(n >= 0 && p + n <= bytes.size) }
            fun varint(): Long {
                var result = 0L; var shift = 0; var count = 0
                while (true) {
                    need(1)
                    val b = bytes[p++].toInt() and 0xFF
                    count++
                    require(count <= 10) { "bad varint" }
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                }
            }
            while (p < bytes.size) out += varint()
            return out
        }

        fun dims(t: List<ProtoField>): List<Long> = t.filter { it.number == 1 }.flatMap { f ->
            if (f.wireType == Proto.VARINT) listOf(f.varint) else packed(f.bytes)
        }

        val inits = graph.filter { it.number == 5 }.associate { t ->
            val f = Proto.parse(t.bytes)
            strings(f, 8).first() to dims(f)
        }
        val graphOutputs = graph.filter { it.number == 12 }.map { strings(Proto.parse(it.bytes), 1).first() }.toSet()

        fun isScalar(name: String) = inits[name]?.fold(1L) { a, d -> a * d } == 1L

        fun op(f: List<ProtoField>) = strings(f, 4).firstOrNull()

        fun domainOk(f: List<ProtoField>) = (strings(f, 7).firstOrNull() ?: "") in setOf("", "ai.onnx")

        fun replaceFirst(fields: List<ProtoField>, n: Int, value: String): List<ProtoField> {
            var replaced = false
            return fields.map { f ->
                if (f.number == n && !replaced) { replaced = true; Proto.string(n, value) } else f
            }
        }

        var changed = false
        while (true) {
            val nodeIdx = graph.indices.filter { graph[it].number == 1 }
            val parsed = nodeIdx.associateWith { Proto.parse(graph[it].bytes) }
            val match = nodeIdx.firstNotNullOfOrNull { di ->
                val dq = parsed.getValue(di)
                val ins = strings(dq, 1)
                if (op(dq) != "DequantizeLinear" || !domainOk(dq) || ins.size !in 2..3 || ins[0] !in inits) return@firstNotNullOfOrNull null
                if (!ins.drop(1).all(::isScalar)) return@firstNotNullOfOrNull null
                val d = strings(dq, 2).first()
                if (d in graphOutputs) return@firstNotNullOfOrNull null
                val users = nodeIdx.filter { d in strings(parsed.getValue(it), 1) }
                if (users.size != 1) return@firstNotNullOfOrNull null
                val g = parsed.getValue(users[0]); val gIns = strings(g, 1)
                if (op(g) != "Gather" || !domainOk(g) || gIns.indexOf(d) != 0 || gIns.lastIndexOf(d) != 0) return@firstNotNullOfOrNull null
                Triple(di, users[0], ins[0])
            } ?: break
            val (di, gi, x) = match
            val dq = parsed.getValue(di); val g = parsed.getValue(gi)
            val e = strings(g, 2).first(); val r = e + "_gathered"
            val newG = replaceFirst(replaceFirst(g, 1, x), 2, r)
            val newDq = replaceFirst(replaceFirst(dq, 1, r), 2, e)
            val gField = Proto.len(1, Proto.write(newG)); val dqField = Proto.len(1, Proto.write(newDq))
            graph[gi] = gField
            graph.removeAt(di)
            val at = graph.indexOfFirst { it === gField }
            graph.add(at + 1, dqField)
            changed = true
        }
        if (!changed) return null
        val newGraph = Proto.len(7, Proto.write(graph))
        return Proto.write(top.map { if (it === graphField) newGraph else it })
    }
}

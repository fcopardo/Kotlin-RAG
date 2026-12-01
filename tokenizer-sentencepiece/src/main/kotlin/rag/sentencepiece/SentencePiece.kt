package rag.sentencepiece

import rag.catalog.TokenizerKind
import rag.embed.OnnxTokenizers

/** Plugs the SentencePiece tokenizers into `embed-onnx` (SPEC §20.1). Call once at startup; calling again is harmless. */
object SentencePiece {
    fun install() {
        OnnxTokenizers.register(TokenizerKind.SENTENCEPIECE_UNIGRAM, SentencePieceTokenizer::load)
        OnnxTokenizers.register(TokenizerKind.SENTENCEPIECE_BPE, SentencePieceTokenizer::load)
    }
}

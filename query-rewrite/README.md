# query-rewrite (experimental)

Searches a question several ways: a language model writes rewrites of it and a short hypothetical answer (HyDE),
each is searched, and the result lists are fused by reciprocal rank fusion. Measured in Phase 13 and not adopted
(SPEC §21.3): with llama3.2:3b it gained 1–2 questions per half of 230, within noise, at about 2 s of generation per
question on a Mac. It lives here, outside `core` and unpublished, so it can be tried again with another model or
prompt.

- `QueryRewriter`: the interface (`rewrites(query, n)`, `hypotheticalAnswer(query)`).
- `LlmRewriter(complete)`: over any text-generation call `(system, prompt, maxTokens) -> String`, e.g.
  `OllamaSummarizer(model)::complete` from `:embed-ollama`. Pure Kotlin; tested with a fake model.

## Re-running the measurement

1. Export the candidates with each question's variants searched (Ollama running, the model pulled; the evaluation
   books as for the other opt-in tests):

   ```
   RAG_OLLAMA=1 RAG_EVAL_DIM=512 RAG_REWRITE_MODEL=llama3.2:3b RAG_DUMP_CANDIDATES=$PWD/build/rewrite \
   RAG_BOOK_PDF=… RAG_BOOK_ES_PDF=… \
   ./gradlew :integration-tests:test --tests '*MultilingualEvalTest.one*' --tests '*DocumentEvalTest*' \
       --tests '*CodeEvalTest*' --tests '*EpubEvalTest*' --rerun
   ```

2. Fuse and report recall@5 per set and per half (tuning: even ids, held-out: odd ids), for several weights:

   ```
   python3 query-rewrite/eval/fuse.py build/rewrite
   ```

The baseline row (`original`) is today's search. A change is worth adopting when it beats it on the held-out half
by the Phase 13 targets (SPEC §21) and loses no set.

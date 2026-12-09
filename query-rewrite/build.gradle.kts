// Experimental (SPEC §21.3): rewrites of a question and a hypothetical answer from a language model, for searching
// a question several ways and fusing the results. Measured in Phase 13 and not adopted; kept apart from core so it
// can be tried again (another model, another prompt) without touching search. Pure Kotlin, no dependencies: the
// model is a `complete` function, e.g. `OllamaSummarizer(model)::complete` from :embed-ollama. Not published.

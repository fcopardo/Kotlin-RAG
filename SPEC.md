# Spec: Book PDF → Hierarchical RAG Index (Kotlin/JVM)

## 1. Goal

A Kotlin/JVM command-line tool, a **digestor**, that reads a book (**PDF**, or **EPUB** from Phase 8, §16) and splits its text into a hierarchy: **phrases → paragraphs → chapters → book**. It stores that hierarchy in a local database, with an **embedding** for each paragraph, and gives an LLM a search function. Search combines exact, keyword (BM25) and meaning-based (vector) matching. Each result returns the matching phrase, its full paragraph and its chapter's data, with page numbers for citation.

**Design goal: low memory.** The index should stay small on disk and in RAM, so many books fit on modest hardware. Each piece of text is stored once, and everything else points at it by offset. The full-text index doesn't store text. Vectors are truncated and quantized, and search keeps only compact binary vectors in RAM. §13 gives the budget.

### Known techniques this follows
- **Small-to-big / parent-document retrieval** (LangChain parent-document retriever; LlamaIndex hierarchical parser and auto-merging retriever): match small units, return the larger unit around them.
- **Sentence-window retrieval:** the closest phrase plus its whole paragraph.
- **Contextual retrieval** (Anthropic, 2024): add document context before embedding. Here that's the chapter-title prefix (§5.6).
- **Hybrid BM25 + dense search with reciprocal rank fusion** (§8.3).
- **RAPTOR** (Sarthi et al., 2024): a tree of summaries, so chapter- and book-level questions can be answered (§5.7, optional).
- **Matryoshka embeddings + binary quantization with rescoring** for small vectors (§5.6, §8.3).
- **Content-addressed dedup:** the master record (§6.3).

### Non-goals (v1)
- Scanned or image-only PDFs. There is no OCR. Fail with a clear error if a page range has no text layer.
- PDFs that need a user password to open. Fail with a clear error. PDFs encrypted with only an owner password (permission restrictions, common in published books) open without one and are accepted.
- DRM-protected EPUBs (Adobe ADEPT, Apple FairPlay, …) and fixed-layout EPUBs. Detect them and fail with a clear error (§16.2). DRM is never removed or worked around.
- Multi-column layout reconstruction beyond what PDFBox gives by default.
- A remote or server database, and remote embedding APIs. Everything runs locally.
- An approximate-nearest-neighbour (ANN) vector index. Brute-force similarity is enough at single-book scale (§8.3).

## 2. Terminology

The original spec used "index" for two different things. Use these terms instead:

| Term | Meaning |
|---|---|
| **TOC** | The book's table of contents ("Contents" pages). |
| **Unit** | One phrase, paragraph, chapter or book. |
| **Unit key** | The string identifier for one occurrence of a unit (§6). |
| **Master record** | All occurrences that share the same normalized text hash (§6.3). |
| **Book text** | The full normalized text of the book, stored in the DB. All offsets point into it. |
| **Embedding** | A float vector from the embedding model that represents a text's meaning. Texts with similar meaning have vectors with high cosine similarity. |
| **Matryoshka truncation** | Keeping only the first *d* dimensions of an embedding from a model trained so its leading dimensions carry the most meaning, then re-normalizing. |
| **int8 / binary vector** | A vector compressed to 1 byte per dimension (with a per-vector scale) or to 1 bit per dimension (the sign). |
| **PDF page** | Absolute page number in the PDF, 1-based. |
| **Printed page** | The page number printed in the TOC or on the page. |

## 3. Tech stack

- Kotlin 2.x, JVM 21, Gradle 9.8 with the Kotlin DSL. The Gradle daemon is pinned to JDK 21 too (`gradle/gradle-daemon-jvm.properties`), so a native arm64 JDK runs the build even when the system default is an Intel JDK.
- Android (Phase 7): Android Gradle Plugin 9.4, `compileSdk` 35, `minSdk` 26.
- Apache PDFBox **3.0.x**, for text extraction and the outline.
- `jsoup`, for EPUB's XHTML (Phase 8). It tolerates imperfect markup and runs on Android too. Zip reading uses `java.util.zip` from the JDK.
- `org.xerial:sqlite-jdbc` **3.43 or later**. It bundles FTS5, and 3.43 is the first version with `contentless_delete`.
- **Ollama** running locally (default `http://localhost:11434`). It serves the embedding model (§8.1) and, optionally, the summary model (§5.7).
- HTTP client: `java.net.http.HttpClient`, from the JDK. JSON: `kotlinx-serialization-json`.
- CLI parsing: `clikt`.
- Tests: JUnit 5. Test PDFs are generated with PDFBox inside the tests, plus one public-domain fixture (§11). Tests that need Ollama go behind a tag (§11).
- No other runtime dependencies without a reason.

## 4. CLI

```
rag index  --file <pdf|epub> --db <file> [--toc-pages <a-b[,c-d]>] [--location-size 2000] [--locale en] [--reindex] [--no-embed]
           [--ollama-url http://localhost:11434] [--embed-model mxbai-embed-large] [--embed-dim 512]
rag embed  --db <file> --book <bookId> [--ollama-url …] [--embed-model …] [--embed-dim …]  # (re)build embeddings only
rag summarize --db <file> --book <bookId> [--summary-model llama3.2:3b] [--ollama-url …] [--redo]  # Phase 6, §5.7; prints progress
rag eval   --db <file> --set <questions.jsonl> [--book <bookId>] [--k 5] [--mode all|hybrid|lexical|vector] [--details] [--lexical-weight 0.5] [--rrf-k 5]
rag books  --db <file>                                                                  # list indexed books
rag search --db <file> --query "<text>" [--k 5] [--book <bookId>] [--mode hybrid|lexical|vector] [--no-summaries] [--json] [--lexical-weight 0.5] [--rrf-k 5]
           [--front-matter-weight 0.5] [--summary-weight 1.0] [--max-summary-hits 2]   # calibration knobs
rag dump   --db <file> --book <bookId> [--chapters | --chapter <n> | --summaries]
```

- `--file` takes a PDF or an EPUB. The format comes from the content (`%PDF` header, or a zip whose `mimetype` entry is `application/epub+zip`), not the extension. `--pdf` stays as an alias of `--file`.
- `--toc-pages`: PDF pages (1-based, inclusive) that contain the TOC. This is optional; see §5.3 for how chapters are found without it. It's a usage error (exit 2) for an EPUB.
- `--location-size`: characters per synthetic page ("location") for an EPUB without a page list (§16.5).
- `index` is **idempotent**. A book is identified by the SHA-256 of the PDF file. Re-indexing the same file does nothing unless `--reindex` is passed, which deletes and rebuilds that book.
- `index` fails with exit code `5` if Ollama can't be reached or the model isn't pulled. In that case nothing for that book is committed. The error message tells the user to run `ollama pull <model>`.
- `--no-embed` stores the structure only; run `rag embed` later.
- `embed` rebuilds the embeddings for an already-indexed book without re-parsing it. Use it to switch models or dimensions, or to resume after an interrupted run. Changing the model or `--embed-dim` drops the book's existing vectors first.
- `--mode` defaults to `hybrid`.
- `eval` runs an evaluation set (§11) in each mode and prints recall@k, MRR, chapter recall and recall per question kind; `--details` shows each question's rank.
- One DB can hold many books.
- Exit codes: `0` ok, `2` bad arguments, `3` PDF unreadable/encrypted/no text, `4` DB error, `5` embedding backend unavailable or model mismatch.

## 5. Pipeline

### 5.1 Extract
- Extract text page by page with `PDFTextStripper`, with `setSortByPosition(true)`. Keep where each page starts in the book text.
- **Title:** the PDF's metadata title, or the file name without its extension when there is none (CtCI has none).
- **Header/footer removal:** for each page, the first 2 and last 2 non-empty lines are candidates.
  - **Key:** candidates are compared by their words of 2+ letters, lowercased. Page numbers and OCR noise in separators (`… I 6th Edition 195` vs. `… \ 6th Edition 196`) then don't split one footer into many keys. A line with no such words keys on its text with digits replaced by `#`, which catches bare page numbers. A line with neither letters nor digits (e.g. `}`) is never boilerplate.
  - **Book-wide:** a key on more than 30% of pages, **and on at least 3 pages**, is boilerplate and is dropped. The 3-page floor protects short documents, where a single page is already more than 30%.
  - **Headings are protected:** on a chapter's first page, a line equal to the chapter's title is kept, because a heading and its running headers share a key.
- **Running chapter headers** repeat only within their chapter, so they usually stay under the 30% rule. They're removed after chapter detection (§5.3). On every page of a chapter except its first:
  - an edge line whose key is on at least **40%** of the chapter's other pages (and at least 3) is dropped, e.g. CtCI's `Solutions to Chapter 1 | Arrays and Strings`, which doesn't match the chapter's own title;
  - an edge line equal to the chapter's title, once page numbers at either end are stripped **from both**, is dropped even in short chapters. Examples: `1. Composable functions 4`, and `5 Writing your first class 26`, where the leading `5` is the chapter number, not a page number.
- **Footnotes** are cleaned on the raw page text, before NFKC turns superscripts into plain digits (`Birch¹` → `Birch1`):
  - A footnote is a line starting with superscript digits.
  - A footnote that is only a URL is removed, together with its wrapped continuation lines (no spaces, URL punctuation, not just a number).
  - A footnote with prose is kept, without its marker.
  - A superscript in the body is removed only when its number is a footnote on the same page, so real superscripts (`n²`) stay.
  - *Jetpack Compose internals* has 35 footnotes, all URL-only.
- **TOC pages** are left out of the book text. They stay as empty pages, so PDF page numbers and offsets still line up. Otherwise searches would hit the list of titles instead of the chapters.

### 5.2 Normalize
Applied in this order, before splitting and before hashing:
1. Unicode NFKC. This expands ligatures, e.g. `ﬁ` → `fi`.
2. Normalize line endings to `\n`. Remove zero-width characters (U+200B, U+2060 word joiner, U+FEFF); ZWJ and ZWNJ are kept because some scripts need them. Then remove soft hyphens (U+00AD), joining the word across the line end when one is at a line end. CtCI has 411 of them; Standard Ebooks puts word joiners in titles like `1–500`.
3. Rejoin words hyphenated at line ends: `exam-\nple` → `example`. Do this only when the letters on **both** sides are lowercase, so `well-\nKnown` and `COVID-\n19` are kept. Real compounds split at a line end (`well-\nknown`) get joined; that's an accepted trade-off.
4. Collapse runs of spaces and tabs into one space. Trim trailing spaces on each line. Collapse 3 or more newlines into 2, so a paragraph gap is always exactly one blank line.

A word hyphenated across a page break isn't rejoined, because pages are normalized one at a time to keep page offsets exact.

The result is the **book text**. It is stored in the DB as-is, and every offset refers to it.

**Hash normalization** is an extra step used only to compute hashes: lowercase, collapse all whitespace (including `\n`) to one space, and trim. The hash is the first 16 hex characters of SHA-256 over the UTF-8 bytes.

### 5.3 Chapters
Strategies are tried in order. The first one that produces at least 2 chapters wins.

1. **PDF outline.** Use `PDDocumentOutline` items that point to a page (two levels). The title is the outline title, and the start is that PDF page.
   - **Contents:** an item titled "Contents" or "Table of Contents", at either level, isn't a chapter; it marks where the TOC starts. The TOC then continues while the following pages still look like a TOC, up to the next outline item. A page looks like a TOC when at least half of its lines are entries, or dot-leader runs whose page number OCR lost. If `--toc-pages` is given, those pages are used instead.
   - **Parts** (shared with EPUB, §16.4; `OutlineChapters`): top-level items are chapters and their children are sections, which are ignored. The exception is a top-level item with children for which **both** of these hold:
     1. some other top-level items have no children, *or* its title looks like a part (`Part …`, `Book …`, or a Roman numeral like `IX.`);
     2. its children don't look like sections: they aren't numbered under it (`5` → `5.1`), and they average at least 3 pages each.

     Its children then become chapters titled `Part › Child`. The part keeps a chapter of its own only if it starts before its first child. Real cases:
     - CtCI: parts ("IX. Interview Questions" → 17 chapters) mixed with plain chapters ("VI. Big O").
     - Kotlin for Android Developers: chapters with numbered sections ("5 …" → "5.1 …") next to plain front-matter items. No parts.
     - Jetpack Compose internals: every chapter has unnumbered 1–2-page sections. No parts.
2. **TOC pages** (only if `--toc-pages` is given). Parse each line with
   `^(?<title>.+?)[\s.·…_-]{2,}(?<page>\d+|[ivxlcdm]+)\s*$` (case-insensitive).
   - Skip a line that is just "Contents" or "Table of Contents".
   - **Top level only:** read TOC lines with their x position. Entries indented more than 3pt past the leftmost entry are sections, not chapters.
   - Entries whose page number is a Roman numeral are front matter and are not chapters.
   - **Page offset:** look for the first Arabic-numbered entry's title as a line on the PDF pages *after* the last TOC page, comparing hash-normalized text. Then `offset = foundPdfPage - printedPage`, and `pdfPage = printedPage + offset` for every entry.
   - **Check:** for each entry, confirm the title appears as a line on `pdfPage` or within ±2 pages. If it is found somewhere else in that window, use that page for this entry and the ones after it. If it isn't found, keep the computed page and log a warning.
3. **Fallback.** The whole book is one chapter titled "Book".

**Title matching** (used for the offset, the check, and chapter boundaries): compare hash-normalized lines. A title may also match two consecutive lines, because long headings wrap.

**Chapter boundaries:** a chapter starts at the **offset of its title line** (its own title, without a part prefix) on its start page, or at the top of the page if the line isn't found. When two starts land on the same offset (a part page with no text, then its first chapter), the later, more specific one wins. It ends just before the next chapter starts. Text before the first chapter becomes chapter **0**, titled "Front matter". Chapters are numbered from 1 in reading order, which can differ from the book's own numbering. In *Jetpack Compose internals*, "Prelude" is chapter 1 and "1. Composable functions" is chapter 2. The title keeps the book's own number. A chapter's `page_start` is the first page with text, so an image-only cover isn't counted.

Only one level of chapters is supported in v1. Nested entries (`1.1 …`) are treated as top-level chapters only if they appear in the TOC or outline at the top level.

### 5.4 Paragraphs
- A paragraph boundary is a **blank line**, i.e. `\n\s*\n`. PDFBox has to produce these, so set `setParagraphStart("")` and `setParagraphEnd("\n\n")` on the stripper. A plain `\n` is only a wrapped line.
- **Stored text is the exact substring.** A unit's text is always `bookText.substring(start, end + 1)`, trimmed, with its wrapped `\n`s kept. Newlines are flattened to spaces only where that matters: sentence splitting, and the embedding input (§5.6).
- **Page breaks:** pages are joined with `\n`, which continues the paragraph. The break starts a new paragraph (`\n\n`) when the previous page ends with `.?!:` and the next page doesn't start in lowercase, or when exactly one side of the break is a code listing.
- **Code listings:** during assembly, a run of 2 or more lines numbered n, n+1, … (blank lines between them allowed, plus up to 2 unnumbered wrapped lines) becomes one code block. The line numbers are removed from the book text itself, so offsets stay exact. A listing that continues onto the next page stays one block. Code paragraphs are flagged `is_code`, and their phrases are their lines.
- Paragraphs never cross chapter boundaries.
- **Size cap:** a paragraph longer than **400 tokens** is split at sentence boundaries into consecutive paragraphs of 400 tokens or fewer. For v1, approximate tokens as words × 1.3. This also keeps every paragraph inside the embedding model's context window.
- Empty paragraphs (only whitespace) are dropped.

### 5.5 Phrases
- Split each paragraph into sentences with fixed rules: a sentence ends at `.`, `?`, `!` or `…` (plus any closing quotes or brackets), followed by whitespace and then an uppercase letter, a digit or an opening quote or bracket. Then rejoin splits after common abbreviations (`Dr.`, `e.g.`, `Fig.` …) and single initials (`J.`). A period followed by a lowercase word isn't a sentence end.
  - Not `java.text.BreakIterator` (used until Phase 7, step 5): the JDK's and Android's (ICU) versions split differently in both directions. For example, the JDK splits "R.G. in the hope" and doesn't split before "(2) He is"; ICU does the opposite. The rules above are pure Kotlin, so a book gets the same phrases, and so the same unit keys, on both platforms.
- A phrase includes its ending punctuation (`.`, `?`, `!`, and any closing quote or bracket) and has its outer whitespace trimmed.
- **A phrase never crosses a paragraph boundary.** If a sentence spans a paragraph break, the break wins.
- A paragraph with no sentence terminator is one phrase.

### 5.6 Embed
- Embed every **paragraph**. Phrases, chapters and the book are not embedded in v1. At retrieval time a phrase is too short to carry much meaning, and a chapter is too long for one vector to represent.
- **Embedding input:** `documentPrefix + chapterTitle + "\n" + paragraphText`. For prose, `paragraphText` has its newlines flattened to spaces; code keeps its lines. Prefixing the chapter title adds context that a short paragraph lacks. The prefixes come from the `EmbeddingModel` config (§8.1): the default `mxbai-embed-large` uses no document prefix and an instruction prefix on queries; `nomic-embed-text` uses `search_document: ` / `search_query: `.
- Send paragraphs in batches of **32** per request (`POST /api/embed` with `input: [...]`).
- **Matryoshka truncation:** keep the first `--embed-dim` dimensions (default **512**, chosen over 256 on 2026-10-14 after the measurements in §11) and L2-normalize again. Both supported models are trained for truncation: `mxbai-embed-large` (1,024 dims; also trained for binary quantization) and `nomic-embed-text` v1.5 (768/512/256/128/64). Ollama returns vectors that are already normalized, so truncation happens client-side after normalization, a close approximation of the models' recipes; the evaluation in §11 checks the loss. `--embed-dim` must be a multiple of 64 and at most the model's size.
- **Quantize and store two forms. Floats are never stored.**
  - **int8:** `q[i] = round(v[i] / scale)` with `scale = max|v| / 127`. That's 1 byte per dimension plus a 4-byte scale. It's used to rescore candidates.
  - **binary:** bit `i` is set when `v[i] > 0`, packed into 64-bit words. That's 1 bit per dimension. It's used for the first-pass scan.
- **Resumable:** embeddings are written in their own transactions, one per batch, after the structural data is committed. A paragraph without a row in `embedding` gets embedded on the next `rag embed` run. A book counts as fully indexed only when every paragraph has an embedding (`book.embed_status = 'complete'`).
- Retry policy: up to 3 tries with exponential backoff (1s, 2s, 4s) per batch. After that, stop with exit code 5. The structure stays committed and `embed_status` stays `partial`.

### 5.7 Summaries (Phase 6, optional, RAPTOR-style; built)

**Why.** Paragraph vectors answer "where does the book say X?". They can't answer "what is chapter 5 about?" or "what does this book cover?", because no single paragraph says that. Summaries can. They're made once at index time, so a query costs the same as before: one more small binary scan.

**Scope.** Summaries are an optional, separate step (`rag summarize`) on a book that is already indexed and embedded. Search works the same without them.

#### 5.7.1 Model and settings
- **Backend:** Ollama `POST /api/generate`, `stream: false`, behind a `Summarizer` interface (§8.1). Nothing leaves the machine.
- **Default model:** `llama3.2:3b`, about 2 GB of RAM, and only while `summarize` runs. Alternatives are `qwen2.5:3b`, or `gemma3:1b` for very small machines. The model must be pulled; otherwise exit code 5 with the `ollama pull` hint, as for embeddings.
- **Options:** `temperature: 0`, `seed: 42`, `num_ctx: 4096`, `num_predict` = 2 × the word cap. Results are as repeatable as Ollama allows.
- **Prompt version:** the prompts below are version `v1`, stored with each summary. Changing a prompt means bumping the version, and `summarize` then treats older summaries as stale.

#### 5.7.2 The summary tree
Built per chapter from the existing paragraphs. No re-parsing.
1. **Sections:** consecutive paragraphs of a chapter, packed greedily up to **1,500 tokens** (words × 1.3, as in §5.4). That leaves room in a 4,096-token context for the prompt and the answer. A code paragraph contributes at most its first **15 lines**, followed by `…`, so listings can't fill the context.
2. **Section summary:** at most **120 words**, made from the section's text.
3. **Chapter summary:** at most **200 words**, made from the chapter's section summaries in order.
   - If those summaries are more than 2,500 tokens together, they're first reduced in groups of at most 12 into **group** summaries (at most 150 words each). This repeats until they fit.
   - In *Jetpack Compose internals*, "4. Compose UI" (about 26k tokens, ~18 sections) needs one group level.
   - A chapter with a single section gets its chapter summary straight from the paragraphs; there's no separate section summary.
4. **Book summary:** at most **250 words**, made from the chapter summaries in order. Front matter and boilerplate chapters (§22) are left out unless nothing else is left.

Every summary records the span of book text it covers (`char_start`–`char_end`) and its pages. That's what makes summary hits citable.

#### 5.7.3 Prompts (`v1`)
System prompt, for every level:
> You summarize parts of a technical book for a search index. Use only the text you are given. Do not add facts, opinions or examples. Keep names of APIs, classes, functions and terms exactly as written. Write plain prose, no lists, no headings, no preamble.

User prompt per level (`{…}` are filled in):
- **section:** `Book: {bookTitle}. Chapter: {chapterTitle}.\nSummarize this passage in at most {maxWords} words, covering every main point:\n\n{text}`
- **group / chapter:** `Book: {bookTitle}. Chapter: {chapterTitle}.\nThese are summaries of consecutive parts of the chapter, in order. Combine them into one summary of at most {maxWords} words that says what the chapter covers:\n\n{numbered summaries}`
- **book:** `Book: {bookTitle}.\nThese are summaries of the book's chapters, in order. Write one summary of at most {maxWords} words that says what the book covers and how it is organized:\n\n{chapter title: summary, …}`

**Cleaning the output:**
- Strip a leading preamble line ("Here is a summary…", "Summary:").
- Trim whitespace.
- If the text is over the word cap, cut it at the last sentence end before the cap.
- An empty result counts as a failure and is retried. The retry policy is the same as embeddings: 3 tries, backoff 1s, 2s, 4s.

#### 5.7.4 Storage and embedding
- Summaries are generated text, so they're stored **with** their text (`summary` table, §7). This is the one exception to "text stored once".
- Each summary is embedded like a paragraph, with **the book's own embedding model and dimension**, so summary and paragraph vectors are comparable. A book without embeddings gets keyword-searchable summaries only. The input is `documentPrefix + chapterTitle + "\n" + summaryText` (the book title for the book summary). It's truncated and quantized like paragraphs (512 dimensions, int8 + bits) and indexed in `summary_fts`.
- `book.summary_model`, `book.summary_prompt` and `book.summary_status` (`none` / `partial` / `complete`) track progress.

#### 5.7.5 Resuming, idempotency, invalidation
- Each summary is committed as it's made, so an interrupted run resumes: existing summaries with the same model and prompt version are kept, and only missing ones are generated, bottom-up.
- A chapter summary is made only when all of its sections (and groups) exist, and the book summary only when all chapter summaries exist.
- `--redo`, or a different `--summary-model`, deletes the book's summaries first.
- `rag index --reindex` deletes them with the book (cascade), together with their FTS rows.

#### 5.7.6 Cost (measured 2026-10-14, *Jetpack Compose internals*, `llama3.2:3b`, Apple M4 Pro)
- **Calls and time:** 62 summaries (53 section, 8 chapter, 1 book) in **220 s**. The estimate was 75 calls and 5–10 minutes.
  - **No group level was needed:** "4. Compose UI" has 14 sections whose summaries total ~2,200 tokens, under the 2,500 limit. The estimate of one group level was wrong.
- **Memory:** `llama3.2:3b` used **2.5 GB** in Ollama (estimated 2.6–2.8 GB), plus `mxbai-embed-large` (687 MB) to embed the summaries. Peak ~3.2 GB, only during `rag summarize`.
- **Storage:** +156 KB (2.96 → 3.12 MB): 47 KB of summary text in `summary` (116 KB with vectors) plus 56 KB of `summary_fts`. In RAM during search: 62 × 64 B ≈ **4 KB** of binary vectors.
- **Word caps held:** sections at most 120, chapters at most 198 of 200, the book 170 of 250.

## 6. Unit keys and master record

### 6.1 Unit key format
```
<hash>-<n><type>-<m><scope>
```
| Part | Meaning |
|---|---|
| `hash` | Unit hash (§5.2), 16 hex characters. |
| `n` | Occurrence count of this hash **within the scope**, **0-based**. |
| `type` | `p` phrase, `g` paragraph, `c` chapter, `b` book. |
| `m` | Ordinal of the scope unit: chapter number for `c`, book id for `b`. Front matter is chapter `0`. |
| `scope` | `c` for phrases and paragraphs, `b` for chapters. |

The book key is just `<hash>-0b`.

Examples:
- The phrase "The bike went really fast." first seen in chapter 1 → `3fa9c0d1e2b47a10-0p-1c`
- The same phrase seen a second time in chapter 1 → `…-1p-1c`
- The same phrase in chapter 2 → `…-0p-2c`

The key is a **derived identifier**, and it is unique per book. **It isn't stored.** It's rebuilt from `hash`, `occurrence`, `kind` and `chapter` (or `book_id` for chapters) when a unit is shown. A lookup by key parses it back into those parts and uses the hash index (`store.findByKey`). Keys stay stable across re-indexing, unlike row ids, so they're what citations and callers should hold on to. The parent link (phrase → paragraph → chapter → book) is stored explicitly as `parent_id`, not encoded in the key.

### 6.2 Unit value
Every unit stores `"<start>-<end>"`. These are character offsets into the book text: 0-based, `start` inclusive, `end` **inclusive**, pointing at the first and last character of the unit. Each unit also stores `page_start` and `page_end` (PDF pages).

### 6.3 Master record
`hash → [unit keys…]`, the list of every occurrence of that text across the whole DB. It comes from an index on `unit.hash`, so there is no separate table to keep in sync. It is used to find duplicates and boilerplate, and for the exact-match path in search.

Paragraphs with the same hash, the same embedding model and the same dimension share the same embedding. Before calling Ollama, look for an existing `embedding` row with that model and dimension on any unit with that hash, and copy it instead of embedding again.

## 7. Storage (SQLite)

**Store text once.** The book text lives only in `book.text`. Units store offsets and no text; their text is `book.text.substring(char_start, char_end + 1)`, cut in Kotlin because offsets count UTF-16 code units and SQL `substr` counts code points. The FTS tables are **contentless** (`content=''`): they hold only the inverted index, which is enough for `MATCH` and `bm25()`. `contentless_delete=1` lets a re-indexed book's rows be deleted. Only summaries (generated text, §5.7) store their own text.

```sql
PRAGMA foreign_keys = ON;

CREATE TABLE book (
  id            INTEGER PRIMARY KEY,
  file_sha256   TEXT NOT NULL UNIQUE,
  title         TEXT,
  text          TEXT NOT NULL,             -- the book text (§5.2): the only copy
  extractor     TEXT NOT NULL,             -- e.g. "pdfbox-3.0.8/norm-v1"
  chapter_strategy TEXT NOT NULL,          -- outline | toc | fallback
  page_offset   INTEGER,                   -- TOC strategy only
  embed_model   TEXT,                      -- e.g. "mxbai-embed-large"
  embed_dim     INTEGER,                   -- after truncation, e.g. 512
  embed_status  TEXT NOT NULL DEFAULT 'none' CHECK (embed_status IN ('none','partial','complete')),
  summary_model TEXT,                      -- Phase 6, e.g. "llama3.2:3b"
  summary_prompt TEXT,                     -- Phase 6, prompt version, e.g. "v1"
  summary_status TEXT NOT NULL DEFAULT 'none' CHECK (summary_status IN ('none','partial','complete')),
  created_at    TEXT NOT NULL
);

CREATE TABLE page (                      -- one row per page: a PDF page, a printed page or a location (§16.5)
  book_id INTEGER NOT NULL REFERENCES book(id) ON DELETE CASCADE,
  pdf_page INTEGER NOT NULL,               -- page ordinal, 1-based (the PDF page for PDFs); renamed `page_no` in schema v3
  char_start INTEGER NOT NULL,
  PRIMARY KEY (book_id, pdf_page)
);

CREATE TABLE unit (
  id          INTEGER PRIMARY KEY,
  book_id     INTEGER NOT NULL REFERENCES book(id) ON DELETE CASCADE,
  kind        TEXT NOT NULL CHECK (kind IN ('p','g','c','b')),
  hash        INTEGER NOT NULL,            -- 64-bit unit hash (§5.2), shown as 16 hex chars
  occurrence  INTEGER NOT NULL,            -- n in the key (§6.1)
  chapter     INTEGER,                     -- chapter number; NULL for the book unit
  parent_id   INTEGER REFERENCES unit(id) ON DELETE CASCADE,
  ordinal     INTEGER NOT NULL,            -- position within parent, 0-based; for chapters, the chapter number
  char_start  INTEGER NOT NULL,
  char_end    INTEGER NOT NULL,            -- inclusive
  page_start  INTEGER NOT NULL,
  page_end    INTEGER NOT NULL,
  title       TEXT,                        -- chapters only
  is_code     INTEGER NOT NULL DEFAULT 0,  -- paragraphs only: 1 for a code listing
  boilerplate INTEGER NOT NULL DEFAULT 0,  -- chapters only: title page, imprint, colophon, copyright page, license (§22)
  -- no text column (offsets into book.text) and no key column (keys are derived, §6.1)
);
CREATE INDEX unit_hash   ON unit(hash);          -- master record
CREATE INDEX unit_parent ON unit(parent_id, ordinal);
CREATE INDEX unit_book_kind ON unit(book_id, kind);

CREATE TABLE embedding (
  unit_id  INTEGER PRIMARY KEY REFERENCES unit(id) ON DELETE CASCADE,  -- paragraphs only
  model    TEXT NOT NULL,
  dim      INTEGER NOT NULL,             -- after truncation
  scale    REAL NOT NULL,                -- int8 scale: v[i] ≈ q[i] * scale
  vec_i8   BLOB NOT NULL,                -- dim bytes
  vec_bits BLOB NOT NULL                 -- dim / 8 bytes: sign bits, 64-bit words, little-endian
);

CREATE TABLE summary (                   -- Phase 6 (§5.7)
  id         INTEGER PRIMARY KEY,
  book_id    INTEGER NOT NULL REFERENCES book(id) ON DELETE CASCADE,
  unit_id    INTEGER NOT NULL REFERENCES unit(id) ON DELETE CASCADE,  -- the chapter, or the book unit for level 'book'
  level      TEXT NOT NULL CHECK (level IN ('section','group','chapter','book')),
  depth      INTEGER NOT NULL DEFAULT 0,  -- group reduction round, 0 for other levels
  ordinal    INTEGER NOT NULL,            -- order within (unit, level, depth)
  char_start INTEGER NOT NULL,            -- span of book text it covers
  char_end   INTEGER NOT NULL,            -- inclusive
  page_start INTEGER NOT NULL,
  page_end   INTEGER NOT NULL,
  model      TEXT NOT NULL,
  prompt     TEXT NOT NULL,               -- prompt version, e.g. "v1"
  text       TEXT NOT NULL,               -- generated, so it is stored
  embed_model TEXT, dim INTEGER, scale REAL, vec_i8 BLOB, vec_bits BLOB,
  UNIQUE (unit_id, level, depth, ordinal)
);

CREATE VIRTUAL TABLE para_fts    USING fts5(text, content='', contentless_delete=1, tokenize='porter unicode61');
CREATE VIRTUAL TABLE phrase_fts  USING fts5(text, content='', contentless_delete=1, tokenize='porter unicode61');
CREATE VIRTUAL TABLE summary_fts USING fts5(text, content='', contentless_delete=1, tokenize='porter unicode61');
-- rowid = unit.id (para_fts: kind 'g', phrase_fts: kind 'p') or summary.id.
-- Re-indexing a book deletes its FTS rows by rowid before deleting its units.
```

**Schema version:** `PRAGMA user_version`. Phases 1–5 create version 1. Versions are numbered in the order they ship. Phase 8 (built before Phase 6) is **version 2**: `book.format` (`pdf` | `epub`), `book.page_kind` (`pdf` | `print` | `location`), and `page.label` (the page's display name, e.g. `xii` or `loc 37`), with `page.pdf_page` renamed `page_no`. Migrating fills `format = 'pdf'`, `page_kind = 'pdf'`, and `label` from the page number. Old databases are detected by their columns, because the earliest ones report version 0. Phase 6 is **version 3**: it adds the `book.summary_*` columns and recreates `summary`, which is always empty before Phase 6 (detected by its missing `char_start` column). Phase 7 (§15.9) is **version 4**: `embedding` is keyed by `(unit_id, model)` and the new `book_model` table lists every model a book has. The migration rebuilds `embedding`, keeping every vector, and fills `book_model` from `book.embed_*`; old files are detected by `embedding`'s one-column primary key. Subjects (§8.5) are **version 5**: the new tables `book_subject`, `subject_vector` and `book_vector`, created empty on open. Books indexed before keep no metadata subjects until they're re-indexed.

The structural data for a book (book, pages, units, FTS) is written in **one transaction**. Embeddings are written afterwards, one transaction per batch (§5.6). The DB uses WAL mode.

## 8. Search ("peek")

### 8.1 Embedding backend

```kotlin
interface Embedder {
  val model: String
  val dim: Int
  fun embedDocuments(texts: List<String>): List<FloatArray>   // applies the document prefix
  fun embedQuery(text: String): FloatArray                     // applies the query prefix
}
```
- `OllamaEmbedder`: sends `POST {ollamaUrl}/api/embed` with body `{"model": m, "input": [...]}` and reads `embeddings`. At startup it checks the model with `GET /api/tags` and gets `dim` from a probe embedding.
- Default model **`mxbai-embed-large`** (1,024 dimensions, ~669 MB download, ~687 MB loaded). No document prefix; query prefix `"Represent this sentence for searching relevant passages: "`. Chosen on 2026-10-14 over `nomic-embed-text` (768 dims, ~370 MB loaded, document/query prefixes `"search_document: "` / `"search_query: "`) because of the evaluation in §11. nomic stays supported with `--embed-model nomic-embed-text`. Unknown models get no prefixes.
- Truncation and quantization (§5.6) happen in a pure `Quantizer` after the embedder, so every `Embedder` gets them.
- **Model consistency:** a search must use the same model (and dimension) as the book's `embed_model` and `embed_dim`. If they don't match, vector search for that book fails with exit code 5 and a hint to run `rag embed`. It never silently mixes vectors from different models.
- Tests use a `FakeEmbedder`: a deterministic hashed bag-of-words vector, so they don't need Ollama (§11).

**Summary backend (Phase 6, §5.7):**
```kotlin
enum class SummaryLevel { SECTION, GROUP, CHAPTER, BOOK }
data class SummaryTask(val level: SummaryLevel, val bookTitle: String, val chapterTitle: String?,
                       val inputs: List<String>, val maxWords: Int)
interface Summarizer {
  val model: String
  fun checkAvailable() {}
  fun summarize(task: SummaryTask): String   // raw model output; cleaned by SummaryText.clean (§5.7.3)
}
```
- `OllamaSummarizer` builds the `v1` prompts from a `SummaryTask` and calls `/api/generate` with the options in §5.7.1. `FakeSummarizer` returns the first sentence of each input.

### 8.2 API

`search(query: String, k: Int = 5, bookId: Long? = null, mode: Mode = HYBRID): List<Hit>`

```kotlin
enum class Mode { HYBRID, LEXICAL, VECTOR }
data class Hit(
  val score: Double,
  val matchType: MatchType,          // EXACT_BOOK | EXACT_CHAPTER | EXACT_PARAGRAPH | EXACT_PHRASE | LEXICAL | VECTOR | HYBRID | SUMMARY
  val phrase: UnitRef,               // closest phrase
  val paragraph: UnitRef,            // full paragraph text
  val chapter: ChapterRef,           // number, title, page range, unitKey (no full text)
  val bookId: Long,
  val bookTitle: String?,
  val summary: String? = null,       // set for SUMMARY hits (§5.7)
  val summaryLevel: String? = null,  // "section" | "group" | "chapter" | "book" for SUMMARY hits
)
data class UnitRef(val unitKey: String, val text: String, val pageStart: Int, val pageEnd: Int)
data class ChapterRef(val number: Int, val title: String, val pageStart: Int, val pageEnd: Int, val unitKey: String)
```

### 8.3 Steps
1. **Exact path** (this keeps the original spec's peek order). Hash the query (§5.2). Look it up in the master record, checking kinds in the order **book → chapter → paragraph → phrase**. Every match becomes a hit with score `1.0`:
   - a phrase match is that phrase, its paragraph and its chapter;
   - a paragraph match uses the paragraph's best phrase from step 4;
   - a chapter or book match uses its first paragraph and that paragraph's first phrase.
2. **Lexical path** (`HYBRID`, `LEXICAL`). Run FTS5 BM25 over `para_fts` and take the top `N = max(4k, 20)`. The query is the question's distinct words, each quoted (so FTS syntax is inert) and joined with `OR`. English stop words (`how`, `the`, `which` …) are dropped unless nothing else is left, because in an OR query they match nearly every paragraph and push the meaningful words down.
3. **Vector path** (`HYBRID`, `VECTOR`). Binary first pass, then int8 rescoring:
   - Call `embedQuery(query)`, then truncate and normalize it. The query stays float.
   - **First pass:** compute the Hamming distance between the query's sign bits and every paragraph's `vec_bits` in scope. Use `Long.bitCount` on 64-bit words; at 512 dimensions that's 8 words per paragraph. Keep the `R = max(10·k, 200)` nearest. With 100 candidates the evaluation lost a hit that float search found; with 200, compact search matched float search.
   - **Rescore:** read those `R` rows' `vec_i8` and `scale` from SQLite and compute `dot(query, q·scale)`. Keep the top `N`.
   - **In RAM:** only the binary vectors (plus their unit ids), cached per book. That's 64 bytes per paragraph at 512 dimensions, about 106 KB for this book. int8 vectors are read only for the `R` candidates.
   - Summary vectors (§5.7) go through the same binary → int8 path, with their own small per-book cache.
   - If Ollama is unreachable in `HYBRID` mode, log a warning and fall back to lexical only. In `VECTOR` mode, fail with exit code 5.
4. **Fusion** (`HYBRID`): weighted reciprocal rank fusion, `score = Σ weight / (k + rank)`, with **k = 5**, weight **0.5** for the lexical list and **1** for the vector list. In single-path modes, use that path's own ranking. `--lexical-weight` and `--rrf-k` override both for calibration.
   - **Why 0.5:** on questions that share no words with their answer, keyword hits are noise. At equal weight they pushed good vector hits out of the top 5 (mxbai hybrid recall@5 0.65, below vector-only 0.80).
   - **Why k = 5:** with the common k = 60, scores are so flat that a paragraph in both lists, even 20th in each, outscores the vector list's first hit (1/80 + 0.5/80 > 1/61). That's why every weight from 0.2 to 0.5 gave identical results. Measured on three sets (2026-10-14, recall@5 / MRR):

     | Setting | Compose (PDF) | Art of War, Standard Ebooks | Art of War, Gutenberg |
     |---|---|---|---|
     | k 60, weight 0.5 | 0.80 / 0.65 | 0.70 / 0.59 | 0.60 / 0.47 |
     | **k 5, weight 0.5** | **0.80 / 0.69** | **0.75 / 0.62** | **0.65 / 0.52** |
     | vector only | 0.80 / 0.70 | 0.80 / 0.65 | 0.65 / 0.56 |

     k = 5 is better or equal on every set. **Hybrid still doesn't beat vector-only** on these sets with mxbai-embed-large: the keyword list adds nothing measurable there, and on paraphrases it costs one question on the Standard Ebooks set. It's kept because it finds rare exact identifiers that embeddings blur, and because it keeps search working when Ollama is down (§8.3 step 3).
   - **Gated fusion was tried and rejected** (2026-10-14), recall@5 / MRR:

     | Strategy | Compose (mxbai) | Art of War SE | Art of War Gutenberg | Compose (nomic) |
     |---|---|---|---|---|
     | vector-only | 0.80 / 0.70 | 0.80 / 0.65 | 0.65 / 0.56 | 0.70 / 0.67 |
     | **RRF (kept)** | 0.80 / 0.69 | 0.75 / 0.62 | 0.65 / 0.52 | **0.75** / 0.65 |
     | agree: keyword ranks only re-rank the vector top 20 | 0.80 / 0.68 | 0.75 / 0.60 | 0.65 / 0.52 | 0.75 / 0.60 |
     | rare: agree, unless a query term is in ≤ 0.2% of paragraphs | 0.80 / 0.68 | 0.75 / 0.60 | 0.65 / 0.52 | 0.75 / 0.65 |
     | rare-only: keywords only when a query term is rare | 0.80 / 0.69 | 0.75 / 0.63 | 0.65 / 0.52 | 0.70 / 0.67 |

     - None beats RRF anywhere.
     - The harm isn't keyword-only noise: `agree` still loses the same question. Keyword agreement re-orders the vector list's own candidates, lifting a wrong one just above the answer.
     - Rare-term tests can't help: paraphrases use unusual words by design ("feats", "monarch's"), so the test fires exactly where keywords are noise.
     - RRF is the only strategy that never trails vector-only by more than one question, and the only one that rescues a weaker model (nomic: an API-name question the vectors miss).
     - The code was removed rather than kept as unused options.
   - **Summaries (Phase 6):** when the books in scope have summaries and `--no-summaries` isn't set, a third list joins the fusion (weight 1). It's the summaries ranked by their own RRF of `summary_fts` BM25 and summary vectors.
   - A summary hit is `SUMMARY`, with `Hit.summary` set to the summary text, `Hit.summaryLevel` to its level, and `Hit.chapter` set to its chapter (or, for the book summary, the chapter of its chosen paragraph).
   - **Summary hits are added on top of the k passages, never instead of them.** A search returns the same k passages it would without summaries, plus up to **2** summary hits that rank within the first k positions, in score order. So a result has at most k + 2 hits.
     - **Why:** when summary hits took passage slots, *Compose* hybrid recall@5 fell from 0.80 to 0.70 (paraphrases 0.56 → 0.33).
     - No single summary weight fixed it: weights that restored recall (≤ 0.7) pushed the chapter and book summaries out of the top 3, and capping at 1 summary hit lost the book summary.
     - Adding them instead keeps passage recall exactly as without summaries (passage scores don't depend on the summary list): 0.80 with summaries, measured.
   - **Front matter is down-weighted:** a front-matter (chapter 0) paragraph's fused score is multiplied by **0.5**. Copyright pages, "for sale at…" and dedications match generic questions ("what does this book cover") and buried the book summary at #5. With 0.5 it's #2, after the Prelude's chapter summary. Any factor from 0.3 to 0.7 gave the same top 3; 0.5 is the middle. The evaluation sets are unchanged by it (*Compose* 0.80, *Art of War* 0.75 and 0.65). Since Phase 14, paragraphs of boilerplate chapters get the same factor (§22).
5. **Closest phrase:** for each paragraph hit, the phrase with the best BM25 in `phrase_fts` limited to that paragraph's children. If no phrase matches lexically, which is common for vector-only hits, embed that paragraph's phrases on the fly and pick the one most similar to the query. For v1, phrase vectors are not stored.
   - For a `SUMMARY` hit, use the best paragraph inside the summary's span: the best BM25 paragraph whose offsets fall in `char_start..char_end`, else the span's first paragraph. Then take that paragraph's closest phrase as above.
   - Unit text comes from the cached book text by offsets. Only the books in the results are loaded, and an LRU cache holds at most 2 books.
6. Merge, remove duplicates by paragraph id with exact matches first, and return up to `k` hits.
7. The `--json` CLI output is `Hit` serialized as is. This is the contract an LLM tool or MCP wrapper will use.

The full chapter text is **not** returned. A caller that needs it gets it with `rag dump --chapter`.

### 8.4 Many books in one DB (built 2026-10-15)
Storage and indexing scale linearly: books are independent, identical paragraphs share vectors, and SQLite handles files of several GB. Search originally walked books one by one. That caused one bug and several costs that grew with the number of books. Fixed:

1. **Keyword hits are ranked across books.** Per-book top-n lists used to be *concatenated*. Rank fusion scores by position, so book 1's hits always outranked book 2's. Now one FTS query ranks every book in scope (`ftsSearch(…, bookIds)`; summaries the same); BM25 over one FTS table is comparable across books.
2. **One candidate pool.** The 1-bit first pass keeps the best 200 candidates over *all* books (Hamming distance ÷ dimension, since books may store different dimensions), then rescores them once. It used to keep 200 per book: 20,000 int8 reads per query at 100 books. Vectors that can't enter the full pool are skipped without allocating.
3. **Bounded 1-bit cache.** Cached bits are an LRU bounded in bytes (`Searcher(bitsCacheBytes)`, default 16 MB ≈ 190k paragraphs ≈ 115 books like *Compose*). Books beyond it are read from SQLite on each query.
4. **Book rows skip `book.text`.** `books()` and `book(id)` used to read every book's whole text, and ran once per search and once per hit: 116 ms at 100 books vs 11 ms without the text.
5. **Best phrase inside a hit:** the phrase FTS query is narrowed to the paragraph's phrase ids (`rowid BETWEEN`), instead of matching every phrase of every book and filtering afterwards (15 ms per hit at 100 books).
6. **Evaluation in a library:** `Evaluation.run(…, answerBookId)` and `rag eval --answer-book` count only hits from the book the answers are in. Otherwise page 17 of another book would "answer".

Results are unchanged for a single book: the Android goldens are identical and the evaluation sets keep their numbers.

**Measured** with `ScaleTest`. It uses synthetic books of 1,650 paragraphs each, built from the *Art of War* fixtures' sentences, so every query word is common in every book: a worst case for keyword search. Vectors come from FakeEmbedder, so the times cover the index, not a model. Desktop (M-series Mac):

| Books (paragraphs) | DB | Index | Keyword | Vector | Hybrid | 1-bit RAM |
|---|---|---|---|---|---|---|
| 1 (1.6k) | 3 MB | 0.3 s | 1.2 ms | 1.5 ms | 2.4 ms | 0.1 MB |
| 100 (165k) | 308 MB | 23 s | 38 ms | 16 ms | 37 ms | 13 MB |
| 1,000 (1.65M) | 3.1 GB | 5.4 min | 340 ms | 1.6 s (bits streamed); 120 ms with all bits in RAM (139 MB) | 1.8 s | 16 MB (bound) |

On the Galaxy S25, 100 books (`RagEngineBenchmark#libraryScale`): keyword 88–94 ms. Vector 38 ms with the 16 MB cache, against 414 ms with a 4 MB cache, which streams most books. Both phone tiers therefore use 16 MB; it's small next to either model.

**Distractors** (`DistractorEvalTest`, mxbai): each evaluation set in a 4-book library (*Compose*, *Kotlin for Android Developers*, *CtCI*, *Art of War*), where only its own book can answer. Recall is unchanged: *Compose* 0.55 / 0.80 / 0.80 (keyword / vector / hybrid) alone and in the library; *Art of War* 0.55 / 0.80 / 0.75 alone and 0.55 / 0.80 / 0.80 in the library.

**Not built, and when to build it:**
- **Routing** (search only the books whose vector or subjects are closest to the question): recall doesn't drop at 4 books, so it stays off. Revisit when a larger distractor set shows a loss.
- **Searching books in parallel:** it would keep the per-book work and only spread it across cores. It would also need several SQLite connections, and on phones costs battery. One global query and pool removed the work instead.
- **IVF in SQLite** (a cluster id per vector, centroids in RAM, read only the probed clusters) or a multi-threaded 1-bit scan: at 1,000 books the bounded cache streams 1.4M rows per query (1.6 s), and keeping all bits in RAM costs 139 MB. Build it when libraries of several hundred books become a goal, especially on phones.

### 8.5 Book subjects (built 2026-10-15)
What each book is about, so searches can be limited to a subject (`rag search --subject`, `RagEngine.search(subject = …)`), and as data for routing later.

- **Stored** in `book_subject(book_id, subject, weight, source)`. `weight` is main 1.0 / tangential 0.5 / broad 0.25; `source` is `metadata` or `llm`. `rag books` lists them.
- **From the file, at index time:**
  - EPUB `dc:subject`. Library of Congress headings keep the topic: "War -- Early works to 1800" becomes "War".
  - PDF `Keywords`, split on commas and semicolons. None of the three real PDFs here has any.
- **From a local model:** `rag subjects --book N` (llama3.2:3b) reads the chapter titles, plus the book summary when there is one, and answers three labelled lines: `Main: …`, `Tangential: …`, `Broad: …`.
  - **Prompt s3:**
    - s1 ("list the subjects of this book") returned chapter topics, e.g. "State" and "Effects" for *Compose*.
    - s2's `subject | weight` lines were mangled by the 3B model: weights first, numeric scores.
    - s3 has one labelled line per weight and a worked example about gardening, so the example isn't copied.
  - **s3's answers:**
    - *Compose internals*: Jetpack Compose (main); Kotlin, Android (tangential); UI Development (broad).
    - *Kotlin for Android Developers*: Android development, Kotlin programming (main); Java, APIs, Databases (tangential); Computer programming (broad).
    - *CtCI*: Coding interviews, Algorithm design (main); Programming languages, Data structures (tangential); Computer science (broad).
    - *Art of War*: Military strategy, War tactics, Ancient China (main); Chinese philosophy, Ancient history (tangential); Military science (broad).
  - Re-running replaces the model's subjects; the file's own stay.
- **Vectors:** each subject is embedded with each of the book's models (`subject_vector`) when embedding completes and after `rag subjects`. Each book also gets a **book vector**, the mean of its paragraph vectors per model (`book_vector`), for routing.
- **Filter:** a book matches when a subject contains every word of the filter, ignoring case ("compose" matches "Jetpack Compose"), or when the filter's embedding is close enough to one of its subjects. Thresholds are per model, calibrated on the four books' subjects:

  | Model | Unrelated pairs reach | Good matches start at | Threshold |
  |---|---|---|---|
  | `mxbai-embed-large` | 0.56 (gardening, cooking) | 0.67 (software → the programming books; military → Military science 0.74) | **0.65** |
  | `nomic-embed-text` (int8) | 0.79 | 0.84 (job interviews → Coding interviews; history → Ancient history 0.86) | **0.83** |
  | `embeddinggemma` | 0.69 (cooking → Computer programming) | 0.75 (mobile apps → Android development; military → Military science 0.88) | **0.72** |

  - nomic's margin is narrower: "user interfaces" → *Compose* (0.80) is missed. embeddinggemma's too: "software" →
    *Compose* (0.68) is missed (calibrated 2026-11-28, `.qwen-runs/checks/subject-calib.py`).
  - Models without a calibrated value match subjects by name only.
- The filter limits which books are searched. Keyword, vector, exact and summary search then run as usual inside them.

## 9. Code layout

Gradle modules since Phase 7 step 3 (§15.3). Package names didn't change when files moved into modules.

```
core/src/main/kotlin/rag/
  BookSource.kt, BookReader.kt, StructuredBook.kt   format detection, BookSource discovery (§16.6)
  extract/   Normalizer (§5.2), BoilerplateRemover (§5.1), Footnotes, CodeListings, ExtractedBook
  structure/ ChapterPlan, OutlineChapters, TocParser, TocLocator, Chapters (§5.3), Segmenter (§5.4–5.5)
  embed/     Embedder, EmbeddingModel, Vectors, Quantizer (§5.6, §8.1)
  index/     UnitKeys (§6), Indexer
  store/     SqliteStore (§7) over SqlConnection / SqlDriver (§15.2)
  search/    Searcher, Fusion, Evaluation (§8, §11)
  summarize/ Summarizer, Prompts, SummaryText, SummaryTree, SummaryIndexer (§5.7)
pdf-pdfbox/   PdfBookSource, PdfExtractor, ChapterDetector, TocLineReader
epub/         EpubBookSource, EpubPackage, EpubText (§16)
store-jdbc/   JdbcSqlDriver; store-bundled/  BundledSqlDriver
embed-ollama/ OllamaEmbedder, OllamaSummarizer; embed-onnx/  OnnxEmbedder, WordPieceTokenizer
cli/          Main.kt (the `rag` command)
query-rewrite/ QueryRewriter, LlmRewriter (experimental, §21.3; unpublished)
integration-tests/  cross-module tests, fixture books and evaluation sets
```
Keep pure logic (normalization, segmentation, TOC parsing, key generation, RRF) free of PDFBox, SQL and HTTP, so it can be unit-tested on plain strings. The core module enforces it: it has no such dependencies.

## 10. Phases (each one ends with passing tests)

1. **Extract + normalize + embedding backend:** header/footer removal and hyphen rejoining, plus the `Embedder` interface, `OllamaEmbedder` and `FakeEmbedder`. The embedding client is built here so it's ready for later phases and its contract is pinned down early. A smoke test calls the real Ollama.
2. Chapter detection: outline, then TOC with offset, then fallback.
3. Paragraph + phrase segmentation, with the size cap.
4. Unit keys + offsets-only SQLite store with contentless FTS; idempotent `index`, `--reindex`; paragraph embedding with Matryoshka truncation + int8/binary quantization (§5.6); resumable `rag embed`; CLI `index`, `embed`, `books`, `dump`.
5. Search: exact path, FTS5 BM25, binary-then-int8 vector search, RRF fusion; `--mode`, `--json` output.
6. *(Optional)* RAPTOR-style summaries (§5.7). **Built** (2026-10-14):
   1. `Summarizer` interface, `OllamaSummarizer`, `FakeSummarizer`; prompts `v1`; output cleaning.
   2. Section packing and the summary tree (sections → groups → chapter → book), resumable, with schema version 3.
   3. Summary embedding + `summary_fts`; `rag summarize`, `rag dump --summaries`.
   4. `SUMMARY` hits in search, `--no-summaries`.
   5. Real-book run: measure time and size, and record them in §13.
7. *(Planned)* Portability: desktop and Android from one code base (§15).
8. EPUB input (§16). **Done** (2026-10-14), built before Phases 6 and 7. Its first step, the `BookSource` interface, is Phase 7's first step too.

## 11. Acceptance criteria

**Unit tests (plain strings, no Ollama):**
- `"Dr. Smith paid $3.14 for it. Was it worth it? Yes!"` → 3 phrases.
- `"exam-\nple"` → `"example"`. `"well-\nKnown"` is left unchanged.
- TOC lines `"Introduction ........ 1"`, `"Chapter 2 · The Road   17"`, `"Preface ... ix"` → 2 chapters (the `ix` entry is skipped).
- Key generation: the same phrase twice in chapter 1 and once in chapter 2 → `-0p-1c`, `-1p-1c`, `-0p-2c`. The master record lists all 3.
- For every unit: `bookText.substring(start, end + 1) == unit.text`. This is the invariant that ties offsets to the stored text.
- RRF: fusing the known lists `[a,b,c]` and `[c,a,d]` gives `a, c, b, d`.
- Quantization: truncating a vector gives unit length (± 1e-5). The int8 round-trip error per dimension is at most `scale / 2`. The binary vector's bits match the signs. Hamming distance of a vector to itself is 0, and to its negation is `dim`.
- BLOB round-trip: int8 and binary vectors → BLOB → back are identical.

**Generated-PDF tests** (built with PDFBox in the test, using `FakeEmbedder`):
- A 12-page PDF: cover, 2 TOC pages that start chapters at printed page 1, chapters at PDF pages 5, 8 and 11, plus a running header and page-number footer.
  - With an outline → chapter strategy `outline`, 3 chapters plus front matter.
  - Without an outline, with `--toc-pages 2-3` → strategy `toc`, `page_offset = 4`, correct chapter start pages.
  - No unit text contains the running header or the footer numbers.
- Indexing twice without `--reindex` → the second run inserts nothing.
- An embedder that fails after the first batch → the structure is committed and `embed_status = 'partial'`. Running `rag embed` afterwards → `complete`, and only the missing paragraphs are embedded (count the embedder's calls).
- A search with a different model than the book's `embed_model` → exit code 5.
- **Text stored once:** no table except `book` and `summary` has a text column. Every unit's text equals `book.text.substring(char_start, char_end + 1)`. FTS `MATCH` finds paragraphs and phrases although the FTS tables hold no content.
- `--reindex` leaves no orphaned FTS rows (count rows before and after).
- Identical paragraphs are embedded once (count the embedder's inputs).

**Integration tests** (JUnit tag `ollama`, skipped unless the env var `RAG_OLLAMA=1` is set and both `mxbai-embed-large` and `nomic-embed-text` are pulled):
- The models return 1,024 and 768 dimensions, and the default `OllamaEmbedder` is `mxbai-embed-large`.
- For both models, `embedQuery("bicycle speed")` is closer to `embedDocuments(["The bike went really fast."])` than to `["The soup was cold."]`.

**Real-book tests** (JUnit tag `book`, run only when `RAG_BOOK_PDF` points to a local copy of *Jetpack Compose internals*, Leanpub 2022-11-20). The book is copyrighted, so it's never copied into the repo.
- Outline → chapters: Front matter, Prelude, and 7 numbered chapters, starting at PDF pages 2, 9, 11, 25, 58, 88, 147, 173, 185. TOC pages 5–8.
- TOC pages 5–8 without the outline → the same start pages, with `page_offset = 8` and no warnings.
- No running headers (`<title> <page>`) and no TOC dot leaders left in the text. Every chapter starts at its heading, including chapter 7's, which wraps over two lines.
- Every paragraph and phrase is trimmed, nested in its parent, and under the cap. More than 100 code paragraphs, with no numbered code lines left.
- With `ollama` too (`RealBookSearchTest`):
  - A sentence copied from the book → `EXACT_PHRASE` on its page (p. 13).
  - 5 questions each have their expected chapter in the top 3.
  - **Compact vs. full vectors:** the average top-10 overlap between compact search and exact float search at the model's full size, over 10 paraphrase questions. With the default `mxbai-embed-large`, 512 dims vs. 1,024: **0.89** (test floor 0.85). Measured with `nomic-embed-text` against its 768 dims (2026-10-14):

    | Setting | Overlap |
    |---|---|
    | float 256 | 0.77 |
    | int8 256, full scan | ≈ float 256 |
    | binary → int8 256 | 0.74 |
    | float 512 | 0.85 |
    | binary → int8 512 (**default**) | 0.83 (0.84 after footnote cleanup) |

    The loss comes almost entirely from Matryoshka truncation (client-side, after Ollama's normalization); int8 adds none and the binary pass about 0.03. **Decision:** 512 dimensions, which costs about 0.5 MB more disk and 53 KB more RAM per book than 256. The original 0.9 target is nearly met with mxbai (0.89). Overlap with float search is a proxy: the evaluation set below measures recall against known answers.
- The DB file for the book is at most **3 MB** (§13).
- No footnote lines or footnote markers are left (35 URL footnotes; e.g. no `Birch1`).

**Phase 6, summaries** (`FakeSummarizer`, which returns the first sentence of each input, so tests are deterministic and need no model):
- **Packing:** sections are at most 1,500 tokens and never cross chapters, a code paragraph contributes at most 15 lines, and a one-section chapter has no separate section summary.
- **Reduction:** 30 section summaries of 150 words each → one group level of 3 groups → one chapter summary.
- **Output cleaning:** a preamble ("Here is a summary:") is stripped, a 300-word output is cut at a sentence end at or under the cap, and an empty output is retried and then fails with exit code 5.
- **Spans:** every summary's span lies inside its chapter, a chapter summary's span covers the whole chapter, and the book summary covers chapters 1…n.
- **Resume:** a summarizer that fails after 5 calls leaves `summary_status = 'partial'`; running `summarize` again makes only the missing summaries (count calls) and ends `complete`.
- **Invalidation:** `--redo` or a different model replaces all summaries, `--reindex` removes them, and no `summary_fts` rows are orphaned.
- **Search:** with summaries, a query naming a chapter's topic returns a `SUMMARY` hit with the summary text, its chapter and a paragraph inside the span. At most 2 `SUMMARY` hits are returned. `--no-summaries` returns none. Exact hits still come first.

**Phase 6 on the real book** (`RealBookSummaryTest`, tags `book` + `ollama`, plus `RAG_SUMMARY_MODEL`, e.g. `llama3.2:3b`; takes ~4 minutes). Results 2026-10-14:
- 8 chapter summaries (front matter has none) and 1 book summary, each within its word cap. ✅
- **Grounding:** at least 95% of the CamelCase identifiers in all summaries (e.g. `SlotTable`, `LaunchedEffect`) appear in the book text, a cheap check for invented API names. ✅ **111 of 112.**
- "what is the state snapshot system chapter about" → a `SUMMARY` hit for "5. State snapshot system" in the top 3. ✅ (#3, after two paragraphs of that chapter)
- "what does this book cover" → the book summary in the top 3. ✅ **#2**, after the Prelude's chapter summary. (It was #5 before front-matter down-weighting and additive summary hits, §8.3.)
- **Summaries don't cost passage recall:** *Compose* hybrid recall@5 with summaries is ≥ 0.80. ✅ 0.80. (It was 0.70 while summary hits took passage slots.)
- Quality, read by hand: chapter and section summaries are accurate and specific. One soft spot: chapter 3's summary says the runtime "is implemented by `AndroidComposeView`", a slight conflation of the book's integration-layer description.
- Hits carry `summaryLevel` (`section`, `group`, `chapter`, `book`), because a book summary's `chapter` is only the chapter of its chosen paragraph.

**More local books** (`MoreBooksTest`, tag `book`; each runs only when its environment variable points to the user's copy, and the books never enter the repo):
- `RAG_KOTLIN_PDF`, *Kotlin for Android Developers* (Leanpub): 35 chapters from the outline, with numbered sections staying inside them. No running footers (`5 Writing your first class 26`; 175 before the fixes).
- `RAG_CTCI_PDF`, *Cracking the Coding Interview*, 6th ed. (708 pages, OCR text layer, no metadata title):
  - 51 chapters from parts (`IX. Interview Questions › 1. Arrays and Strings`…); empty part pages don't stay chapters; the title comes from the file name.
  - At most 10 OCR-mangled footers left (385 before) and at most 5 running headers (470 before).
  - No soft hyphens, and no TOC pages in the text.

**Evaluation set** (`src/test/resources/eval/compose-internals.jsonl`, run by `rag eval` and by `RealBookSearchTest` with tags `book` + `ollama`). This replaces the planned public-domain fixture book: the real book gives realistic questions, and the set holds only questions and page numbers, no book text.
- 20 questions across all 7 chapters, each with its expected PDF page(s) and chapter. One JSON object per line: `{id, query, expectedPages, expectedChapter, kind}`. Phase 8 adds an optional, format-independent `expectedAnchor` (§16.7).
- `kind` is `keyword` (11) or `paraphrase` (9). A paraphrase shares **no content words** with its answer pages after simple stemming. This is checked mechanically against the pages' text, not judged by eye ("word processors" for the book's "text editors", "screen narrator" for "TalkBack").
- A question counts as found when one of the top k hits has a paragraph whose pages include an expected page.

Results on 2026-10-14 (512 dims, 200 rescoring candidates, lexical weight 0.5):

| Model | Mode | Recall@5 | MRR | Keyword | Paraphrase | Recall@10 |
|---|---|---|---|---|---|---|
| — | lexical | 0.55 | 0.52 | 1.00 | 0.00 | 0.55 |
| nomic-embed-text | vector | 0.70 | 0.67 | 0.91 | 0.44 | 0.75 |
| nomic-embed-text | hybrid | 0.75 | 0.57 | 1.00 | 0.44 | 0.75 |
| **mxbai-embed-large** | vector | 0.80 | 0.70 | 1.00 | 0.56 | 0.80 |
| **mxbai-embed-large** | **hybrid** | **0.80** | 0.65 | 1.00 | 0.56 | — |

- Full float vectors gave the same recall as compact ones for both models: compression costs nothing measurable here. mxbai at 1,024 dims scored the same as at 512.
- The 4 paraphrases no setting finds (q09, q10, q14, q16) are the hardest vocabulary gaps. Better embeddings or query expansion are the next levers.
- **Test floors** (default model): hybrid recall@5 ≥ **0.80**, keyword recall 1.00, hybrid ≥ lexical, and hybrid beats lexical on paraphrases. The original target of 0.85 isn't met; 0.80 is one question short of it.
- With 20 questions, one question is 0.05. Differences of one question are noise-level; the set should grow before finer tuning.

## 12. Worked example

PDF page 5 (printed page 1), after header and footer removal:
```
Chapter 1 · The Ride

The bike went really fast. Dr. Lee
watched from the hill.

It was over in a minute.
```
- Chapter 1 starts at the "Chapter 1 · The Ride" line, with title "Chapter 1 · The Ride".
- Paragraph `g0`: "Chapter 1 · The Ride" (a heading line is kept as its own paragraph).
- Paragraph `g1`: "The bike went really fast. Dr. Lee\nwatched from the hill." The stored text keeps the wrapped `\n`; it's flattened to a space only for sentence splitting and the embedding input.
  - Phrase `p0`: "The bike went really fast." → key `<h1>-0p-1c`
  - Phrase `p1`: "Dr. Lee watched from the hill." → key `<h2>-0p-1c`
  - Embedding input (default model, no document prefix): `"Chapter 1 · The Ride\nThe bike went really fast. Dr. Lee watched from the hill."`
- Paragraph `g2`: "It was over in a minute." → phrase key `<h3>-0p-1c`, paragraph key `<h4>-0g-1c` (`g2`'s hash is `h4`).
- `search("how fast was the bike")` → a `HYBRID` hit, found by both BM25 and the vector path: phrase `p0`, paragraph `g1`, chapter `{1, "Chapter 1 · The Ride", 5–7}`.
- `search("the bicycle's speed")` → there's no word overlap, so BM25 misses. The vector path finds `g1`, so the hit is `VECTOR`. The closest phrase is `p0`, found by embedding the phrases on the fly (§8.3 step 5).

## 13. Memory budget

Measured on *Jetpack Compose internals*: 205 pages, 374 KB of text, 1,649 paragraphs, 4,861 phrases (after footnote cleanup).

| Part | Where it lives | Size |
|---|---|---|
| Book text (only copy) | disk; in RAM only while serving results from that book | ~374 KB |
| Units (offsets, 64-bit hashes, no stored keys) + indexes | disk | ~560 KB |
| FTS5 inverted indexes (contentless) | disk | ~450 KB |
| Vectors, int8 + bits, 512 dims | disk; int8 read for ~100 candidates per query | ~1.1 MB |
| Vectors, binary, 512 dims | **RAM** during search | 1,649 × 64 B ≈ **106 KB** |
| **Whole DB file** | disk | **~2.8 MB** (measured) |
| Summaries, Phase 6: text + vectors + FTS | disk | ~156 KB (measured) |
| Summaries, Phase 6: binary vectors | **RAM** during search | ~4 KB (measured) |
| Summary model (`llama3.2:3b`) | RAM, only during `rag summarize` | 2.5 GB (measured) |
| Subjects + their vectors + book vector, per model | disk | < 10 KB per book |
| **Many books:** 1-bit vectors of all books searched | **RAM**, LRU-bounded (§8.4) | 16 MB at most (≈ 115 books); beyond it, read from disk per query |

For comparison, float32 vectors at 768 dimensions are about 5.1 MB, and a copy of the text per unit would double the text storage. Storing unit keys as text, with a unique index, cost about 470 KB more than deriving them (2.94 MB → 2.35 MB at 256 dims). At 256 dimensions the vectors take ~0.6 MB and 53 KB of RAM. The embedding model is the largest memory cost by far: `mxbai-embed-large` takes ~687 MB in Ollama (`nomic-embed-text` ~370 MB), and it's needed only while indexing and to embed each query. Embedding the whole book takes 32 s with mxbai and 16 s with nomic.

## 14. Open questions (defaults apply unless changed)
- Locale: default `en`, set with `--locale`. Since Phase 7 step 5, sentence splitting uses fixed, language-neutral rules (§5.5), so the locale no longer changes it.
- Phone embedding model: since Phase 12 the user chooses the phone's model at first run from the catalog (§20); the RAM-based default of §15.9 is the recommendation, not a fixed choice.
- Heading lines are kept as separate one-line paragraphs, not merged into the next paragraph. Default: keep. They are still embedded, and the chapter-title prefix duplicates them, which is harmless.
- Embedding model: the desktop default is `embeddinggemma` since Phase 11 (§19.4); `bge-m3` and `snowflake-arctic-embed2` were evaluated there.
- Grow the evaluation set: done in Phase 13, 230 questions with tuning and held-out halves (§21.2); grow again before tuning anything finer.
- Query expansion: measured in Phase 13 and not adopted (about 2 s per question for 1–2 questions in 230); kept in the experimental `query-rewrite` module (§21.3).
- **Fusion beyond RRF:** agreement and rare-term gates were tried and rejected (§8.3); cross-encoder re-rankers were measured in Phase 13 and fell short of the targets within the latency budget (§21.1, §21.4). Learned weights still need a much larger evaluation set.
- **OCR text layers** (e.g. CtCI) carry recognition errors: `ot` for `of`, `II` for `//`, `�`. Possible later steps: report an OCR-quality score at index time, and treat lines that are only dot leaders plus `pg N` (CtCI's printed cross-references) as noise.
- **Code without line numbers** (Kotlin for Android Developers, CtCI) stays prose paragraphs. Detecting it would need layout cues such as a monospaced font, through PDFBox's text positions. EPUB marks code explicitly (§16.3).
- Store phrase vectors (instead of computing them at query time) if the cost of finding the closest phrase shows up in profiling. Deferred.
- Nested sections (1.1) as their own level: deferred to v2.
- Smaller embedding models for low-RAM machines: `all-minilm` (384 dims, ~45 MB), or static embeddings (model2vec), which need no transformer at query time. Deferred until the evaluation in §11 exists to compare them.
- Matryoshka dimension: default 512 (decided). Revisit 256 if the §11 evaluation shows recall equal to 512's.

## 15. Portability: desktop and Android (Phase 7, done)

**Goal.** One code base serves the desktop CLI and an Android library, with the same database format, so an index can be built on either side and searched on either side.

**Non-goals for Phase 7:** iOS; an Android UI (the deliverable is a library plus a small sample); generating summaries on the device (summaries built on desktop are stored in the DB and used as they are).

### 15.1 What is already portable
Normalization, boilerplate/footnote/code-listing cleanup, TOC parsing and location, chapter boundaries, segmentation, unit keys, quantization, fusion and evaluation are pure Kotlin using only JDK APIs that Android also has (`java.text`, `java.security.MessageDigest`, `java.nio`). They moved into `core` unchanged, with two exceptions found on the device (step 5):
- `InputStream.readNBytes` / `readAllBytes` are API 33 on Android; Kotlin's `readBytes()` replaces them.
- Sentence splitting no longer uses `BreakIterator`, whose JDK and ICU versions disagree (§5.5).

### 15.2 What becomes pluggable

| Concern | Interface (in `core`) | Desktop | Android |
|---|---|---|---|
| Book access: PDF page text with paragraph breaks, outline items with target pages, TOC lines with x position (and EPUB, §16) | `BookSource` | PDFBox (`org.apache.pdfbox`) | PdfBox-Android (`com.tom_roush.pdfbox`), the same API in another package. PDFBox itself depends on `java.awt`, which Android lacks. |
| Storage | `Store` (today's `SqliteStore` API) | `androidx.sqlite` with the **bundled** driver | the same code and driver |
| Embeddings | `Embedder` (exists) | `OllamaEmbedder` (exists), `OnnxEmbedder` | `OnnxEmbedder`; `OllamaEmbedder` can also reach an Ollama server on the local network |
| Summaries | `Summarizer` (§8.1) | `OllamaSummarizer` | not in Phase 7 |

- **Storage: one store, two thin drivers** (decided 2026-10-14, step 2 built). `SqliteStore` holds all the SQL and logic over a small `SqlConnection` interface (query, execute, insert, batch, transactions, rows read by name or position):
  - **Desktop: `sqlite-jdbc`** (default).
  - **Android: `androidx.sqlite` with `BundledSQLiteDriver`.** It ships its own SQLite (3.50.1 in 2.7.1), so FTS5 and `contentless_delete` are available even where Android's built-in SQLite lacks them.
  - **Why not androidx everywhere, as first planned:** its desktop build only ships native libraries for four platforms:

    | Platform | androidx bundled 2.7.1 | sqlite-jdbc |
    |---|---|---|
    | macOS arm64 | ✅ | ✅ |
    | macOS x86_64 (Intel Macs, or Intel JDKs under Rosetta) | ❌ | ✅ |
    | Linux x64 / arm64 | ✅ | ✅ |
    | Windows x64 | ✅ | ✅ |
    | Windows arm64 | ❌ | ✅ |
    | Android | ✅ | ❌ |

  - The system property `rag.sql.driver=bundled` selects androidx on desktop. Gradle's `testBundledSqlite` task (part of `check`) runs the **whole test suite** on it.
  - `DriverParityTest`: a file written by either driver reads identically with the other: books, units, summaries, page labels and search results.
  - The store assigns unit ids itself and inserts in batches, instead of per-row generated keys, so writes behave the same on both drivers.
- **Build JDK:** Gradle uses a **JDK 21 toolchain**, an installed one or one the Foojay resolver downloads once into Gradle's cache. The output still runs on any Java 21+. A native JDK matters for native libraries: on Apple silicon, an Intel JDK under Rosetta can't load androidx's arm64 SQLite.
- **On-device embeddings with ONNX Runtime** (`onnxruntime` on the JVM, `onnxruntime-android`):
  - The model ships as an ONNX file, int8-quantized for phones.
  - Tokenization is BERT WordPiece, implemented in pure Kotlin from the model's `vocab.txt`, with no native tokenizer library.
  - Pooling is per model config: CLS for `mxbai-embed-large`, mean for `nomic-embed-text`. Prefixes, truncation and quantization stay as in §5.6.
  - The ONNX session loads the model memory-mapped, and inference runs in batches off the main thread.

### 15.3 Module layout (built, step 3)

| Module | Contents | Dependencies | Android |
|---|---|---|---|
| `core` | pipeline, keys, quantizer, store logic over `SqlConnection`, search, fusion, evaluation, summary tree; test fixtures `FakeEmbedder`, `FakeSummarizer` | kotlinx-serialization | as is |
| `pdf-pdfbox` | `PdfBookSource`, `PdfExtractor`, `ChapterDetector`, `TocLineReader`; test fixtures `TestPdfs`, `SampleBook` | PDFBox | needs `pdf-pdfbox-android` (PdfBox-Android) |
| `epub` | `EpubBookSource`, `EpubPackage`, `EpubText`; test fixture `TestEpubs` | jsoup | as is |
| `store-jdbc` | `JdbcSqlDriver` | sqlite-jdbc | no (desktop) |
| `store-bundled` | `BundledSqlDriver` | androidx sqlite-bundled | yes |
| `embed-ollama` | `OllamaEmbedder`, `OllamaSummarizer` | `java.net.http` | no: Android has no `java.net.http` (would need another HTTP client) |
| `embed-onnx` | `OnnxEmbedder`, `WordPieceTokenizer` | ONNX Runtime, **compile-only** | yes, with `onnxruntime-android` |
| `cli` | the `rag` command | all desktop modules, clikt | no |
| `integration-tests` | tests combining modules, fixture EPUBs, evaluation sets; `testBundledSqlite` | everything | no |
| `pdf-pdfbox-android` | no hand-written code: a Gradle task generates its sources from `pdf-pdfbox`, moving `org.apache.pdfbox` to `com.tom_roush.pdfbox` and `Loader.loadPDF` to `PDDocument.load` (the 2.0 API), so the two readers can't drift apart | PdfBox-Android 2.0.27.0 | Android library |
| `android` | `RagEngine`; instrumented tests | everything above that runs on Android, `onnxruntime-android`, coroutines | Android library (minSdk 26) |

- **Plugins via `ServiceLoader`:** format and driver modules register their `BookSource` / `SqlDriver` in `META-INF/services`. `BookReader()` and `SqlDriver.default()` use whatever is on the classpath, so the core never depends on PDFBox, jsoup or a SQLite driver. On Android, `RagEngine` passes its sources and driver explicitly instead, so it doesn't depend on R8 keeping the service entries. The APK still has to merge the service files (`packaging.resources.merges += "META-INF/services/**"`), since two modules register a `BookSource`.
- **Extractor ids:** each `BookSource` reports its own (`pdfbox-3.0.8/norm-v1`, `jsoup-1.23.2/norm-v1`). Before the split, EPUBs were recorded with PDFBox's version.

`RagEngine` (Android) exposes `suspend` functions (`index`, `embed`, `search`, `books`, `deleteBook`). It runs blocking work on `Dispatchers.IO`, one call at a time (one SQLite connection). It reports progress per embedding batch, and checks for cancellation between batches through `Indexer`'s `onBatch` hook. Reading and splitting a book isn't interruptible once started. That fits `WorkManager` for indexing in the background. `PDFBoxResourceLoader.init` runs in its constructor.

### 15.4 Model identity across runtimes
Vectors are comparable only if they come from the same model weights and the same pooling. Ollama (GGUF) and ONNX builds of one model can differ slightly in numbers.
- The stored `embed_model` names the model and its variant, e.g. `mxbai-embed-large` or `mxbai-embed-large@onnx-int8`.
- Two variants count as the **same model**, so an index built with one can be searched with the other, only if a parity test shows average cosine ≥ **0.99** between their vectors for the same texts, and the evaluation set (§11) gives the same recall within one question.
- Otherwise they're different models, and the existing model check (exit code 5 on the desktop, an exception on Android) prevents mixing them.
- **Measured for `mxbai-embed-large`** (2026-10-14, `OnnxParityTest`; ONNX Runtime 1.30.0, files from `mixedbread-ai/mxbai-embed-large-v1`, Apache-2.0; 50 *Art of War* paragraphs and 20 questions):

  | Variant | File | Documents (avg / min cosine vs Ollama) | Queries |
  |---|---|---|---|
  | ONNX fp32 | `onnx/model.onnx`, 1,337 MB | 1.0000 / 1.0000 | 1.0000 |
  | ONNX int8 | `onnx/model_quantized.onnx`, 337 MB | 0.9972 / 0.9961 | 0.9966 (min 0.9934) |

  - **Cross-runtime search:** recall@5 on *Art of War* is identical in every combination, vector 0.80 and hybrid 0.75. That covers an Ollama-built index searched with fp32 or int8 ONNX queries, and an int8-built index searched with Ollama queries.
  - **Decision:** both ONNX variants count as the same model, so they store `mxbai-embed-large` and an index can move between desktop and phone in either direction.

### 15.5 Ways to run on a phone (from lightest to heaviest)
1. **Keyword only:** copy a desktop-built `.db`; no model on the device. In §11 this finds all keyword questions (lexical recall@5 0.55 overall, 1.00 on keyword questions).
2. **Query embedding only:** copy a desktop-built `.db` and ship the same model (as an ONNX file that passed parity), used only to embed each query. Full hybrid search.
3. **Full on-device indexing:** PDF → index → embeddings on the phone. This is the heaviest option: minutes per book, in the background.

### 15.6 Choosing the model for phones
- Candidates: `mxbai-embed-large` (335M parameters, the desktop default), `nomic-embed-text` (137M), `embeddinggemma` (~300M, designed for on-device use, Matryoshka-trained).
- Each is measured on the evaluation set (§11) and on a reference mid-range phone. Targets: embedding a query in **< 300 ms**, indexing a 200-page book in **< 10 min** in the background, and peak app memory under **400 MB** during indexing.
- The phone default may differ from the desktop default. An index used on both must use one model (§15.4).

**Measured** (2026-10-15, step 6; `RagEngineBenchmark`, opt-in instrumented test):
- **Device:** Galaxy S25 (SM8750, 8 cores, Android 16, 11 GB RAM). This is a flagship, not the mid-range reference phone, so treat the times as best case.
- **Model and book:** `mxbai-embed-large` int8 ONNX (337 MB). *Jetpack Compose internals* PDF: 1,649 paragraphs, 1,598 distinct texts embedded.
- **Process baseline:** the memory figures are process RSS (`VmRSS` / `VmHWM`), with a 122 MB baseline for the empty test process.

| Measure | Result | Target |
|---|---|---|
| Read and split the book (PdfBox-Android, no model loaded) | 6.6 s, peak RSS 470 MB (326 MB after the segmentation fix, §15.9 step 4) | |
| Load the model | 0.9 s, +370 MB RSS | |
| Embed one query | median 25 ms, p90 31 ms | < 300 ms ✅ |
| Embed the book (ONNX batch 1) | 125 s, peak RSS 600 MB | |
| Whole book, read + embed | ≈ 2.3 min | < 10 min ✅ |
| Peak memory, model loaded | 580–600 MB (585 MB after §15.9 step 4) | < 400 MB ❌: phones under 6 GB use the small tier instead (§15.9) |
| Search, lexical / hybrid | median 7 ms / 60 ms; the first hybrid query takes ~730 ms while the binary vectors load | |
| recall@5 on the device index: lexical / vector / hybrid | 0.55 / 0.80 / 0.80 | same as desktop (Ollama: hybrid 0.80) ✅ |
| DB size | 2.5 MB | |

- **ONNX batch size matters for the int8 model.** At batch 8, recall dropped to 0.75 and indexing took 248 s. Batch 1 gives 0.80 in 125 s. Activations are quantized per batch and texts are padded to the longest one in the batch, so batching both shifts the vectors and wastes work. `OnnxEmbedder` now defaults to batch 1. The desktop parity results are unchanged at batch 1 (int8 average cosine 0.9973).
- **ONNX Runtime's CPU arena** barely matters at batch 1 (peak 603 vs 581 MB, 125 vs 132 s). It stays on, the default.
- **Two separate memory peaks:**
  - **Parsing the PDF** costs about 350 MB above the baseline, with no model loaded.
  - **The model** adds about 370 MB once loaded, plus about 30 MB of activations at batch 1.
  - Loading the model only after the book is read keeps the two peaks apart (≈ 600 MB instead of ≈ 880 MB with the model loaded during parsing). `RagEngine` callers get this by indexing without an embedder, then calling `embed`.
- **Memory target missed:** int8 `mxbai-embed-large` alone takes almost the whole 400 MB budget. Ways to meet it, none tried yet:
  - A smaller model (`nomic-embed-text` int8 ≈ 140 MB, or `embeddinggemma`). It would need its own parity test and eval run, and an index shared with the desktop would have to use it too.
  - Memory-mapping the model (ONNX Runtime's ORT format with `session.use_ort_model_bytes_directly`), so its pages are file-backed and can be reclaimed.
  - Keyword-only or query-only use on the phone (§15.5 options 1–2). There the model is loaded only to embed queries, and indexing happens on the desktop.

### 15.7 Steps (each ends with passing tests; the desktop CLI keeps working throughout)
1. ✅ Introduce `BookSource` with the PDFBox adapter (shared with Phase 8, step 1). No behavior change: all current tests pass.
2. ✅ The two-driver store (above). Real index files from before the change give identical evaluation output on both drivers (*Compose* with summaries 0.80, *Art of War* 0.75 / 0.65).
3. ✅ Split the Gradle modules as in §15.3. All 207 tests pass, on both SQL drivers, with every opt-in test enabled.
4. ✅ Add `OnnxEmbedder` + WordPiece tokenizer on the JVM, plus the parity test against Ollama for the default model. Done **before** step 3, because parity decides index compatibility between desktop and phone, while the module split is mechanical.
5. ✅ Add the Android library: PdfBox-Android adapter, `RagEngine`, instrumented tests. They ran on a connected phone (Galaxy S25, Android 16 / API 36, arm64) rather than an emulator: `./gradlew :android:connectedDebugAndroidTest`. `:integration-tests:androidGoldens` builds the inputs and expected outputs on the desktop (the fixture books, a JDBC-built `desktop.db`, unit lines and lexical results), and the test APK packages them as assets.
6. ✅ (measured; the model choice became step 7) Measure the reference-phone numbers from §15.6 and record them. On the S25, `mxbai-embed-large` int8 meets the time and recall targets but not the memory one. Phones with less RAM get a smaller model: see step 7.
7. ✅ Device tiers: mxbai with ≥ 6 GB RAM, nomic int8 below that (§15.9).

### 15.8 Acceptance criteria (Phase 7)
- After steps 1–3: every Phase 1–5 test passes unchanged on desktop (tests may move to the new modules).
- **Bundled SQLite:** `sqlite_version()` ≥ 3.43, and a contentless FTS5 table with `contentless_delete=1` can be created, matched and deleted from, on the JVM (✅ 3.50.1, the whole suite passes) and on Android (✅ on the device, with `ENABLE_FTS5` in `compile_options`).
- **Driver parity:** ✅ files written by either driver read identically with the other; existing files answer the evaluation sets identically.
- **WordPiece tokenizer:** ✅ BERT's own reference example (`unaffable` → `una ##ffa ##ble`) plus algorithm tests on a tiny vocabulary: lowercasing, accent stripping, punctuation, CJK, `[UNK]`, truncation to 512. The planned 100-sentence reference fixture wasn't built: no reference tokenizer is installed here, and the cosine parity below (1.0000 for fp32) can't happen with wrong token ids. It covers the same risk.
- **Parity:** ✅ `OnnxEmbedder` vs `OllamaEmbedder` for the default model: average cosine 1.0000 (fp32) and 0.997 (int8) on 50 real paragraphs (the committed *Art of War* fixture rather than the generated sample book, whose text is too repetitive). Evaluation-set recall identical (§15.4).
- **Same file on both platforms:** ✅ (lexical) a DB built by the desktop CLI and copied into an Android instrumented test opens without migration and returns the same lexical results (book and paragraph key of the top 5, six queries over three books). With the parity-checked model, it also returns the same hybrid results within one question.
- **Indexing on Android:** ✅ the generated sample book (§11) and both *Art of War* EPUBs index on the device with the same book text, chapters, strategy, and every unit line (key, kind, offsets, pages, title) as on the desktop. The lexical results also match. Hybrid search on the device waits for step 6, which needs the ONNX model on the phone.
- **Cancellation:** ✅ cancelling indexing between batches leaves `embed_status = 'partial'`, and a later `embed` resumes it, embedding only the rest.


### 15.10 Integration into apps (built 2026-10-15)
Guide: `docs/ANDROID.md`. Verified with `samples/android-app`, a standalone build that uses the library only through Maven coordinates, as a minified release on the S25. That build found four problems, all fixed in the library:

- **Kotlin version:** AGP 9's built-in Kotlin is 2.2 and couldn't read 2.4 metadata. The libraries now target Kotlin 2.2 (`languageVersion`/`apiVersion` 2.2, stdlib 2.2.21) while building with 2.4.
- **R8 crash:** ONNX Runtime's JNI looks up its classes by name, and its AAR only keeps the telemetry ones, so the minified app crashed on the first embedding. `android/consumer-rules.pro` keeps `ai.onnxruntime.**`.
- **R8 missing class:** PdfBox-Android references an optional JPEG 2000 decoder. `pdf-pdfbox-android/consumer-rules.pro` adds `-dontwarn`.
- **Two connections to one DB** (an app's worker and UI) failed with `SQLITE_BUSY`. `busy_timeout` is now 10 s.

Also added:
- **Publishing:** every library module publishes as `rag:<module>:0.1.0`, test fixtures excluded, `onnxruntime-android` as an `api` dependency.
- **`OnnxEmbedder` loads its model on first use**, so indexing reads a book before the model takes memory.
- **`RagEngine.index(…, embed = false)`** stores structure only; **`RagEngine.subjects(bookId)`** lists a book's subjects.

The release APK is 41 MB with arm64 only. The cold first search takes ~600 ms, including loading the model.

### 15.9 Device tiers: the model by RAM (step 7, decided 2026-10-15)
Phones with 6 GB of RAM or more keep `mxbai-embed-large`. Smaller phones use a smaller model.

| Tier | Detection | Model | Files |
|---|---|---|---|
| **Large** | `ActivityManager.MemoryInfo.totalMem` ≥ 5.0 GiB and not `isLowRamDevice()` | `mxbai-embed-large` int8 | 337 MB |
| **Small** | everything else | `nomic-embed-text` v1.5 int8 | 137 MB |

- **Threshold:** 5.0 GiB, because phones sold as 6 GB report about 5.3–5.6 GiB (the kernel keeps the rest). Apps can override the tier.
- **Why nomic:**
  - The same BERT WordPiece tokenizer as mxbai, already implemented.
  - Mean pooling, already implemented.
  - Ollama serves it, so the desktop can build matching indexes, and parity can be tested the same way as mxbai (§15.4).
  - Desktop hybrid recall@5 on *Compose* is 0.75.
- **Not `embeddinggemma` yet:** it needs a SentencePiece tokenizer and comes under Gemma's license terms.
- **Constraints found in step 6:**
  - **One model per book:** the `embedding` key is `unit_id`. Searching an mxbai book with a nomic embedder throws `ModelMismatch`.
  - **Parsing alone breaks 400 MB:** reading a PDF peaked at 470 MB with no model, so a smaller model alone doesn't get a small phone under the target.

**Steps** (all done 2026-10-15; each ends with passing tests):
1. ✅ **Fall back to keyword search on a model mismatch.** `Searcher(keywordsOnModelMismatch = true)` searches a book embedded with other models by keywords only, with one warning per book. Vector-only search over nothing but mismatched books still fails. The CLI keeps exit code 5; `RagEngine` uses the fallback.
2. ✅ **Several models per book (schema v4).**
   - `embedding` is keyed by `(unit_id, model)`, and a new `book_model(book_id, model, dim, status)` table lists every model a book has.
   - `book.embed_*` mirror the *primary* model (the first one added), so code that knows one model per book keeps working.
   - `rag embed --add` adds a model and keeps the others. Without it, embedding with another model replaces them, as before.
   - Summaries stay embedded with the primary model only.
   - v3 files migrate in place: the table is rebuilt and the vectors are kept (`MigrationTest`).
   - Measured on *Art of War* (1,415 paragraphs): each extra model adds ≈ 1 MB (≈ 0.7 KB per paragraph).
3. ✅ **nomic ONNX parity** (`NomicOnnxParityTest`, *Art of War*):

   | nomic build | Avg cosine vs Ollama (docs / queries) | recall@5 hybrid |
   |---|---|---|
   | Ollama | — | 0.85 |
   | ONNX fp32 (547 MB) | 1.0000 / 1.0000 | 0.85 (Ollama index) |
   | ONNX int8 `model_quantized.onnx` (137 MB) | 0.9737 / 0.9724 ❌ | 0.80 (its own index) |
   | ONNX q4 `model_q4.onnx` (165 MB) | 0.8556 / 0.8604 ❌ | 0.65 (Ollama index) |

   - **int8 fails the 0.99 bar, so its vectors are their own model, `nomic-embed-text@onnx-int8`.** The desktop builds small-tier vectors with that same file: `rag embed --embed-model nomic-embed-text --onnx-dir models/nomic-embed-text-v1.5 --add`. Phone and desktop then run the same weights through the same runtime.
   - `OnnxModels` (in `embed-onnx`) records each build's stored name. The parity test checks that the name agrees with the measurement: the Ollama name only when parity holds.
   - **Truncation:** 512 of 768 dimensions without nomic's layer norm is no worse than the full 768 (hybrid recall 0.85 vs 0.80).
   - `--onnx-dir` needs a JVM that ONNX Runtime has natives for: macOS arm64, Linux x64/arm64, Windows x64. On Apple silicon that means an arm64 JDK, not an Intel one under Rosetta; the CLI says so.
4. ✅ **PDF parsing memory.** Measured stage by stage on the phone (`RagEngineBenchmark#parsePeaks`), PdfBox wasn't the cause, so the temp-file idea was dropped. PdfBox's text extraction peaked at only +50 MB. Segmentation spiked to +285 MB of *native* memory: Kotlin's `Regex.findAll` makes a new matcher for every match, and Android's ICU-backed matcher copies its input (here, up to the whole book) into native memory that's freed only at a GC. `Segmenter` now finds blank lines and words with plain loops, using the exact semantics of the JDK's `\s`. The units come out identical, checked against the goldens.
   - The parse peak went from 479 MB to 229 MB.
   - Segmentation went from 1.0 s to 0.2 s.
5. ✅ **Tier selection.** `RagModels.tier(DeviceMemory)` is unit-tested with fake 4 GB, 6 GB and 12 GB phones and a low-RAM flag. `RagModels.forDevice(context, override)` returns the `OnnxModel`: its stored name, files and repository. `RagModels.open(tier, dir)` applies the tier's ONNX settings. The library doesn't download models.
6. ✅ **Measured on the S25** (`ragBenchTier=small|large`; *Compose internals*, 205 pages, 1,598 texts embedded):

   | | Large: mxbai int8 | Small: nomic int8, arena off |
   |---|---|---|
   | Read and split the book, peak RSS | 5.7 s, 326 MB | 5.7 s, 326 MB |
   | Load model | 0.8 s, +390 MB | 0.5 s, +180 MB |
   | Embed a query | median 25 ms | median 11 ms |
   | Embed the book | 101 s | 59 s |
   | Peak RSS while embedding | 585 MB | **384 MB** ✅ |
   | Search, hybrid median | 48 ms | 25 ms |
   | recall@5 lexical / vector / hybrid | 0.55 / 0.80 / 0.80 | 0.55 / 0.70 / **0.75** ✅ |

   - **Arena on, small tier:** 45 s, but the peak was 425 MB. `RagModels.sessionOptions(SMALL)` therefore turns it off.
   - **What's in the peaks:** the test process starts at 122 MB, which is included in every figure.
   - **Desktop vs phone:** the same int8 file on the desktop gives vector 0.75 / hybrid 0.75. The phone's vector result is one question lower, which the "within one question" rule allows. The CPUs' int8 kernels differ.
   - **Not done:** the optional 4 GB emulator run.
7. ✅ §14, §15.6 and the README are updated.

**Acceptance:**
- **Large tier:** ✅ unchanged; recall 0.80, and its peak is now 585 MB (was 600) thanks to step 4.
- **Small tier:** ✅ peak RSS 384 MB < 400; the book in 65 s < 10 min; hybrid recall@5 0.75 ≥ 0.75.
- **Both tiers:** ✅ a DB carrying two models gives the same vector results on the desktop and the phone for each model. The goldens use two deterministic models, `RagEngineDeviceTest`. For real models, the same ONNX file is used on both sides.
- **Contingency** (`snowflake-arctic-embed` 33M): not needed.
- **Model files:** from `nomic-ai/nomic-embed-text-v1.5` (Apache-2.0), in the git-ignored `models/nomic-embed-text-v1.5/`. `onnx/model_quantized.onnx` is the one used on phones; `onnx/model.onnx` and `onnx/model_q4.onnx` were used only for the parity measurements.

## 16. EPUB input (Phase 8, done)

**Goal.** Index EPUB books with the same pipeline as PDFs. Only the first stage changes, turning the file into book text plus chapter starts and page starts. Segmentation (§5.4–5.5), keys, storage, embeddings, summaries and search are unchanged, and a search can mix PDF and EPUB books in one database.

**Why it's worth it.** An EPUB is a zip of XHTML documents, so most of what §5.1–5.3 reconstructs from PDFs by heuristics is explicit markup:

| PDF heuristic | EPUB source |
|---|---|
| header/footer and page-number removal | none needed: there are no printed pages |
| paragraphs from blank lines and page breaks | block elements (`<p>`, headings, list items…) |
| hyphen rejoining at line ends | none needed: text reflows (soft hyphens U+00AD are removed) |
| chapters from bookmarks or TOC pages + offset | the navigation document, with direct links |
| numbered code listings | `<pre>` blocks |
| footnote markers glued to words | `noteref` links and `footnote` asides |

**Scope.** Reflowable EPUB 2 and EPUB 3. Fixed-layout EPUBs (`rendition:layout` = `pre-paginated`) and DRM-protected EPUBs are rejected (§16.2).

### 16.1 Reading the container
1. `META-INF/container.xml` → the package document (`.opf`) path.
2. **Package:**
   - Metadata: `dc:title` → `book.title`; `dc:language` → the sentence-splitting locale when `--locale` isn't given.
   - Manifest and **spine** (reading order). Spine items with `linear="no"` (pop-up notes, covers) are left out of the main text, but footnote lookups (§16.3) can still follow links into them.
3. **Navigation:**
   - EPUB 3: the manifest item with `properties="nav"`. Its `<nav epub:type="toc">` gives chapters, and its `<nav epub:type="page-list">` gives printed pages.
   - EPUB 2: `toc.ncx`. Its `navMap` gives chapters, and its `pageList` gives printed pages.
   - When both exist, EPUB 3's nav wins.
4. The book is identified by the SHA-256 of the file, as for PDFs.

### 16.2 Rejecting what can't be read (exit code 3)
- **DRM** if any of these hold:
  - `META-INF/rights.xml` exists (Adobe ADEPT);
  - `META-INF/sinf.xml` exists (Apple FairPlay);
  - `META-INF/encryption.xml` lists an `EncryptedData` whose target is a content document (XHTML, NCX or OPF) rather than a font.

  Font obfuscation (algorithms `http://www.idpf.org/2008/embedding` and `http://ns.adobe.com/pdf/enc#RC`) protects only fonts and is accepted. The message says the EPUB is DRM-protected and can't be indexed; it gives no workaround.
- **Fixed layout:** `rendition:layout` = `pre-paginated` in the package metadata.
- **Malformed:** not a zip, no `container.xml`, no package document, or no spine. An XHTML document that doesn't parse is skipped with a warning, unless that leaves no text.

### 16.3 From XHTML to book text
Spine documents are parsed with `jsoup` in their reading order, and their text is appended to the book text. Each document starts a new paragraph.
- **Blocks:** each block element becomes one paragraph, ending in a blank line (`\n\n`). Block elements are `p`, `h1`–`h6`, `li`, `dt`, `dd`, `blockquote` (its own text only, its child blocks separately), `figcaption`, `caption`, and `div`/`section` that contain text directly. Inline text is joined in order, and `<br>` becomes `\n`.
- **Headings** are their own one-line paragraphs, as with PDFs (§14).
- **Parsing:** content documents are XHTML and are parsed in jsoup's (lenient) **XML** mode. HTML mode would treat an empty `<span epub:type="pagebreak"/>` as an opening tag that swallows the rest of the document.
- **Code:** `<pre>` (and block-level `<code>`) keeps its line breaks and becomes a code paragraph (`is_code`, §5.4). Code gets a lighter normalization that keeps indentation: NFKC, line endings, zero-width and soft hyphens, trailing spaces. Blank lines are dropped so a listing stays one paragraph. If its lines are numbered n, n+1, …, the numbers are removed with the same rule as §5.4.
- **Tables:** one paragraph per table. Each row is one line, with its cells joined by ` | `. The size cap (§5.4) splits large tables between rows.
- **Left out:** `script`, `style`, `nav` inside content documents, `img` (only its `figcaption` is kept), and elements with `epub:type="pagebreak"`, whose position is recorded for §16.5.
- **Footnotes** (the same intent as §5.1):
  - A reference is `<a epub:type="noteref">`, or a superscript link (`<sup><a href="#…">`) to a note. The marker text is removed from the sentence.
  - A note is `<aside epub:type="footnote|endnote|rearnote">`, or an element with that `epub:type`, or the target of a reference.
  - A note that contains only a URL is dropped. A prose note is kept as a paragraph where it appears in the document (usually after its section), without its own marker.
  - A separate endnotes document follows the normal spine and navigation rules: it's a chapter if the TOC lists it, and it's left out if it's `linear="no"`.
- **Normalization** (§5.2) applies as for PDFs. Soft hyphens (U+00AD) are removed first. Hyphen rejoining finds nothing, because there are no line ends.
- Header/footer removal (§5.1) and the page-break paragraph rule (§5.4) don't apply.

### 16.4 Chapters
- **From the TOC:** each top-level entry links to a document and, optionally, an element id (`chapter3.xhtml#sec2`). Its offset is where that document's or element's text starts in the book text.
- **Parts:** the same rule as for PDF outlines (§5.3, `OutlineChapters`). Many EPUB TOCs nest sections under every chapter, and those must stay sections; real parts become `Part I › 3. The Road`. EPUB adds a stronger signal than size: children that are **separate documents** are chapters, and children that are anchors inside the parent's document (`ch1.xhtml#sec`) are sections. Only when that's mixed does the "at least 3 pages per child" test apply, with page spans from text length at the location size (§16.5). The size test alone misjudged Standard Ebooks' *The Art of War*, whose 13 chapters average 2.2 locations. Deeper levels are ignored (§14).
- **Boundaries** are as in §5.3: a chapter runs from its offset to the next one's, text before the first chapter is front matter (chapter 0), and chapters are numbered in reading order.
- **Fallback:** a TOC with fewer than 2 usable entries is ignored. Each spine document that starts with a heading then becomes a chapter titled by that heading; documents without one join the previous chapter. With no headings at all, the whole book is one chapter titled "Book", as in §5.3.
- `book.chapter_strategy` is `nav` (EPUB 3 nav), `ncx` (EPUB 2), `headings` or `fallback`.

### 16.5 Pages and citations
- **Printed pages:** when the EPUB has a page list, each entry's target (usually a `pagebreak` element) gives the offset where that printed page starts. `page.label` is the printed label (`"xii"`, `"57"`), and `book.page_kind = 'print'`. Citations then match the paper edition.
- **Locations:** without a page list, the book text is split into synthetic pages of `--location-size` characters (default 2,000). `page.label` is `"loc N"`, and `book.page_kind = 'location'`.
- Units and chapters keep storing `page_start` and `page_end` as **page ordinals** into `page`. `UnitRef` and `ChapterRef` (§8.2) gain `pageStartLabel` and `pageEndLabel` for display and citation, and the CLI prints labels. For PDFs the label is the PDF page number, so nothing changes for them.

### 16.6 Interface
```kotlin
interface BookSource {                  // shared with Phase 7 (§15.2)
  val format: String                    // "pdf" | "epub"
  fun read(options: ReadOptions): StructuredBook  // book text, chapter starts, page starts/labels, code ranges, title, locale
}
```
- `PdfBookSource` wraps today's `PdfExtractor` + `ChapterDetector`, with no behavior change. `EpubBookSource` implements §16.1–16.5.
- `BookReader` picks the source by sniffing the file, and everything after it is shared.

### 16.7 Evaluation across formats
Page numbers don't carry between a PDF and an EPUB edition, or between different EPUB page kinds. So an evaluation question may name its answer in a format-independent way:
- `expectedAnchor`: a short, distinctive phrase (at most 8 words) from the answer passage. A hit counts if its paragraph contains the anchor, comparing hash-normalized text. An anchor that spans two paragraphs never matches, so anchors are chosen within one paragraph. Each question must have `expectedPages`, `expectedAnchor`, or both; `expectedChapter` stays optional.
- Committed sets for **copyrighted** books keep using page numbers only, so no quotes from them enter the repository. Anchors are for public-domain fixtures and for local, uncommitted sets.
- `rag eval` reports which kind of target matched.

### 16.8 Fixtures
- **Generated EPUBs** (`TestEpubs`) for every rule above: EPUB 3 nav and EPUB 2 NCX on the same content (same unit keys), parts and numbered sections, page list mid-paragraph, footnotes/endnotes, `<pre>` with and without numbers, tables, soft hyphens, `linear="no"`, nav document in the spine, DRM (`rights.xml`, `sinf.xml`, encrypted content), font-only obfuscation, fixed layout, headings fallback, format sniffing.
- **Committed public-domain books** (`src/test/resources/epub/`, sources and licenses in its README): the same Lionel Giles translation of *The Art of War* in two editions.
  - `sun-tzu_the-art-of-war_lionel-giles.epub` (Standard Ebooks, EPUB 3, 593 KB): 27 chapters from the nav, the 13 chapters under the part "The Art of War", 794 endnotes kept as prose, no page list (locations).
  - `pg132.epub` (Project Gutenberg #132, EPUB 2, 213 KB): 23 chapters from the NCX, translator's notes woven into each chapter.
  - **Known limitation:** Gutenberg's note references are plain text (`… Sun Tzŭ: [1]`), not links, so their 107 `[n]` markers stay in the text. They're harmless for search; removing them would need a text heuristic.
- **Evaluation set** `src/test/resources/eval/art-of-war-se.jsonl`: 20 questions across the 13 chapters (11 keyword, 9 paraphrases checked to share no content words with the anchor's paragraph), each with an `expectedAnchor` (public-domain text, so quoting is fine) and its chapter. Run with the settings calibrated on *Compose* unchanged:

  | Edition | Lexical | Vector | Hybrid (k 60) | Hybrid (k 5, default) |
  |---|---|---|---|---|
  | Standard Ebooks | 0.55 | 0.80 | 0.70 | **0.75** |
  | Gutenberg (same questions) | 0.50 | 0.65 | 0.60 | **0.65** |

  - Keyword questions: 11/11 on Standard Ebooks, 10/11 on Gutenberg.
  - Hybrid dropped two questions below vector-only. That exceeded the one-question rule, so the fusion was re-tuned against all three sets (§8.3, k = 5).
  - `EpubEvalTest` (tag `ollama`) enforces hybrid ≥ 0.75, vector ≥ 0.80, and all keyword questions found.
- Index size for both editions together, with embeddings: 4.96 MB (about 780 KB of text, 2,661 paragraphs).

### 16.9 Steps (each ends with passing tests)
1. `BookSource` + `PdfBookSource`, used by `BookReader`. No behavior change (shared with Phase 7, step 1).
2. Container, package, navigation and the DRM / fixed-layout checks (§16.1–16.2).
3. XHTML → book text: blocks, code, tables, footnotes, soft hyphens (§16.3).
4. Chapters (§16.4), pages and labels with schema version 3 and its migration (§16.5).
5. CLI `--file` with format sniffing; `expectedAnchor` in `rag eval`; fixtures and their evaluation set (§16.7–16.8).
6. Record the evaluation results and the index sizes for the EPUB fixtures in §11 and §13.

### 16.10 Acceptance criteria (Phase 8)
- **No PDF regressions:** every Phase 1–5 test passes unchanged after step 1, and the real-book recall and size are unchanged.
- **Generated EPUBs:**
  - EPUB 3 nav and EPUB 2 NCX books give the same chapters, paragraphs and unit keys for the same content.
  - Parts give prefixed chapter titles, front matter is chapter 0, and a book without a TOC falls back to headings.
  - Footnote markers are gone from the text, URL-only notes are dropped, and prose notes are kept as paragraphs.
  - `<pre>` blocks are code paragraphs without line numbers, tables are one paragraph with one line per row, and no soft hyphen is left.
  - With a page list, every unit has print page labels, and a unit's labels match the `pagebreak`s around it. Without one, the location count is ⌈text length / location size⌉.
  - DRM (`rights.xml`, `sinf.xml`, or an encrypted content document) and fixed layout → exit code 3 with a clear message; font-only obfuscation indexes normally.
  - The offset invariant (§11) holds for every unit.
- **Mixed database:** a PDF book and an EPUB book in one DB can each be searched alone (`--book`) and together; results show the right page labels for each.
- **Migration:** a version-1 or version-2 database opens, migrates to version 3, and still answers the evaluation set with the same recall.
- **Fixture books:** both committed EPUBs index without warnings, and the Standard Ebooks evaluation set is recorded with the unchanged settings. Its hybrid recall@5 is a floor test; the spec records the measured value rather than a target.

## 17. Serving agents (built 2026-10-15)
Two long-running front ends over one shared `RagService` (`cli/src/main/kotlin/rag/server`). Guide: `docs/AGENTS.md`.

- **`rag mcp`:** a Model Context Protocol server over stdio (JSON-RPC 2.0, one message per line; protocol versions 2024-11-05, 2025-03-26 and 2025-06-18).
  - Four read-only tools: `search_books`, `list_books`, `list_chapters`, `read_chapter`.
  - Results come as `structuredContent` and as the same JSON in a text block.
  - Tool failures are results with `isError`; protocol failures are JSON-RPC errors.
- **`rag serve`:** a JSON API on the JDK's HTTP server, bound to 127.0.0.1 by default.
  - Endpoints: `/health`, `/books`, `/books/{id}/chapters[/{n}]`, `/search` (GET or POST).
  - `/search` returns full hits, the same contract as `rag search --json`, or compact passages.
- **Shared service:**
  - **One warm connection:** the `Searcher` caches stay between calls, with one `Searcher` per query model.
  - **Query model:** `--embed-model`, or the most common primary model of the books in scope. Books without it are searched by keywords (`keywordsOnModelMismatch`).
  - **Other processes' writes** (`rag index`, `rag embed`) change SQLite's `PRAGMA data_version`. The next call sees that and drops the caches.
- **Passages** are the compact hit format for models: book, chapter, pages, match type, paragraph text, best sentence, and summary. Null fields are omitted.
- **Measured** from Python (stdlib clients) on the 4-book library (~17k paragraphs) with mxbai through Ollama: the first search takes 0.6–1.2 s, later ones 49–97 ms, against ~1.4 s per `rag search` subprocess before embedding.
- **Not in scope:** writing through the servers (indexing stays a CLI step), authentication (localhost only), and MCP resources and prompts.


## 18. Documents, contracts and code (Phase 9, done)

**Goal.** Index more than books — plain documents, contracts and source code — each with its own
structure, without disturbing the book pipeline.

The structures asked for:

- **paper** (no index section): phrase < paragraph < idea < paper
- **contract**: phrase < paragraph < clause < section < contract
- **code**: line < block < function < class < file < package < module < … < project

### 18.1 Why not a deeper hierarchy
Generalizing the stored hierarchy to arbitrary depth would break stored, user-visible contracts:
the unit key `<hash>-<n><type>-<m><scope>` (§6.1) has one scope slot holding "chapter number or
book id"; `kind` is a `CHECK` constraint; `Hit`/`ChapterRef` is the documented LLM-tool JSON; MCP
`read_chapter` addresses one flat level by integer. Two places would also fail **silently** at the
wrong level: `Searcher.hit()` takes one `parent_id` hop, and `paragraphsMissingEmbedding` joins the
parent for the title that goes into every embedding.

So the hierarchy stays four levels and **each kind maps onto it**, with deeper levels carried in the
`c` unit's path-title — the mechanism PDF parts already use (`OutlineChapters.PART_SEPARATOR`,
e.g. `Introduction › Foreword`).

### 18.2 The four slots per kind
`b` root · `c` nearest named ancestor (deeper levels in its path-title) · `g` retrieval unit
(embedded, `para_fts`) · `p` citation unit (`phrase_fts`).

| Kind | `b` | `c` title | `g` | `p` | Pages |
|---|---|---|---|---|---|
| **book** (unchanged) | book | `Part › Chapter` | paragraph | phrase | PDF / PRINT / LOCATION |
| **paper** | paper | `Heading › Idea 3` | paragraph | sentence | LOCATION |
| **contract** | contract | `§4 Termination › 4.2 Notice` | paragraph | sentence | LOCATION |
| **code** | project | `module/pkg › File.kt › Class` | function | line | FILE (label = relative path) |

- **Code's `p` = line needs no new code:** `Segmenter` already splits by line instead of by sentence
  when `is_code` is set, and `Normalizer.normalizeCode` keeps indentation.
- **Code's "block" is not a stored level.** A function over the token cap is split into several `g`
  units, exactly as `Segmenter.pack`/`splitLong` already split long paragraphs. A block becomes a
  unit only when its function is too big to retrieve whole.
- Deeper ancestry stays searchable: the indexer embeds `parentTitle + "\n" + body` (§5.6), so
  `module/pkg › File.kt › Class` is part of the embedded text.

### 18.3 Engines, and where the data lives
Independence lives in the **reader**, not the storage. Each kind is its own module with its own
detector, fixtures and eval set, so they are developed, tested and run in parallel.

Storage stays the single schema plus one additive column, `book.kind` (**schema version 6**,
default `'book'`), and, for code, one additive table: `project_file` (**schema version 7**: a project's
files with their relative path, SHA-256 and character range, written in the book's own transaction and
deleted with it; a v6 file migrates by creating it). Clients read it to label levels — `rag books`, `list_books` and the sample app
say "clauses" or "functions" instead of "chapters" — and `--kind` scopes a search, symmetric with
`--subject` (§8.5).

**Separate vs merged databases is a runtime choice**, since `--db` picks the file:

| Goal | How | Cost |
|---|---|---|
| Index kinds in parallel | separate files | a search covers one file |
| One search over everything | one file | writes serialize: SQLite has one writer per file |

Identical code either way; switching needs no migration.

**Rejected: separate tables per kind in one file.** It keeps the write serialization while losing
the benefits. It needs every table name in `SqliteStore` parameterized; BM25 scores from separate
FTS tables are not on one scale, so cross-kind keyword ranking becomes arbitrary (the §8.4 bug
class, across kinds); and unit ids restart per table, so fused results still need a `(kind, id)`
pair.

**A director agent** (one MCP server per kind, an agent merging the answers) needs no library
change. It suits kinds on different machines or with different access rules, but as a default it is
weaker than one index: the model merges instead of rank fusion, costing tokens and latency, with no
common ranking.

### 18.4 Detection per kind
- **paper** — `ChapterStrategy.MARKDOWN` when the file has headings (`#`, Setext, `<h1>`–`<h6>`),
  else `IDEAS`. **Ideas are detected lexically** (TextTiling: vocabulary overlap between adjacent
  paragraph windows, cut at the dips).
  *Why not embeddings:* structure is built before and independently of embedding, which is optional
  and resumable (`--no-embed`), and the phone tier uses a different model from the desktop (§15.9).
  Embedding-based structure would give one file different hierarchies on different devices and
  break the desktop/device golden parity tests. An embedding variant can be measured against this
  later and adopted only if it wins.
- **contract** — `ChapterStrategy.CLAUSES`: numbering (`1.`, `1.1`, `(a)`, `ARTICLE IV`, `WHEREAS`,
  `§`); the shallower level is the section, the deeper the clause, combined into the path title.
- **code** — `ChapterStrategy.CODE`: a scanner per language family that strips strings and comments,
  then finds declarations. C-family (Kotlin, Java, JS/TS, C, C++, C#, Go, Rust, Swift) by brace
  balancing; Python by indentation; anything else gets file + line levels only. A project is read
  from a **directory**: files in sorted path order concatenated into one text, with `.gitignore`-style
  skips (build output, `node_modules`, binaries, minified files).

### 18.5 Steps (each ends with passing tests)
1. ✅ Plumbing: `DocumentKind`, `LevelNames`, `book.kind` (v6), level names in `rag books` /
   `list_books` / `BookInfo`, `--kind` filter. Books behave identically (`DocumentKindTest`; a version 5
   database migrates and answers the same, `MigrationTest`).
2. ✅ `document` module, **paper**: plain text, Markdown, HTML (reusing the EPUB jsoup walker), `.docx`
   (a zip of XML: `java.util.zip` + jsoup's XML parser, no new dependency).
3. ✅ **contract** in the same module: clause and section numbering. Evaluation sets and structure goldens
   for both kinds: §18.9.
4. ✅ `code` module: the scanners, directory reading, `PageKind.FILE`, and `rag structure` — a tuning
   harness that prints the detected levels for a file, a folder and a whole project, with counts,
   titles and sizes, so the heuristics can be judged and adjusted. Projects index with
   `rag index --project <dir>` (one document per project; `--file` takes a single source file as a
   project of one), identified by a fingerprint over their files (§18.8). Docs: `docs/CODE.md`.
5. ✅ Folder indexing for documents: `rag index --dir notes/`, one document per file, skipping ones
   already indexed by SHA-256 (`Indexer.indexFolder`: hidden entries and links left out, each file reported
   as indexed, already indexed, not a document or failed; one failure doesn't stop the run, exit code 3).
   On Android, `RagEngine` includes the document and code readers; the sample app's picker and folder
   button take books, documents and single source files (Phase 9 app update, steps 2–4).
6. ✅ Docs (`docs/DOCUMENTS.md`, `docs/CODE.md`, README) and the sample app's kind selector (All by
   default).
7. Dropped: searching several database files at once. A client that splits its documents over several files runs
   one query per file and joins the results itself; `Hit` stays as it is. Scores from different files aren't
   comparable (keyword scores weigh words by each file's own vocabulary), so the client should show one section
   per file or interleave hits by rank, rather than sort by score. Searching across kinds needs none of this:
   one file holds every kind, and `searchByKind` shows them side by side.

### 18.6 Acceptance criteria
- **No regression on books** (the gate for every step): `./gradlew check` with every opt-in variable
  on both SQL drivers; the Android goldens byte-identical; eval unchanged (*Compose* hybrid 0.80,
  *Art of War* 0.75, nomic 0.75/0.80); `:android:connectedDebugAndroidTest` green.
- **Per kind:** its own 20-question eval set (keyword + paraphrase) run by `rag eval` against that
  kind's database, and a structure test over a committed fixture.
- **Code:** `rag structure` reviewed by hand on one file, one package and this repo; a test per
  language family asserting known classes and functions are found; a search for a function name
  returns that function as a `g` unit.
- **Migration:** a version 5 database opens, gains `kind = 'book'`, and answers its eval set
  identically.

### 18.7 Known limits
- Deeper levels are path-titles, not addressable units: `module/pkg › File.kt › Class` can be
  searched and cited, but "all classes in package X" is not a unit query. A true N-level hierarchy
  stays possible later; it breaks keys and the `Hit` contract, and is out of scope.
- Code structure is heuristic, not a compiler front end: macros, generated code, unusual formatting
  and template-heavy C++ will mis-split. `rag structure` exists to make that visible.
- A mixed-kind result list shows different level names per hit. Clients that hard-code the word
  "chapter" need a small change.
- A changed project is indexed as a new book; the old one stays until deleted. `project_file` keeps
  per-file hashes so incremental re-indexing can replace only the changed files later.
- An oversized section header (a class whose KDoc and constructor exceed the 400-token cap) is split
  between lines like any long passage, which can cut a parameter's KDoc in two.

### 18.8 `rag structure` review (2026-11-23)
Run on one file (`core/…/search/Searcher.kt`), one package (`core/…/rag/search`), the `code` module and
this repository (232 files read; 30 skipped: 18 by `.gitignore`, 9 hidden, 3 binary). Findings and fixes:

| Finding | Cause | Fix |
| --- | --- | --- |
| 44 scanner warnings across the repository, all in test files | A Kotlin name in backticks with an apostrophe (`` `the spec's options` ``) started a character literal, which swallowed the function's braces | The lexer skips backtick names (Kotlin, Swift) unmasked; test |
| `class Searcher` not found, so none of its methods were functions and `search` was split at every blank line | KDoc comments between constructor parameters are blank once masked, and a blank line stopped the header's upward walk | Inside an open parameter list the walk continues over comment lines and lines ending in `}` or `;` (capped at 400 lines); test |
| The class's KDoc stayed in the file's section | A lambda default value in the constructor is a block inside parentheses; it moved the doc floor past the KDoc | Blocks inside parentheses no longer move the floor; test |

After the fixes: 0 warnings over the repository; `Searcher.kt` reads as its file, `Mode`, `MatchType`,
`Searcher` (with its KDoc) and the nested `BinaryIndex`, `BitsCache`, `Key` and `Companion`; `search` is one
function in 2 pieces.

**Code evaluation set** (`integration-tests/src/test/resources/eval/core-code.jsonl`): 20 questions over a frozen
snapshot of `core` (32 files), 10 keyword (identifiers) and 10 paraphrase (no identifier words), each answered by
one function's passage in a named section. Lexical, measured 2026-11-23: recall@5 0.85 (keyword 1.00, paraphrase
0.70), MRR 0.65. With `mxbai-embed-large` (measured 2026-11-27, `RAG_OLLAMA=1`): vector recall@5 0.95 (paraphrase
0.90), MRR 0.68; hybrid 0.90 (paraphrase 0.80), MRR 0.77. Floors: lexical 0.85, hybrid 0.90, keyword 1.00. The structure of a committed mini-project (8 files, 2 packages, plus Python,
TypeScript and C) is pinned by a reviewed `rag structure` golden.

### 18.9 Paper and contract evaluation (2026-11-27)
Fixtures in `integration-tests/src/test/resources/documents`, each folder indexed into its own database with
`rag index --dir` (`DocumentEvalTest`):

- **Papers:** a frozen snapshot of this repository's guides in three formats: `ANDROID.md` as Markdown,
  `DOCUMENTS.md` as HTML and `CODE.md` as Word (both made with pandoc; the Markdown sources are kept in `sources/`).
- **Contracts:** two agreements written for these tests, with fictional parties: a master services agreement
  (plain text: `ARTICLE` headings, decimal clauses, lettered items, recitals) and a mutual NDA (Word).

Each kind has a 20-question set (`eval/papers.jsonl`, `eval/contracts.jsonl`; 10 keyword, 10 paraphrase), each
answered by exactly one passage of a named section, and a reviewed golden of every document's section titles
(`documents/structure.golden.txt`). Lexical, measured 2026-11-27, also by `rag eval --mode lexical`:

| Kind | recall@5 | keyword | paraphrase | MRR | section@5 |
| --- | --- | --- | --- | --- | --- |
| paper | 0.70 | 1.00 | 0.40 | 0.61 | 0.75 |
| contract | 0.65 | 1.00 | 0.30 | 0.62 | 0.65 |

With `mxbai-embed-large` (measured 2026-11-27, `RAG_OLLAMA=1`):

| Kind | Mode | recall@5 | keyword | paraphrase | MRR |
| --- | --- | --- | --- | --- | --- |
| paper | vector | 0.90 | 0.90 | 0.90 | 0.73 |
| paper | hybrid | **0.95** | 1.00 | 0.90 | 0.74 |
| contract | vector | 1.00 | 1.00 | 1.00 | 0.97 |
| contract | hybrid | **0.95** | 1.00 | 0.90 | 0.93 |

Floors: lexical as measured, hybrid 0.95, keyword 1.00 in hybrid. The sets are small and were written by the same
hand as the fixtures, so these figures say the pipeline works per kind, not how it compares with other systems.

**No regression on books** (same day, same machine): *Compose* mxbai hybrid 0.80 (vector 0.80) and nomic hybrid
0.75; *Art of War* mxbai hybrid 0.75 (vector 0.80) and nomic hybrid 0.85 (0.80 before), all at or above §18.6's
figures. Not run: `DistractorEvalTest` (needs two more book PDFs) and `OnnxParityTest` (needs the ONNX model files).

Review finding: a definition clause (`1.1 Affiliate. "Affiliate" means…`) kept the definition in its title,
because the name's end was only recognized before a capital letter. A quote before the capital now counts too.

## 19. Languages: model policy, language metadata and multilingual search (Phase 10 done 2026-11-28, Phase 11 done 2026-11-28)

### 19.1 Why
Which embedding model to use, and how many to keep in memory, is decided today by `RagModels.tier(DeviceMemory)`
and the app: the app opens one `OnnxEmbedder` and passes it to `RagEngine`, which uses it for its whole life
(§15.9, §15.10). That is enough for one model per device. The language plan (§19.4) needs several models per
device, loaded together when memory allows and one after another when it doesn't. The rules for that should be
testable without loading a model, and replaceable, for example to force one model at a time on a device that could
hold two.

### 19.2 Design
Three roles, each in its own class:

- **`ModelPolicy`: the rules, nothing else.** Pure decisions over plain inputs: given the device's memory, the
  models available and what a search or an indexing run needs, which models to use, whether they stay loaded
  together or are swapped, and in what order; the ONNX settings per model. No loading, no I/O, so a ruleset is
  tested with made-up devices (as `RagModels.tier` is today with fake 4, 6 and 12 GB phones). The default policy
  reproduces today's behaviour exactly (§15.9: large tier at 5 GiB and not low-RAM, `mxbai-embed-large` int8;
  otherwise `nomic-embed-text` int8 with the CPU arena off). A forced policy replaces it, e.g. "one model at a
  time" or "always the small model", whatever the device.
- **`ModelProvider`: loading and unloading.** Opens and closes embedders from model files, following the policy it
  is given. It owns what it loads (opening, closing, and how many are open at once); it doesn't decide which.
- **`RagEngine`: uses what it is given.** It takes a policy and a provider, hands the policy to the provider, and
  asks the provider for the embedder(s) an operation needs. It holds no model rules. The engine's search state that
  is per model (the vector cache, `Searcher`) is keyed by model, so a model that is swapped out and back in finds its
  cache.

The policy stays called from where the rules are called today: `RagModels.tier`, `model`, `sessionOptions` and
`forDevice` delegate to the default policy, so apps and tests that use them keep working. `RagEngine`'s current
constructor (one embedder, or none) stays, as a fixed provider with a single model; the new constructor takes the
policy and the provider.

The policy and the providers live in `:android`, next to the tiers and the ONNX models they decide about; they
move to `core` if the desktop ever needs a policy. The desktop CLI keeps choosing its model by flags
(`--embed-model`, `--onnx-dir`). `ModelPolicies.force(policy)` replaces the policy for the process (what
`RagModels` and new providers use) and `ModelPolicies.reset()` restores the default; `ForcedModelPolicy` overrides
only a tier or the number of models loaded at once, on top of a base policy.

**Built 2026-11-27 (steps 1–2):** `ModelPolicy`, `DefaultModelPolicy` (today's rules, plus two models at once on the
large tier and one on the small), `ForcedModelPolicy`, `ModelPolicies`; `ModelProvider`, `FixedModelProvider` (the old
constructor), `CachingModelProvider` (least recently used out, room made before a load, so the limit holds while a
model loads), `RagModels.provider(context, modelsRoot)`; `RagEngine(context, dbFile, policy, provider)`, with one
searcher per model. The English results are unchanged: every evaluation set, lexical and with Ollama, scored the
same before and after; the Android goldens are byte-identical. Measured on a Pixel 8a (Android 17) with the real
int8 models (`ModelSwapDeviceTest`, opt-in with `ragModelsDir`): loading `mxbai-embed-large` takes 1.4–1.6 s and
adds about 320 MB (PSS), `nomic-embed-text` 0.65–0.8 s and about 140 MB; one at a time, every switch reloads and two
are never open; two at a time, each loads once.

### 19.3 Steps (each ends with passing tests)
1. **Isolate the policy, no behaviour change.** `ModelPolicy` and the default policy hold today's rules; `RagModels`
   delegates to it. Tests: the tier rule's existing cases through the policy, and a forced policy overriding it.
   Gate: everything unchanged (Android goldens byte-identical, device tests green).
2. **The provider and the engine's new constructor.** `ModelProvider` with an ONNX implementation; `RagEngine(context,
   dbFile, policy, provider)`; the old constructor as a fixed provider. Tests: a fake provider records loads and
   unloads; the engine asks for what each operation needs; a swap-only policy never has two models open; the sample
   app switches to the new constructor and behaves the same.
3. **Language support (§19.4)**: language metadata and the search filter, per-language keyword search, the
   expert/shared vector sets, and the policy's swapping, built and tested with today's English models plus one
   candidate shared model. The steps are in the Phase 10 plan.

**Order of the backlog (decided 2026-11-27):** Phase 10 builds language support; Phase 11 builds the evaluation
sets (Spanish, cross-language, larger English sets) and uses them to choose the Spanish and shared models; the
search rework (query rewriting, re-ranking) follows, tuned once on the chosen models. Phase 10 is model-agnostic
on purpose: it decides where each model is used, not which model, so Phase 11 can swap candidates without code
changes.

### 19.4 Languages: direction (decided 2026-11-27, measured in Phase 11)
- **Language is document metadata**, detected once at index time and stored like the kind. A search takes all
  languages (the default) or a subset, and every hit shows its language. The user decides per search whether, say,
  a legal question should cross languages: legal meaning follows jurisdiction, and the language stands in for it
  (a `jurisdiction` field for legal kinds may follow). Lookup (`HitLocator`, `sectionText`) is unaffected: it works
  from stored text and offsets, never from vectors.
- **No translation, of documents or of queries.** Documents are stored and cited in their own wording (offsets
  into the original text). Translating the query would turn translation errors into search errors, so it is not
  used.
- **Models:** an expert model for English (as today) and one for Spanish; a shared multilingual (or bilingual)
  model for every other language and for every search that crosses languages, since only a shared vector space
  lets a question in one language find passages in another. A document in English or Spanish therefore has two
  vector sets: its expert model's, and the shared model's (about 600 bytes per paragraph per set). Keyword search
  stays per language: in a cross-language search it only matches documents in the question's language.
- **Memory on phones (the policy's job):** a device that can hold two models keeps the expert and the shared model
  loaded together; a tight one searches with one, keeps the results, swaps, searches with the other and merges.
  Results from different models are merged by rank, never by score. Loading costs about 0.6 s per model on the
  S25 (large tier, ≈ 390 MB loaded; small tier ≈ 180 MB).
- **Built 2026-11-28 (step 4):** schema version 8 adds `book.language` (ISO 639: detected with
  `LanguageDetector.detectDocument` at index time, `zxx` for code projects, `und` when unsure); `--language` on
  `rag index` (and `language` on `Indexer.index`, `indexFolder`, `RagEngine.index`) overrides it; a version 7 database
  gains it on opening, detected from each stored text. It shows in `rag books`, `BookInfo` (`list_books`) and on every
  `Hit`.
- **Built 2026-11-28 (step 5):** `languages` on `Searcher.search` and `searchByKind`, `RagEngine`, `RagService`;
  `rag search --language en,es`; `language=en,es` on the HTTP API; `languages` on the MCP `search_books` tool. Codes
  are normalized (case, spaces) and checked; a document matches when its language is in the set, and a code project
  (`zxx`) always matches.
- **Built 2026-11-28 (step 6):** keyword search per language. English, undetermined text and code keep the porter
  tables (`para_fts`, `phrase_fts`), so their results are unchanged (Android goldens identical; the English-only results
  of a library are the same with a Spanish book added). Other languages use `para_fts_x` and `phrase_fts_x`
  (`unicode61`, accents folded), whose text `KeywordAnalysis` prepares in Kotlin: each word lower-cased, followed by its
  stem for Spanish (`SpanishStemmer`, a port of Snowball's, checked against 7,095 words of Snowball's reference output).
  A query for those tables is prepared in the query's language: stated per search (`queryLanguage`, `rag search
  --query-language`), else the engine's or searcher's default language, else the only language searched, else the only
  language in scope, else detected, else English; a query in another language still matches words as written. The two
  keyword lists are merged by rank (BM25 scores of different tables aren't comparable). Schema version 9 moves existing
  non-English books to the new tables. On the Spanish book (430 pages): "varita" finds "varitas", "pocion" finds "Poción".
  Found on the way: that book's chapters aren't detected (one chapter "by fallback"); its headings are Spanish.
- **Built 2026-11-28 (step 7):** the policy names an expert per language (`ModelPolicy.expert(language, tier)`) and a
  shared model (`shared(tier)`); by default both are the tier's model, so nothing changes until Phase 11 picks real
  ones. `ModelRoutes` derives the routes: a document is embedded with its language's expert, then the shared model
  (code and undetermined text count as English); a one-language search uses the expert (or the shared model when the
  language has none), a search across languages the shared model. `RagEngine` stores a document first, then embeds it
  with each model in turn through the provider, so a device holding one model at a time swaps between them;
  `embed(bookId)` adds what the language needs and keeps other sets. Measured on a Pixel 8a with `mxbai` as the English
  expert and `nomic` as the shared stand-in (`ModelSwapDeviceTest`): indexing an English and a Spanish document takes 2
  loads either way (3.7 s one at a time, 2.8 s two at a time); an English search then a cross-language search takes 2
  more loads one at a time and none two at a time; both loaded together use about 600 MB (PSS).
- **Built 2026-11-28 (step 8):** the sample app's language filter (Any language, English, Spanish) and each hit's
  language; queries in the phone's language by default (`RagEngine(…, defaultLanguage = …)`). Scripted on the Pixel 8a
  with the Spanish book beside the English library: "varita" in Spanish finds the book's pages, in English nothing,
  and "coroutines" in Spanish only the code. Docs: `DOCUMENTS.md` (Languages), `ANDROID.md` (policy, provider,
  languages), README (`--language`, `--query-language`).
- **Phase 10 gate, 2026-11-28:** every evaluation set scores as before, lexically and with Ollama (code hybrid 0.90,
  papers 0.95, contracts 0.95; *Compose* mxbai 0.80 and nomic 0.75; *Art of War* mxbai 0.75 and nomic 0.85); Android
  goldens identical; 25 device tests green.
- **Phase 11 step 1, built 2026-11-28:** a PDF with no outline and no usable contents gets its chapters from numbered
  heading lines (`HeadingChapters`, strategy `headings`): `Chapter`, `Capítulo`/`Capitulo`, `Chapitre`, `Kapitel` or
  `Capitolo`, then a number in digits or Roman numerals and an optional title. Lists of such lines (a table of
  contents) are skipped, a repeated heading keeps its first place, and the longest run of consecutive numbers wins
  (at least 3). The Spanish book now has its 30 chapters; every book with an outline or contents is unchanged.
- **Choosing models (Phase 11):** evaluation sets in Spanish, plus cross-language questions, and larger English sets.
  Candidates are compared on them, desktop and phone: a Spanish–English bilingual model and multilingual ones
  (e.g. `bge-m3`, `multilingual-e5`, `embeddinggemma`) against today's English models.
- **Phase 11 steps 2–3, built 2026-11-28:** `hp6-es` (20 questions on the Spanish book: 10 keyword, 10 paraphrase
  sharing no stem with their answer page), `cross-es-en` (10 Spanish questions on *Compose*) and `cross-en-es` (10
  English questions on the Spanish book), in `integration-tests/src/test/resources/eval/`, with pages and chapters only
  (no book text). `MultilingualEvalTest` runs them on a library of both books; `RAG_EVAL_MODEL` adds a model run.
  Lexical recall@5: hp6-es 0.50 (keyword 1.0, paraphrase 0), cross-es-en 0.10, cross-en-es 0.20, compose 0.55.
- **Phase 11 model matrix (2026-11-28, Ollama on the Mac, full dimension), recall@5 vector / hybrid:**

  | Model | Dim | Embed both books | hp6-es | cross-es-en | cross-en-es | compose |
  | --- | --- | --- | --- | --- | --- | --- |
  | mxbai-embed-large (English today) | 1024 | 219 s | 0.35 / 0.40 | 0.10 / 0.10 | 0.40 / 0.40 | 0.80 / 0.80 |
  | nomic-embed-text (English today) | 768 | 71 s | 0.40 / 0.45 | 0.10 / 0.10 | 0.40 / 0.50 | 0.70 / 0.75 |
  | bge-m3 | 1024 | 277 s | 0.55 / 0.55 | 0.70 / 0.70 | 0.70 / 0.70 | 0.70 / 0.70 |
  | embeddinggemma (300M) | 768 | 192 s | 0.70 / 0.70 | 0.70 / 0.70 | 0.80 / 0.80 | 0.80 / 0.80 |
  | snowflake-arctic-embed2 | 1024 | 236 s | 0.55 / 0.55 | 0.70 / 0.70 | 0.80 / 0.80 | 0.65 / 0.65 |
  | nomic-embed-text-v2-moe | 768 | 87 s | 0.60 / 0.55 | 0.80 / 0.80 | 0.70 / 0.70 | 0.70 / 0.65 |
  | qwen3-embedding:0.6b | 1024 | 304 s | 0.60 / 0.65 | 0.80 / 0.80 | 0.70 / 0.70 | 0.80 / 0.75 |
  | granite-embedding:278m | 768 | 102 s | 0.30 / 0.35 | 0.60 / 0.60 | 0.40 / 0.40 | 0.70 / 0.70 |

  *Compose* grown to 40 questions (step 4: 21 keyword, 19 paraphrase), hybrid recall@5: mxbai 0.80, nomic 0.73,
  bge-m3 0.75, **embeddinggemma 0.83**, snowflake-arctic-embed2 0.75, nomic-embed-text-v2-moe 0.73,
  qwen3-embedding 0.75 (lexical 0.60). The Compose floors hold (hybrid ≥ 0.80 with mxbai).

  The English models don't cross languages (0.10). Every multilingual model does; on Spanish paraphrases the best
  reaches 0.4 (embeddinggemma) and keyword search adds nothing to them. The sets are small (10–20 questions, so one
  question is 0.05–0.10): the leaders are within a question or two of each other, so *Compose* was grown to 40 before the choice.
- **embeddinggemma on the English sets (2026-11-28, `RAG_EVAL_MODEL`), hybrid recall@5 against mxbai:** papers
  1.00 (0.95), contracts 0.95 (0.95), code 0.95 (0.90), *Art of War* 0.95 (0.75), *Compose* 0.83 (0.80). It is never
  below mxbai, so it could serve as the English expert too. Its weights are under the Gemma Terms of Use (use
  restrictions passed on to recipients, a notice file with every distribution), not Apache 2.0 like mxbai and nomic.
- **Phase 11 step 6, decided 2026-11-28: `embeddinggemma` everywhere.** It is the desktop default
  (`EmbeddingModel.DEFAULT`) for English, Spanish and every search across languages, so a document has one vector
  set and a phone would hold one model; the policy and provider of Phase 10 stay, so a language can get its own expert
  later. At the default 512 dimensions it scores *Compose* 0.775 (0.825 at its full 768; mxbai 0.80 either way), one
  question below mxbai, within D3; every other set is at or above. Floors are its measured scores: papers 1.00,
  contracts 0.95, code 0.95, *Art of War* 0.95, *Compose* 0.775 (512 dims), and at full dimension hp6-es 0.70,
  cross-es-en 0.70, cross-en-es 0.80, *Compose* 0.825. Subject-filter threshold 0.72 (§8.5). A database embedded with
  mxbai is searched with `--embed-model mxbai-embed-large` (a mismatch is reported, never searched). Phones keep
  mxbai and nomic until Phase 12 ports `embeddinggemma` (SentencePiece tokenizer, ONNX), so a library for a phone is
  still built with `--embed-model mxbai-embed-large`.
- **Full evaluation, 2026-11-28:** every candidate on every set, at the default 512 dimensions and at the model's full
  size (`RAG_EVAL_MODEL`, `RAG_EVAL_DIM`; raw rows in `.qwen-runs/eval/full.tsv`). Hybrid recall@5; Spanish and
  cross-language on the two-book library, the English sets alone. One question is 0.05 (0.10 on the cross sets,
  0.025 on *Compose*), so differences of a question or two are noise: bge-m3 scores es→en 0.90 at 512 and 0.70 at
  full. Licenses from the model cards.

  **512 dims:**

  | # | Model | Spanish | es→en | en→es | Compose | Papers | Contracts | Code | Art of War | Multilingual avg | English avg | All avg | License |
  |---|---|---|---|---|---|---|---|---|---|---|---|---|---|
  | 1 | embeddinggemma | 0.70 | 0.70 | 0.70 | 0.78 | 1.00 | 0.95 | 0.95 | 0.95 | 0.70 | 0.93 | **0.84** | Gemma ToU |
  | 2 | snowflake-arctic-embed2 | 0.60 | 0.60 | 0.80 | 0.73 | 1.00 | 1.00 | 0.90 | 0.85 | 0.67 | 0.90 | **0.81** | Apache 2.0 |
  | 3 | bge-m3 | 0.55 | 0.90 | 0.70 | 0.70 | 0.90 | 0.95 | 0.90 | 0.85 | 0.72 | 0.86 | **0.81** | MIT |
  | 4 | qwen3-embedding:0.6b | 0.60 | 0.70 | 0.70 | 0.70 | 0.95 | 1.00 | 0.90 | 0.85 | 0.67 | 0.88 | **0.80** | Apache 2.0 |
  | 5 | nomic-embed-text-v2-moe | 0.60 | 0.70 | 0.70 | 0.73 | 0.90 | 0.95 | 0.90 | 0.80 | 0.67 | 0.86 | **0.78** | Apache 2.0 |
  | 6 | granite-embedding:278m | 0.30 | 0.70 | 0.40 | 0.80 | 0.90 | 1.00 | 0.90 | 0.80 | 0.47 | 0.88 | **0.72** | Apache 2.0 |
  | 7 | nomic-embed-text | 0.40 | 0.10 | 0.40 | 0.73 | 0.85 | 0.95 | 0.90 | 0.85 | 0.30 | 0.86 | **0.65** | Apache 2.0 |
  | 8 | mxbai-embed-large | 0.40 | 0.10 | 0.20 | 0.80 | 0.95 | 0.95 | 0.90 | 0.75 | 0.23 | 0.87 | **0.63** | Apache 2.0 |

  **full dims:**

  | # | Model | Spanish | es→en | en→es | Compose | Papers | Contracts | Code | Art of War | Multilingual avg | English avg | All avg | License |
  |---|---|---|---|---|---|---|---|---|---|---|---|---|---|
  | 1 | embeddinggemma | 0.70 | 0.70 | 0.80 | 0.85 | 1.00 | 0.95 | 0.95 | 0.90 | 0.73 | 0.93 | **0.86** | Gemma ToU |
  | 2 | snowflake-arctic-embed2 | 0.55 | 0.70 | 0.80 | 0.75 | 1.00 | 1.00 | 0.90 | 0.90 | 0.68 | 0.91 | **0.83** | Apache 2.0 |
  | 3 | qwen3-embedding:0.6b | 0.65 | 0.80 | 0.70 | 0.78 | 0.95 | 0.95 | 0.90 | 0.85 | 0.72 | 0.89 | **0.82** | Apache 2.0 |
  | 4 | bge-m3 | 0.55 | 0.70 | 0.70 | 0.75 | 1.00 | 0.95 | 0.95 | 0.80 | 0.65 | 0.89 | **0.80** | MIT |
  | 5 | nomic-embed-text-v2-moe | 0.55 | 0.80 | 0.70 | 0.73 | 0.90 | 0.95 | 0.90 | 0.80 | 0.68 | 0.86 | **0.79** | Apache 2.0 |
  | 6 | granite-embedding:278m | 0.35 | 0.60 | 0.40 | 0.80 | 0.90 | 1.00 | 0.90 | 0.80 | 0.45 | 0.88 | **0.72** | Apache 2.0 |
  | 7 | mxbai-embed-large | 0.40 | 0.10 | 0.40 | 0.78 | 0.95 | 1.00 | 0.90 | 0.90 | 0.30 | 0.91 | **0.68** | Apache 2.0 |
  | 8 | nomic-embed-text | 0.45 | 0.10 | 0.50 | 0.75 | 0.85 | 0.95 | 0.90 | 0.80 | 0.35 | 0.85 | **0.66** | Apache 2.0 |

- **Models are downloaded by their users, never shipped (decided 2026-11-29).** The repository is public (GitHub),
  so no model weights, converted or quantized files, or tokenizer files enter it, nor any release asset, Git LFS
  object or CI artifact. Gemma's terms make whoever passes its files on a distributor, with notices and use
  restrictions to pass along; the Apache 2.0 and MIT models ask less, but are kept out the same way. What may be in
  the repository: a model's name, prefixes, dimensions, license, link to its terms and download location; code that
  downloads it when the user chooses it (or runs `ollama pull`); and its Outputs (vectors, databases, evaluation
  results). Guards: `.gitignore` (`models/`, `*.onnx`, `*.ort`, `*.gguf`, `*.safetensors`, `tokenizer.model`,
  `tokenizer.json`, `.qwen-runs/`) and `checkRepositoryFiles`, which every module's `check` runs: it fails when git
  tracks any of them. The project is for devices and private networks, not a hosted service (serving Gemma's
  functionality to others would be distribution too).
- **Choosing models in the app (Phase 12 design, 2026-11-29).** The aim is a choice the user can make without knowing
  any of the above, and that carries over to a multiplatform app:
  - **A model catalog in shared code** (`core`): per model its name, size on disk and in memory, dimensions,
    prefixes, languages, the measured scores (the tables above), license, whether the license must be accepted
    before downloading (Gemma's is gated), and its source per platform (an Ollama name on the desktop; ONNX and
    tokenizer locations on phones). `ModelPolicy` reads its choices from the catalog instead of fixed models.
  - **A first-run choice** that recommends one model from the device's memory and the languages of the user's
    documents (detected per document), shows the license with a link to its terms, and downloads from the source
    once accepted; an Apache alternative is one tap away; offline, it uses the models already on the device.
  - **Libraries name what they need.** A database lists the models it has vectors for; opening one whose model is
    missing offers to download it (or, on the desktop, says which `ollama pull` to run) instead of failing with a
    model mismatch.
  - **Switching model** re-embeds in the background (`embed --add`) and keeps searching with the old vectors until
    the new set is complete.
  - Only the runtime differs per platform (ONNX Runtime on Android, Ollama on the desktop, others later), behind the
    existing `ModelProvider`.
- **Search rework (query rewriting, re-ranking) comes after**, tuned once on the final models: weights and prompts
  tuned for the current English-only setup would not carry over.

### 19.5 Where things stand and what's next (2026-12-09)
- **Done:** Phases 10 and 11 (languages, evaluation sets, model choice), the model-file guard, Phase 12 (models in
  the app: catalog, downloads and imports, SentencePiece tokenizers, embeddinggemma on phones, first-run choice,
  switching models in the background; §20; merged into `main`) and Phase 13 (the search rework, measured; §21): 230
  evaluation questions with held-out halves and new floors; re-ranking, full dimensions and query rewriting all fell
  short, so search is unchanged and query rewriting lives in the experimental `query-rewrite` module. Phase 13 is on
  branch `feature/phase13`. The owner commits and pushes.
- **Models now:** desktop default `embeddinggemma` through Ollama. Phones: the model the user chooses at first run
  from the catalog (`DefaultCatalog`): Apache downloads `snowflake-arctic-embed2@onnx-int8` (multilingual, large
  phones), `nomic-embed-text@onnx-int8`, `mxbai-embed-large`; embeddinggemma imported from files the user gets.
- **Rules:** models are downloaded by their users from their source, never shipped in the repository, releases or
  CI artifacts (§19.4). Library tasks take absolute paths and no Android `Context`; Android pieces are thin bridges
  and runners (§20.1). The project targets devices and private networks, not a hosted service.
- **Next:** open. Still to do by hand from Phase 12: the picker import of embeddinggemma in the sample app. The
  remaining search ideas (learned fusion weights from a still larger set, a faster multilingual re-ranker, a
  stronger rewriting model) and the other §14 items wait on a decision.
- **How work runs:** Claude plans, designs stub KDoc and locked tests, and delegates parts to the local Qwen
  (Qwen4-35B-A3B since 2026-12-08, §20.13; more of the work, docs included) through the Mac queue; each run in a
  clone with no history. Scripts and task lists in `.qwen-runs/` (local only); `.qwen-runs/HANDOFF.md` has the
  operational details.

## 20. Models in the app (Phase 12, started 2026-12-01)

### 20.1 Decisions
- **The catalog is data in `core`** (`ModelCatalog`, `CatalogModel`): per model its name, prefixes, dimensions, sizes,
  languages, measured scores (§19.4), license and sources per platform. The code that reads it knows no particular model,
  and an app may pass its own catalog. Plain Kotlin, so it can move to multiplatform common code.
- **Sources** are `Ollama(name)` or `Files(repository, revision, files)` with each file's size and SHA-256 at a pinned
  revision, so downloaded and imported files are checked against the exact bytes parity was measured on. A source is
  either downloaded by the app or supplied by the user (a page to get it from, then the app is pointed at the files).
- **The app downloads only Apache or MIT models.** embeddinggemma is offered as "get it yourself": a link to the page of
  the ONNX build the catalog pins (which links to Gemma's terms), then the user picks the folder and the app checks the
  files. The project never fetches or passes on Gemma's files. On the desktop the user runs `ollama pull` as before.
- **Model handling is library code and model-agnostic; anything specific to a family is a plugin module** a project adds
  only if it needs it: `model-files` (downloads and imports, files and hashes only) and `tokenizer-sentencepiece`
  (Unigram for the XLM-R family, BPE with byte fallback for Gemma), beside `embed-onnx` (the ONNX embedder, the
  `Tokenizer` interface, WordPiece).
- **Parity rule unchanged (§15.8):** an ONNX build keeps the Ollama name only at average cosine ≥ 0.99 at 512 dimensions;
  otherwise it gets a variant name and phone libraries for it are built on the desktop with `--onnx-dir`.
- **Libraries name their models** from the per-book model records that exist already (`LibraryModels`); a missing model
  is reported with the `ollama pull` to run or the model to get, instead of a bare mismatch.
- **Switching** stores nothing about the switch: which vectors a search uses is worked out from each book's vector sets
  (`ModelSwitch.searchModel`): the chosen model once every book has it complete, the old one until then. Old vectors
  stay until the app drops them (`droppableModels`, `dropModel`; §20.12). (The plan's schema 10 with `active` and
  `target` settings was not needed.)
- **No platform API in the library's tasks:** downloads, imports, indexing and re-embedding are plain functions over
  absolute paths, reporting progress as a `Flow` or a callback, runnable from any coroutine or a test. Android-only
  pieces are thin bridges (`PickedFolder` for the system picker) and runners (a foreground worker in the sample).

### 20.2 Steps
0. Sources, sizes, tokenizers, parity (done, §20.3). 1. Catalog in `core`; `ModelPolicy` reads from it. 2. Libraries
name their models (`LibraryModels`, `rag models`, hints). 3. `model-files`: download and import, checked by SHA-256.
4. `tokenizer-sentencepiece`. 5. The multilingual models on phones (ONNX wiring, parity, device measurements).
6. First-run choice in the sample app. 7. Switching in the background. 8. Docs and the release gate.

### 20.3 Step 0: sources and parity (2026-12-01)
ONNX int8 builds against Ollama (Python onnxruntime 1.19.2 on the M2 Max, batch 1; 50 *Art of War* paragraphs and every
Spanish and English evaluation query; average cosine at 512 dims, minimum in brackets). Every file's SHA-256 matched its
pinned revision. Per-text times are desktop CPU, for comparison only; phone figures come in step 5.

| Model | ONNX source (revision) | int8 files | License | Tokenizer | Parity @512 | ms/text |
| --- | --- | --- | --- | --- | --- | --- |
| embeddinggemma | onnx-community/embeddinggemma-300m-ONNX (5090578) | 309 MB (+ 20 MB tokenizer.json) | Gemma ToU, not gated | SentencePiece BPE | **0.992** (0.978): passes | 87 |
| snowflake-arctic-embed2 | Snowflake/snowflake-arctic-embed-l-v2.0 (ac6544c) | 570 MB (+ 17 MB) | Apache 2.0 | XLM-R SentencePiece Unigram | 0.980 (0.973): variant | 105 |
| qwen3-embedding 0.6B | onnx-community/Qwen3-Embedding-0.6B-ONNX (c25a394) | 614 MB (+ 11 MB) | Apache 2.0 | byte-level BPE | 0.81 (0.64) | 210 |
| multilingual-e5-small | Xenova/multilingual-e5-small (761b726) | 118 MB (+ 17 MB) | MIT | XLM-R Unigram | no Ollama build | 9 |

Also found: Google's own repository (google/embeddinggemma-300m) is gated; bge-m3 has an int8 ONNX only from a third
party (Xenova, 568 MB); granite-278m's own ONNX is fp32 only (1.1 GB). The Qwen3 export is a decoder with a key/value
cache, so it needs empty cache inputs and last-token pooling; its low cosine is probably a missing end-of-text token.

multilingual-e5-small (118M parameters) was scored as a small-tier candidate through a local ONNX stand-in for Ollama
(`RAG_EVAL_URL`), at its full 384 dimensions, hybrid recall@5: hp6-es 0.20, cross-es-en 0.30, cross-en-es 0.10,
*Compose* 0.53, papers 0.90, contracts 0.90, code 0.85, *Art of War* 0.60. On Spanish it is below keyword search alone
(0.50), so it is not used.

**Decided from step 0:**
- Phone catalog entries: `embeddinggemma` (stored under its Ollama name; user-supplied) and
  `snowflake-arctic-embed2@onnx-int8` (downloaded from Snowflake's repository).
- Large tier: the Apache default is snowflake-arctic-embed2; embeddinggemma is the better-scoring option the user imports.
- Small tier: no Apache multilingual model with usable Spanish fits, so it keeps nomic, with embeddinggemma as the
  multilingual option the user imports (memory checked in step 5).
- Qwen3 is dropped from the phone candidates (third tokenizer type, largest and slowest, parity unresolved);
  `tokenizer-sentencepiece` covers BPE (Gemma) and Unigram (XLM-R).

### 20.4 Step 1: the catalog (built 2026-12-01)
`rag.catalog` in `core` (not `models`: the repository guard refuses any path with a `models/` segment): `CatalogModel` (an `EmbeddingModel`, full dimensions, multilingual or not, license, scores at
512 and full dimensions, sources), `OllamaSource`, `FilesSource` (stored name, repository, pinned revision, files with
size and SHA-256, model and tokenizer file, tokenizer kind, pooling, delivery, measured parity, least device memory),
`ModelLicense` (whether the app may download), `EvalScores` (averages rounded to 6 decimals, so equal sets tie exactly).
`DefaultCatalog` holds the eight measured models, their scores from `.qwen-runs/eval/full.tsv`, and four phone builds:
mxbai and nomic (as before), `snowflake-arctic-embed2@onnx-int8` and the user-supplied `embeddinggemma`.
`ModelCatalog` finds a model by stored or typed name (an exact stored name first, then the name cut at `@` and at an
Ollama tag), lists builds, and ranks models for a set of languages (multilingual average when any language is not
English, code or undetermined, else the English average; ties by overall average, then name). `Recommender` offers a
device the downloadable build to use, the other downloadable ones, and better user-supplied ones, from each build's
least device memory, the device's low-RAM flag and the documents' languages; it knows no model by name. `OnnxModels`
builds its phone models from the catalog (unchanged: a test compares them with the previous values), and
`DefaultModelPolicy.LARGE_TIER_MIN_BYTES` is the catalog's `LARGE_DEVICE_BYTES`. Android goldens identical.

### 20.5 Step 2: libraries name their models (built 2026-12-01)
`LibraryModels.needed` turns the per-book model records into one `NeededModel` per stored name (its catalog entry, the
books that use it, whether all their vectors are complete, whether this device has it) and `LibraryModels.hint` says
how to get a missing one, from the catalog only: on the desktop `Run: ollama pull <name>`, or `pass --onnx-dir with the
files of <page>` for an ONNX variant; on a phone `Download <model> (<MB> MB)` for a build the app may download,
`Get <model> from <page> and choose its folder (<license>)` for a user-supplied one, or that the model has no phone
build (search by keywords, or embed the library with a phone model). `rag models --db` prints it, checking Ollama's
`/api/tags` (`OllamaEmbedder.pulledModels`) and `--onnx-dir`. On Android, `ModelProvider.has(storedName)` says whether a
model's files are on the device without loading it, and `RagEngine.modelStatus()` returns the list. A search whose model
isn't pulled already says `Run: ollama pull <model>`, so that message is unchanged.

### 20.6 Step 3: `model-files` (built 2026-12-01)
A plain JVM module (`java.net.HttpURLConnection`, `java.io`), used by the desktop and by `:android` as is. Knows files
and hashes, no model. `ModelDownloader.download(build, dir)` fetches each file of a catalog build from its pinned URL
into `<file>.part`, resumes a part with a `Range` request (starting over when the server sends the whole file), refuses a
body longer than the catalog's size, keeps a short or broken part for the next call, deletes a part whose SHA-256
differs, and renames a checked part into place; a file already in place is hashed and kept. It reports progress per
64 KiB chunk and can be cancelled between chunks. `ModelImport` takes a user-supplied build from a folder the user picked,
in the repository's layout or saved flat by a browser (when the file name is unique in the build), lists what is
missing or wrong (size, then SHA-256), and copies nothing unless everything is right. `ModelDirs.dirOf(root, build)` is
`<root>/<repository name>` (the layout the provider already reads) and `present` checks sizes without hashing.
Measured on the Pixel 8a over Wi-Fi: nomic (137.5 MB) downloaded in 33.6 s including a cancel at 5 MB and a resume.
The library asks for no permission; an app that downloads declares `INTERNET`.

### 20.7 Step 4: `tokenizer-sentencepiece` (built 2026-12-01)
A plugin module (pure Kotlin, JVM and Android) that runs a model's tokenizer.json as Hugging Face's `tokenizers` does,
behind the new `Tokenizer` interface of `embed-onnx` (which `WordPieceTokenizer` implements and `OnnxEmbedder` takes).
`TokenizerJson` reads exactly the two pipelines of the catalog's builds and refuses anything else by name:
- Unigram (XLM-R: snowflake-arctic-embed2, bge-m3, granite): SentencePiece's precompiled normalization map (a
  darts-clone trie read like the `spm_precompiled` crate, grapheme by grapheme), runs of spaces collapsed, Metaspace
  (`▁` for spaces, prepended when missing, a word at each `▁`), Viterbi over the pieces' scores with unknown code points
  fused.
- BPE (Gemma): spaces become `▁`, the segment is one word, merges by rank with a priority queue, byte fallback
  (`<0xNN>`).
Both split the raw text on added tokens first (leftmost-longest; Gemma has 6,415, runs of newlines and tabs among them;
XLM-R's `<mask>` takes the whitespace before it), and wrap the ids in the template's special tokens, truncated to the
tokenizer's length (512 for XLM-R, 2048 by default). Checked against `tokenizers` 0.22.2 on 188 texts (accents, emoji,
CJK, ligatures, full-width forms, whitespace runs, literal special tokens, 80 *Art of War* paragraphs, 42 chunks of this
project's code): the same ids for both, and the same normalized text for the map. The tests read the real files from
`RAG_TOKENIZERS_DIR`; only ids are in the repository. On the M2 Max a tokenizer loads in 0.3–0.7 s. Phone memory for
loading Gemma's 20 MB tokenizer.json is measured in step 5.

### 20.8 Step 5: the multilingual models on phones (built 2026-12-01)
**Wiring.** `OnnxModel` carries its tokenizer kind and extra files (`OnnxModel.files`), and opens its tokenizer through
`OnnxTokenizers`, a registry: WordPiece is built in, and the plugin's `SentencePiece.install()` adds Unigram and BPE, so
`embed-onnx` depends on no tokenizer module (the CLI installs it at startup; an app does once). `Pooling.SENTENCE_EMBEDDING`
reads embeddinggemma's own output (mean pooling and two dense layers inside the export). `OnnxModels.ALL` has the four
catalog builds; the provider and `rag models` check every file of a build. `DefaultModelPolicy` still picks mxbai and
nomic: the first-run choice (step 6) sets the model instead of a new default.

**The embedding table.** On the phones embeddinggemma first used about 1.45 GB and the Pixel 8a needed 3.5 s per
paragraph: its int8 export dequantizes the whole embedding table (262,144 × 768, 805 MB as floats) before the `Gather`
that picks a text's rows, on every call. ONNX Runtime's optimization levels change nothing. With one scale and zero
point for the table, dequantizing after the lookup gives identical numbers, so `GatherFirst` rewrites that pattern
(per-tensor `DequantizeLinear` of an initializer used only as a `Gather`'s data) in the graph, through a minimal
protobuf reader and writer (`Proto`; no protobuf library). It is applied to builds whose weights live in extra files
(their graph is small): on first open the provider writes `<model>.gather-first.onnx` beside the user's files (or a
`.plain` marker when there's nothing to rewrite) and never changes the downloaded files. Snowflake has no such pattern;
its ~1.1 GB is the 570 MB file with weights inside, loaded (prepacking off doesn't help), so it stays large-tier.

**Phones** (int8, 512-dim parity against Ollama's vectors for 20 *Art of War* paragraphs and 15 evaluation queries, one
model per process; PSS after embedding, peak RSS):

| Phone | Model | Tokenizer load | Open | Per paragraph | PSS | Peak | Cosine to Ollama |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Pixel 8a (7.4 GiB) | embeddinggemma, before the rewrite | 5.9 s (+91 MB heap) | 27.2 s | 3,547 ms | 1,456 MB | 1,417 MB | 0.9912 |
| Pixel 8a | embeddinggemma | 5.6 s | 13.6 s | 421 ms | 499 MB | 571 MB | 0.9912 |
| Pixel 8a | snowflake-arctic-embed2@onnx-int8 | 2.2 s (+22 MB) | 4.3 s | 281 ms | 783 MB | 1,106 MB | 0.9784 |
| Lenovo TB321FU (11 GiB) | embeddinggemma, before the rewrite | 2.7 s | 4.0 s | 321 ms | 1,462 MB | 1,556 MB | 0.9912 |
| Lenovo TB321FU | embeddinggemma | 2.8 s | 4.4 s | 306 ms | 527 MB | 606 MB | 0.9912 |
| Lenovo TB321FU | snowflake-arctic-embed2@onnx-int8 | 1.1 s | 2.0 s | 205 ms | 1,078 MB | 1,175 MB | 0.9784 |

**Desktop, through this project's tokenizer and ONNX Runtime** (`SentencePieceParityTest`; the multilingual sets with
`RAG_EVAL_ONNX`, full dimension, hybrid recall@5, Ollama's row in brackets): embeddinggemma parity 0.9918 (minimum 0.978),
hp6-es 0.70 (0.70), es→en 0.70 (0.70), en→es 0.80 (0.80), *Compose* 0.80 (0.825, one question of 40); both books embedded
in 630 s on the M2 Max CPU. snowflake-arctic-embed2@onnx-int8 parity 0.9791 (minimum 0.971), hp6-es 0.65 (0.55), es→en
0.60 (0.70), en→es 0.70 (0.80), *Compose* 0.73 (0.75); its own vectors, as its variant name says.

**So:** embeddinggemma, once the user has imported it, fits phones well below the large tier (about 0.5–0.6 GB);
snowflake stays large-tier only. Loading Gemma's 20 MB tokenizer.json takes 2.8–5.6 s and 91 MB of heap: acceptable
once per process; a compact cache is possible later.

### 20.9 Step 6: the first-run choice (built 2026-12-03)
`FirstRun.offer` (core) turns the `Recommender`'s result into the screen's options: the downloadable builds
(`Download`, online only), the user-supplied ones (`Import`, online or not), builds already on the device
(`UseInstalled`), and keyword search only, last. An installed build that covers the documents' languages moves ahead of
a download that isn't installed. On Android, `ModelChoice` keeps the choice (a stored name, keyword search only, or none
yet) in the app's preferences, and `ChosenModelPolicy` makes the chosen build the model for every tier, language and
search, keeping the base policy's memory limits. The sample app shows the offer at the top until a choice is made
(recommended first; each option with its size, languages and license, and for an import its page), downloads in a
`ModelDownloadWorker` (WorkManager, needs a network, resumes and checks SHA-256), imports through the system folder
picker (the files are copied in, then checked by `ModelImport`), and can choose again. It declares `INTERNET` and
`ACCESS_NETWORK_STATE`, and depends on `tokenizer-sentencepiece` (installed in `RagLibrary`). Scripts drive it with
`--es model offer|download:<name>|import:<name>:<folder>|use:<name>|keywords|reset`.

Scripted on the Pixel 8a (release build): the offer for a fresh install (`download snowflake-arctic-embed2@onnx-int8`,
then `import embeddinggemma`, `download nomic`, `download mxbai`, keywords); embeddinggemma imported from its three files
saved flat; *The Art of War* indexed with it, and the Spanish question "¿qué dice sobre engañar al enemigo?" finds
*Laying Plans* in the English book; after choosing again, the installed embeddinggemma is offered first; snowflake
(587 MB) downloaded from Snowflake's repository in 38 s, checked and chosen. Open: indexing in the app with
embeddinggemma ran far slower than the device test (469 ms per paragraph on the same phone, same day); most likely the
`IndexWorker` passing the 10-minute limit of background work. Long embedding moves to a foreground worker in step 7.


### 20.10 Step 7: switching models in the background, long jobs (built 2026-12-04)
Tasks are plain suspend functions with no Android types: they run from any coroutine or a test, and a runner only
launches them and keeps their result. WorkManager is that runner only where a task must outlive the screen.

- `Indexer.embed(limit)` embeds at most `limit` groups and returns `partial` without finishing the book; called again,
  it goes on where it stopped (EmbedLimitTest).
- `ModelSwitch.searchModel` (core) picks the model searches use while a library is re-embedded: the chosen model once
  every book with vectors has it complete; until then the available model with the most complete books, if it covers
  more than the chosen one. So searches keep the old vectors during a switch and never mix two models.
- `LibraryTasks.embedAll` (core) embeds every book that needs it, in id order; a failure is recorded for its book and
  the rest go on; cancellation stops it.
- `RagEngine` embeds in chunks of `EMBED_CHUNK` (32) paragraphs, holding the lock for one chunk at a time, so a search
  waits for one chunk at most; `index()` holds it only to read and store the book. `embedLibrary` re-embeds the library
  with the chosen model; `searchModelFor` says which model searches use now.
- The sample: `LibraryJobs` (index the books folder, re-embed the library, download a model) are plain functions over
  `RagEngine` and files; `Jobs` names them; `JobWorker` runs one by name in the foreground (`dataSync`, a notification
  with progress) in one queue, and keeps its one-line result. If Android refuses a foreground service (an app in the
  background, Android 12+), the job runs as ordinary work; stopped after 10 minutes, it runs again later and resumes.
  Choosing, importing or downloading a model queues `embed-library`. `IndexWorker` and `ModelDownloadWorker` are gone.

Pixel 8a, embeddinggemma:
- ModelSwitchDeviceTest: a library embedded with snowflake-arctic-embed2 (two documents, 80 paragraphs and more)
  re-embedded with embeddinggemma in 53 s while searching: 3 searches with snowflake, then embeddinggemma, never back;
  chunks took up to 16 s, a search waited at most 11.5 s (median 7 s).
- Through JobWorker, with the app in the background: book 1 of 5 (*hp6-es.pdf*, 5,710 paragraphs) embedded for 20 minutes in
  one process, past the 10-minute limit that stopped `IndexWorker`; 476 ms per paragraph over paragraphs 64–1,056,
  and 517 ms per paragraph over the same paragraphs with `RagEngine.index` called directly (EngineIndexSpeedDeviceTest, `ragStopAfter`): the runner costs nothing. The old 568 ms on *The Art of War* was the engine too; the app was slow only because `IndexWorker` was stopped at 10 minutes.
- Open: a search can wait a whole chunk (7–16 s with embeddinggemma). Smaller chunks, or letting a waiting search go
  first, would shorten it.

### 20.11 Step 3c, redone: no platform API in downloads and imports (2026-12-08)
Owner's rule: operations never need a `Context`; they work on absolute paths, and Android is reached through thin
bridges over the OS's abstractions (content providers) only where needed. Downloads progress as a pure Kotlin `Flow`.
- `HttpSource` is a suspend, scoped call (`get(url, from) { response -> }`, `response.read(buffer)`), the shape Ktor
  needs (it streams a body only inside `execute { }`). `HttpSources.default()` returns `KtorHttpSource` (Ktor 3.6.2, OkHttp
  engine), internal, so no caller sees Ktor. It follows redirects to other hosts keeping the range, times out connecting
  (15 s) and reading (60 s), and reports engine failures as `IOException`.
- `ModelDownloader.download(build, dir)` returns a cold `Flow<DownloadProgress>` without buffering: file work in
  `withContext(Dispatchers.IO)`, each emit waits for the collector, so a collector that stops after N events leaves exactly
  those bytes; cancelling the collector stops it and the next collection resumes from the `.part`. `DownloadResult` and
  the `cancelled` lambda are gone. `sha256Of`, `ModelDirs` and `ModelImport` take paths; `ModelImport.plan` (pure) says which
  picked file is which.
- Android: `PickedFolder(contentResolver, treeUri)` lists the picker's tree through `DocumentsContract`, copies the files
  `plan` matches into the model's folder and runs `ModelImport.check` there. The sample no longer depends on
  `androidx.documentfile`; its jobs stop by coroutine cancellation.
- OkHttp 5 needs `compileSdk` 37: `android`, `pdf-pdfbox-android` and the sample compile against 37; `minSdk` and
  `targetSdk` are unchanged.
- Pixel 8a: `ModelDownloadDeviceTest` downloaded nomic (137.5 MB) from Hugging Face through Ktor in 32 s, stopped at 5 MB
  by its collector, resumed, opened. The picker import needs a person at the screen (release gate).

### 20.12 Step 7, the rest: dropping old vectors, resuming after a restart (2026-12-08)
- `ModelSwitch.droppable(books, needed)` (core, pure): a model's vectors can go when no book needs it and every book that
  holds it has all its needed models complete. `RagEngine.droppableModels()` and `dropModel(name)` (refuses anything else);
  the sample's `--es model drop` frees them.
- `ModelDropAndResumeDeviceTest` (Pixel 8a, snowflake → embeddinggemma, two documents): the re-embed cut after its first
  chunk and the engine closed; a new engine on the same database had 16 of the first book's 80 paragraphs left and
  refused to drop snowflake; the second run embedded only those, both books complete, snowflake dropped, searches fine,
  dropping embeddinggemma refused.

### 20.13 Qwen 4 on Phase 12 parts (2026-12-08)
Qwen4-35B-A3B (UD-Q4_K_XL, llama.cpp) took over from Qwen3-Coder-30B. Each run in a clone with one commit and no history
(so Claude's version can't be read), from a contract-only KDoc (no near-code). Retries of parts Claude had written:
1d `OnnxModels.of` (162 s), `OllamaEmbedder.pulledModels`/`serves` (307 s; catches more than the contract names),
4f the SentencePiece pipeline (24 min; ids identical to Hugging Face's on 188 texts × 2). New parts: 3c-b the `Flow`
downloader (690 s, kept: cleaner than Claude's), 7d `droppable` (376 s, kept). 3c-a `KtorHttpSource` timed out after
30 minutes reading Ktor's sources without writing (the task pointed it at the jars); Claude's version kept. So: 5 of 6 on
the first run; library-API parts need the exact calls in the task. From now on Qwen gets more of the work, docs included.


### 20.14 Step 8: docs and the release gate (2026-12-08)
Docs: `docs/ANDROID.md` §1, §3, §4, §6, §10, §11 and the README's Android section, `rag models` and roadmap were drafted
by Qwen 4 from a facts sheet and reviewed against the code (one sentence fixed); SPEC and the handoff by Claude.
Release gate:
- `./gradlew check` (all tests, `checkRepositoryFiles`), Android goldens identical, tests locked.
- Evaluation floors with Ollama: documents, code, EPUB, the real book, multilingual sets (embeddinggemma), all pass;
  the distractor set needs two more of the owner's books and was skipped. SentencePiece parity: embeddinggemma keeps
  the Ollama name, snowflake stays a variant.
- Device tests, all 30 with the opt-in arguments (switching, resume and drop, download through Ktor, multilingual):
  Pixel 8a OK (239 s), Lenovo TB321FU OK (129 s). `ModelSwapDeviceTest` needs mxbai/nomic files in the test app.
- First run scripted on a separate install (`-Pgate`, `rag.sample.gate`), both devices: online (offer recommends
  snowflake; nomic downloaded in 13–20 s; a document indexed; search HYBRID) and offline (offer: import embeddinggemma
  or keywords, no download; keyword search LEXICAL; embeddinggemma imported from a folder, library re-embedded in
  13–20 s; search HYBRID). The first search after the import opens the model (24 s on the Pixel 8a).
- Left for a person: importing embeddinggemma through the system folder picker (`PickedFolder`).
Scripting notes: a folder made by `adb shell` under `Android/data/<package>` belongs to the shell and the app can't
read it; let the app create its folders first. A force-stop between commands kills a running job.

## 21. The search rework (Phase 13, started 2026-12-08)

Plan: a re-ranking stage after fusion (cross-encoder over the fused top N), optional query rewriting on the desktop,
tuned on larger evaluation sets with held-out halves. Step 0 measures re-ranker candidates before any code.

Outcome (2026-12-09): the evaluation sets grew to 230 questions with held-out halves (§21.2), and every lever fell
short of the targets within the latency budget: re-rankers (§21.1, §21.4), full 768 dimensions (§21.2) and query
rewriting (§21.3). Search is unchanged; steps 2–4 (re-ranking stage, ONNX cross-encoder, desktop wiring) and 6
(phones) were dropped. Lasting results: the larger sets, `Evaluation.heldOut`, the new floors, the candidate dumps
(`RAG_DUMP_CANDIDATES`) for measuring any later idea offline, and the `query-rewrite` module (§21.5).

### 21.1 Step 0: re-ranker candidates (2026-12-08)
Candidates (Apache 2.0, ONNX int8, XLM-R or WordPiece tokenizers the project reads), downloaded at pinned revisions to
`.qwen-runs/models/` (never committed): bge-reranker-v2-m3 (onnx-community, 571 MB), gte-multilingual-reranker-base
(onnx-community, 341 MB), mmarco-mMiniLMv2-L12-H384-v1 (cross-encoder, arm64 int8 119 MB), ms-marco-MiniLM-L6-v2
(English, 23 MB). Left out: jina-reranker-v2 (CC-BY-NC), Qwen3-Reranker-0.6B (a decoder; seconds per query on CPU),
mxbai-rerank (English, DeBERTa tokenizer), bge-reranker-base (fp32 only).

Method: the evaluation tests write each question's top 20 hybrid hits (embeddinggemma, `RAG_DUMP_CANDIDATES`,
`CandidateDump`); a Python script re-ranks the non-exact passages with each model (ONNX Runtime, 4 threads, M2 Max)
and scores recall@5 on the same passages, exact matches first, summary hits left out. Today's order finds 138 of 160.

| Re-ranker | Replace the order (top 10) | Best blend: RRF of fused rank and re-ranker rank | ms per question, 20 pairs |
| --- | --- | --- | --- |
| ms-marco-MiniLM-L6 (English) | loses on 6 sets; es→en 7 → 6, at top 20 3 | — | ~250 |
| mmarco-mMiniLMv2-L12 | 128 (−10) | 139 (+1), weight 0.5, top 10 | 1,129 |
| gte-multilingual-reranker-base | 138 (±0; cross-en-es +1, code and Compose −1) | 141 (+3), weight 0.5, top 20 | 4,253 |
| bge-reranker-v2-m3 | did not finish within 900 s per half | — | > 9,000 |

So: replacing the fused order never helps (it loses keyword and Compose questions); blending gains at most one
question on any set, within noise at 10–40 questions per set; the best model costs 2–4 s per query on the Mac,
over the 1 s budget, and several times more on phones. Re-ranking as planned doesn't pay for itself on these sets.
Raw numbers: `.qwen-runs/eval/p13/` (rerank-*.tsv, blend output, scores-*.json).

### 21.2 Step 1: larger sets, held-out halves, and full dimensions (2026-12-09)
- Sets grown: hp6-es 20 → 40 (k11–k15, p11–p25), cross-es-en and cross-en-es 10 → 20, *Compose* 40 → 60 (q41–q50 by
  Claude, q51–q60 drafted by Qwen 4), *Art of War* 20 → 30 (w21–w30 drafted by Qwen 4). Every new paraphrase shares no
  content word with its answer (the Spanish check now lists every offender; "qué" counts as a content word there).
  Qwen's 20 questions were each checked against their pages or passages; one reworded.
- Held-out half: an id ending in an odd number (`Evaluation.heldOut`). Settings are tuned on the even half and
  reported on the odd half.
- New floors (the measured baselines): multilingual sets at full size hp6-es 0.575, es→en 0.75, en→es 0.85, *Compose*
  0.766; *Art of War* hybrid and vector 0.90. Spanish paraphrases are the weakest spot (0.32).
- embeddinggemma at 768 against 512 dimensions, hybrid, all 230 questions (`p13-halves.py`): tuning 92 vs 89 of 114,
  held-out 94 vs 92 of 116 (*Compose* +1, *Art of War* +1); no set loses a question; MRR drops slightly on the two
  cross-language held-out halves. It costs 50% more vector storage and scanning, and re-embedding every library.
  Short of the plan's targets; kept in mind, not adopted.

### 21.3 Step 5: query rewriting on the desktop (2026-12-09)
- `LlmRewriter` (core, pure; Qwen 4's implementation): llama3.2:3b through Ollama writes 3 rewrites and a short
  hypothetical answer (HyDE) for each question; each is searched (hybrid, 512 dimensions) and the lists are fused by
  RRF, the variants weighted 0.5 or 1 against the original. Measured from candidate dumps (`p13-rewrite.py`).
- Median generation time per question on the Mac: rewrites 666 ms, hypothetical answer 1,349 ms (before the extra
  searches). A phone would be several times slower.
- Questions found, tuning / held-out (of 114 / 116): original 89 / 92; rewrites 0.5: 88 / 92; rewrites 1: 89 / 90;
  hyde 0.5: 91 / 91; hyde 1: 93 / 89; both 0.5: 90 / 94; both 1: 91 / 94; rewrites 0.5 + hyde 1: 92 / 92.
- The best variant (both, 0.5) gains 1 + 2 questions, but loses an es→en question (held-out 7 → 6) and a *Compose*
  question; Spanish paraphrases gain one held-out question and none in tuning. Gains and losses swap between halves,
  so most of the movement is noise. Short of the plan's targets (Spanish and cross-language +2, *Compose* +2, no
  losses) at a cost of about 2 s per question. Not adopted; `QueryRewriter` and `LlmRewriter` moved out of core into the unpublished `query-rewrite` module
  (package `rag.rewrite`), with the fusion script (`query-rewrite/eval/fuse.py`) and how to re-run it, for later tries.

### 21.4 gte re-ranker on the larger sets (2026-12-09)
- gte-multilingual-reranker-base over the top 10 or 20 fused hits (512 dimensions), blended with the fused order by
  RRF, all 230 questions (`p13-blend.py`, now reporting the halves). Median 2.7–5.6 s per question on the Mac.
- Questions found, tuning / held-out (of 114 / 116): today 89 / 92; best blends (RRF 1.0 over 10, or 0.5 over 20)
  91 / 95; replacing the order over 10: 89 / 97 but MRR drops on *Compose* and code; over 20 it loses questions.
- Per set (best blend): hp6-es +1, en→es +1, es→en 0, *Compose* +1 or 0, *Art of War* +1 or +2. Short of the plan's
  targets at seconds per question on a desktop, much more on a phone. Together with §21.1 and §21.3: no re-ranking
  stage and no query rewriting in search; Phase 13 steps 2–4 and 6 are dropped.

### 21.5 Step 7: docs and the release gate (2026-12-09)
- Docs: README (status, module list), SPEC §19.5 and §21, `query-rewrite/README.md` (how to re-run the rewriting
  measurement). `docs/ANDROID.md` needs no change: nothing on Android changed.
- Gate: `./gradlew check` (with `checkRepositoryFiles`), the evaluation floors with Ollama and the books (all four
  evaluation tests), and the Android goldens identical to `main`'s. No device run: the phase changed no library code
  that runs on Android (`core` gained only `Evaluation.heldOut`, used by the tests).

## 22. Boilerplate chapters (Phase 14, 2026-12-09)

A book's title page, imprint, colophon, copyright page and license are boilerplate chapters. Phase 14 gives them the
front-matter treatment: their paragraphs are searched at the front-matter weight (§8.3), they get no summaries and no
place in the subject prompt, and they are flagged in `rag structure`, `list_chapters` and the HTTP chapter list. They
stay searchable, and chapter numbers, unit keys and citations are unchanged.

### 22.1 Decisions
- **The book's markup first (EPUB):** a chapter is boilerplate when it starts exactly where a spine document starts
  whose `body` (or the `body`'s first element child, when that is a `section`, `article` or `div`) declares a type in
  `BoilerplateChapters.TYPES` (`epub:type`, or a DPUB-ARIA `role` without its `doc-` prefix): `titlepage`,
  `halftitlepage`, `cover`, `imprint`, `colophon`, `copyright-page`. Reason: the publisher's own labels are exact;
  Standard Ebooks and many EPUB 3 publishers write them.
- **Titles second, only at the edges:** a chapter whose normalized title is in `BoilerplateChapters.TITLES` is
  boilerplate when it is among the first or last 3 (`EDGE`) numbered chapters. The normalization: the text after the
  last `›`, no `™`/`®`, lowercase, every run of whitespace becomes one space, no leading or trailing characters that
  are not letters or digits. The titles, English: `titlepage`, `title page`, `half title`, `imprint`, `colophon`,
  `copyright`, `copyright page`, `uncopyright`, `legal notice`, `the full project gutenberg license`,
  `project gutenberg license`; Spanish: `créditos`, `página de créditos`, `derechos de autor`, `aviso legal`. Reason:
  covers EPUB 2 and PDF, which have no markup; the edge rule keeps a real chapter called "Imprint" or "Copyright" in
  the middle of a book.
- **Books only:** only the EPUB and PDF book sources call `Chapters.markBoilerplate`; papers, contracts and code are
  never classified (a contract's "Copyright" clause is content).
- **Never content-like matter:** prefaces, forewords, introductions, dedications, epigraphs, bibliographies, endnotes
  and indexes are never boilerplate, even when typed `frontmatter` or `backmatter`.
- **Same treatment as front matter:** `Searcher` multiplies the fused score of paragraphs in boilerplate chapters by
  the front-matter weight (0.5, `--front-matter-weight`, §8.3); `SummaryIndexer` leaves them out unless nothing else
  is left; `SubjectIndexer` leaves their titles out of the prompt.
- **Chapter 0 is not marked:** it is front matter, already down-weighted.
- **Stored as a chapter flag:** `unit.boilerplate` (chapters only), schema version 10. The migration flags existing
  book chapters by title (the edge rule); flags from an EPUB's markup come when the book is indexed again.

### 22.2 Where it lives
- `BoilerplateChapters` (core, pure): the rules `normalize`, `byTitle`, `byTypes`.
- `Chapters.markBoilerplate`: applies them to a book's chapters; chapter 0 is never marked.
- `EpubPackage.structuralTypes`: the `epub:type` and `role` values of a spine document's `body` (and its first
  `section`, `article` or `div` child).
- `EpubBookSource`: passes the typed documents' start offsets. `PdfBookSource`: none (a PDF has no markup).
- `SqliteStore`: `unit.boilerplate`, `boilerplateChapters(bookId)`, `StoredUnit.boilerplate`.
- `Searcher`: `downWeightFrontMatter` puts their paragraphs at the front-matter weight (§8.3).
- `SummaryIndexer`: no summaries for them, and they stay out of the book summary.
- `SubjectIndexer`: their titles stay out of the subject prompt.
- `StructureReport`: `  (boilerplate)` after the section line in text; the `boilerplate` field in JSON only when true.
- `ChapterInfo.boilerplate`: the flag in `list_chapters` and the HTTP chapter list (§17).

### 22.3 The fixtures
- Standard Ebooks' *The Art of War*: Titlepage, Imprint (chapters 1–2), Colophon, Uncopyright (26–27) are flagged, by
  their markup and by title; the preface, introduction, bibliography and endnotes are not.
- Gutenberg's pg132: "THE FULL PROJECT GUTENBERG™ LICENSE" (chapter 23) is flagged, by title (EPUB 2, no markup).
- Measured before the change (Phase 13 dumps): boilerplate appeared twice in 600 *Art of War* hits (top 20 of 30
  questions), at ranks 16 and 20, never in a top 5; the evaluation scores were not expected to move.

### 22.4 Release gate (2026-12-09)
- `./gradlew check` green, with `checkRepositoryFiles`. New tests: `BoilerplateChaptersTest` (7), `ChaptersBoilerplateTest`
  (6), `EpubStructuralTypesTest` (4), one each in `EpubBookSourceTest`, `EpubFixturesTest`, `MigrationTest`,
  `SummaryIndexerTest`, `SubjectIndexerTest`, `StructureReportTest`, `RagServiceTest`, and `BoilerplateWeightTest` (2).
- Evaluation floors hold on every set with Ollama and the local books (multilingual 4 tests, documents 6, code 5, EPUB
  1, none skipped). *Art of War* candidate dump at 512 dimensions: 26 of 30 found in the top 5, as before; no
  question's top 5 changed; the two boilerplate hits (ranks 16 and 20) left the top 20.
- A version-9 database indexed by `main`'s CLI opens with the new CLI, migrates to version 10 and flags Titlepage,
  Imprint, Colophon, Uncopyright and the Gutenberg license by title.
- Broad questions on the Standard Ebooks fixture (lexical, top 10): with the weight, content and endnotes come first for
  "may I copy or share this book", "public domain" and "typeface cover painting"; the uncopyright, imprint and
  colophon stay in the top 10. A query that names the publisher ("Standard Ebooks") still finds the imprint first.
- Android goldens against `main`'s: the chapter lists gain `[boilerplate]`, and the search lines change only where a
  hit was a paragraph of the *Art of War* title page (its short paragraphs won fake-model queries); unit keys are
  unchanged.
- Device tests (`.qwen-runs/checks/p14-gate-device.sh`, without the download test): Pixel 8a (Android 17), all 30
  instrumented tests pass in 211 s, including the goldens with the boilerplate flags; Lenovo TB321FU (Android 16), all
  30 pass in 114 s.
- Parts written by Qwen 4 (all first runs): `BoilerplateChapters`, `Chapters.markBoilerplate`,
  `EpubPackage.structuralTypes`, `Searcher.downWeightFrontMatter`, and this section's first draft (§22–22.3 and the
  §5.7, §7, §8.3, §14 edits). Claude: the stubs, KDoc and tests, the EPUB and PDF wiring, the store and migration,
  summaries and subjects, the reports, README.

## 23. Groundwork for multiplatform (Phase 15, 2026-12-14)

Phase 15 prepares the code base for Kotlin Multiplatform. The sample app's screens moved behind one UI interface per
screen with a reactive state, shown with Android views or with Compose, and core lost its Java dependencies behind
small platform interfaces. There is no multiplatform module yet. The library's behaviour, its API apart from the
`File` overloads (§23.2), its index format and its results are unchanged.

### 23.1 The sample app
- **One interface per screen:** `MainUi` (`render(state)` plus an `Events` interface the user's actions go through),
  `TextViewerUi` and `BookViewerUi` (imperative: show a message, a PDF page, an EPUB chapter). Two implementations
  each: `MainViews`, `TextViewerViews` and `BookViewerViews` (Android views built in code) and `MainCompose`,
  `TextViewerCompose` and `BookViewerCompose` (Compose, Material 3, one composable per section). `UiChoice` picks
  one: `--es ui views|compose` on any start, kept in prefs.
- **The main screen's logic is plain Kotlin:** `MainModel` takes events and exposes `StateFlow<MainState>`; Android
  stays behind `MainPorts`, which `MainActivity` implements. Reason: testable on the JVM with fakes, and shareable
  later.
- **Jobs:** `LibraryJobs` holds the work as plain suspend functions; `Jobs` maps a name to one, and `JobWorker`
  (WorkManager) only runs them by name.
- **The engine is leased:** `Retiring<T>` and `RagLibrary.withEngine { }`; a model change retires the engine
  (`RagLibrary.reset()`), which closes only when the last lease ends. Before Phase 15 it was closed under running
  searches, which failed with "connection is closed".
- **Parity:** the same visible content and the same events; not pixel-identical. The Compose screens keep Material 3.
- **Fixed on the way:** the EPUB viewer opens the hit's chapter: `HitLocator.epubDocument(file, text, chapter)` lets
  the table of contents entry for the hit's chapter win over the first document holding the text, which was the
  Bibliography for a chapter heading. Keywords-only re-index no longer reports already-indexed books as failed:
  `RagEngine.canEmbed()` says whether there is a model to finish their vectors with.
- **Tests:** `MainModelTest` (14, JVM), `RetiringTest` (4), and on the device `MainViewsTest` (4), `MainComposeTest`
  (4), `TextViewerComposeTest` (1), `LibraryJobsTest` (1).

### 23.2 Core without Java
- **Kotlin first, abstraction second:** Java uses with a common Kotlin equivalent were replaced (ULong hex,
  `countOneBits`, `kotlin.time.Clock`, Char categories, `kotlin.math`, `lowercase()`); small own code where none
  exists: `BinaryHeap` (a twin of `java.util.PriorityQueue`, down to the backing order), `Scripts` (a Unicode script
  table for the BMP replacing `Character.UnicodeScript`), `Sha256` (FIPS 180-4), `toHex()`, `ZipDirectory` (a zip's
  central directory and stored entries, no decompression), `DocumentCharset` (strict UTF-8 with a Latin-1 fallback).
- **What no target can share sits behind interfaces in `:platform`** (`rag.platform`, plain Kotlin): `Platform`
  (`files`, `unicode`, `log`, `plugins`, `setting(name)`), `FileSystem` (by string path: `kind`, `list`, `child`,
  `name`, `open`), `UnicodeText` (NFC, NFKC), `Log`, `Plugins` (installed implementations of an interface), and
  `BookInput` (a book's name, optional path, size and bytes by range; `BookInput.of(name, bytes)`,
  `BookInput.folder(path, name)`). Reason: what the browser and iOS lack (a file system, synchronous SHA-256,
  ServiceLoader, system properties).
- **`:platform-jvm` implements them for the JVM and Android** (`JvmPlatform`, `JvmFileSystem`, `FileBookInput`, …);
  core reaches it in one place, `defaultPlatform`, which becomes `expect`/`actual` in a multiplatform build.
- **API change:** `BookSource.read` and `fingerprint` take a `BookInput`; `Indexer.index` takes a `BookInput` and
  `indexFolder` a path; `Evaluation.parse(text)`. The `java.io.File` overloads stay as extension functions in
  `rag.platform.jvm` (core's `rag/platform/jvm/FileOverloads.kt`): callers add an import. `ReadOptions.locale` is
  gone (no reader used it). The SQL driver setting `rag.sql.driver` comes through `Platform.setting`. An EPUB whose
  `mimetype` entry is compressed is recognized by `META-INF/container.xml`.
- **The guard:** `checkCoreJava` (with `core`'s `check`) fails on Java names in core outside `rag/platform/jvm` and
  in `:platform` at all; comment lines don't count. Its temporary allow-list emptied file by file and is gone.
- **The future multiplatform module** will be a Gradle `kotlin("multiplatform")` subproject of this build.

### 23.3 Where it lives
- Sample app (`samples/android-app`): `MainUi`, `TextViewerUi`, `BookViewerUi` and their implementations
  (`MainViews`, `TextViewerViews`, `BookViewerViews`; `MainCompose`, `TextViewerCompose`, `BookViewerCompose`),
  `UiChoice`; `MainModel`, `MainState`, `MainPorts` (`rag.sample.main`); `MainActivity`; `LibraryJobs`, `Jobs`,
  `JobWorker`, `Retiring`, `RagLibrary` (`rag.sample`).
- `:platform` (`rag.platform`): `Platform`, `FileSystem`, `UnicodeText`, `Log`, `Plugins`, `BookInput`.
- `:platform-jvm` (`rag.platform.jvm`): `JvmPlatform`, `JvmFileSystem`, `FileBookInput`, `JvmUnicodeText`, `JvmLog`,
  `JvmPlugins`.
- `core`: `defaultPlatform` (`rag.platform`); the `File` overloads (`rag.platform.jvm`, `FileOverloads.kt`);
  `BinaryHeap`, `Sha256`, `ZipDirectory`, `toHex` (`rag.util`); `Scripts` (`rag.language`); `DocumentCharset`
  (`rag.extract`).
- `android`: `RagEngine.canEmbed()`, `HitLocator.epubDocument(file, text, chapter)`.
- `build.gradle.kts`: `checkCoreJava`.

### 23.4 Release gate (2026-12-14)
- `./gradlew check` green: 884 tests, 81 skipped (the opt-in ones), none failed; `checkRepositoryFiles` and
  `checkCoreJava` (no allow-list) pass. New tests: `BinaryHeapTest` (4), `ScriptsTest` (2), `Sha256Test` (6),
  `ZipDirectoryTest` (7), `HexTest` (1), `BookInputTest` (3), `JvmFileSystemTest` (7), and in the sample
  `MainModelTest` (14), `RetiringTest` (4) and the device tests above.
- Evaluation floors hold with Ollama and the local books (multilingual 4 tests, documents 6, code 5, EPUB 1, none
  skipped).
- Android goldens identical to `main`'s (`167a340`): unit keys, chapter lists and search lines unchanged.
- Device tests (`.qwen-runs/checks/p14-gate-device.sh`, models pushed with `p15-push-models.sh` after the apps were
  wiped): Pixel 8a (Android 17), all 30 instrumented tests pass in 388 s; Lenovo TB321FU (Android 16), all 30 pass in
  123 s.
- The sample on both phones: unit tests 18 of 18, device tests 10 of 10; the scripted scenarios from a clean install
  give the same log lines with `--es ui views` and `--es ui compose`, on the Pixel and the Lenovo alike, and the same as
  the Pixel's 2026-12-10 baseline.
- Parts written by Qwen 4: `MainViews`, `TextViewerViews` (step 1), `MainViews` rendering the state (2c), `MainCompose`
  and `TextViewerCompose` (3b), `BinaryHeap`, `Scripts`, `JvmFileSystem` and `FileBookInput`, `Sha256`,
  `ZipDirectory`, and this section's first draft (§23–23.3, the README and `docs/ANDROID.md` edits). Claude: the
  interfaces, stubs, KDoc and tests, `BookViewerUi` and its implementations, `MainModel`, the engine lease, the
  `:platform` modules and core's rewiring, the two bug fixes, this gate.

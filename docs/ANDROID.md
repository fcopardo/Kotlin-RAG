# Using the library in an Android app

This guide adds book indexing and search to an Android app: PDF and EPUB books, documents (Markdown,
text, HTML, Word) and source code (a project folder or a single file, see [CODE.md](CODE.md)), keyword and
meaning-based search, optional subject filters, all on the device. Every step here is what the
sample app in [`samples/android-app`](../samples/android-app) does; that app was built as a minified
release and run on a Galaxy S25 (Android 16).

## 1. Requirements

| | Minimum | Notes |
|---|---|---|
| `minSdk` | 26 (Android 8.0) | |
| `compileSdk` | 37 | The HTTP client brings OkHttp 5, which needs it: Ktor (client core and its OkHttp engine) is behind `HttpSource`, and `minSdk` and `targetSdk` are not affected. |
| Kotlin | 2.2 | The library targets Kotlin 2.2 (AGP 9's built-in version), so apps on 2.2 or newer can read it. |
| Java target | 17 | The sample builds with Java 17 and Kotlin `jvmTarget` 17. |
| Android Gradle Plugin | 9.x | Tested with 9.4.1. |
| Device RAM | about 3 GB | Which models fit is decided by the catalog (§4). |

## 2. Get the library

The library is published as Maven artifacts under the group `rag`. Until it's on a shared Maven
repository, publish it to your machine's local Maven repository from a clone of this project:

```bash
./gradlew publishToMavenLocal
```

This writes `rag:android:0.1.0` and the modules it depends on to `~/.m2/repository/rag/`.

In your app's `settings.gradle.kts`, add `mavenLocal()` for the `rag` group only, so nothing else is
resolved from your local Maven repository:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("rag") } }
        google()
        mavenCentral()
    }
}
```

## 3. Gradle setup

In the app module's `build.gradle.kts`:

```kotlin
android {
    defaultConfig {
        // ONNX Runtime and SQLite ship native code for four ABIs (~150 MB); phones need arm64 only.
        // Add "x86_64" to run on an emulator.
        ndk { abiFilters += "arm64-v8a" }
    }
    packaging {
        // Several library modules register services under the same META-INF/services names.
        resources.merges += "META-INF/services/**"
    }
}

dependencies {
    implementation("rag:android:0.1.0")
    // Only for the SentencePiece models (snowflake-arctic-embed2, embeddinggemma): the tokenizer plugin.
    // Call SentencePiece.install() once before opening one of them (see samples/android-app/.../RagLibrary.kt).
    implementation("rag:tokenizer-sentencepiece:0.1.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0") // for background indexing (§6)
}
```

- **Size:** with arm64 only, the sample's release APK is 41 MB. Most of that is ONNX Runtime and the
  bundled SQLite.
- **Permissions:** downloading a model needs this in your app's manifest; the library itself declares
  no permissions:

  ```xml
  <uses-permission android:name="android.permission.INTERNET" />
  ```

- **R8:** nothing to add. The library ships consumer rules:
  - one that keeps ONNX Runtime's classes, which its native code finds by name (without it a minified
    app crashed on the first embedding);
  - one that silences PdfBox-Android's optional JPEG 2000 decoder.
- **Dependencies it brings in:** PdfBox-Android, jsoup, the AndroidX bundled SQLite driver, ONNX
  Runtime for Android, Ktor (client core and its OkHttp engine, used only behind `HttpSource`), OkHttp,
  kotlinx-coroutines and kotlinx-serialization.

## 4. Model files

Keyword search needs no model. Meaning-based search needs an embedding model, which the user chooses at
first run. The library knows the models from a catalog: `DefaultCatalog.CATALOG` is plain data — names,
licenses, the files of each phone build with their sizes and SHA-256, and measured scores — and you can
replace it with your own `ModelCatalog`, which you pass to `RagEngine`.

The models live in one folder the app owns (`modelsRoot` in the examples below), e.g.
`File(context.getExternalFilesDir(null), "models")`. Each build gets `modelsRoot/<repository name>/`.

### The phone builds in the default catalog

| Stored name | License | Who gets the files | Size | Languages | Phones |
|---|---|---|---|---|---|
| `mxbai-embed-large` | Apache-2.0 | the app downloads them | 337 MB | English | the large tier: about 6 GB of RAM or more |
| `nomic-embed-text@onnx-int8` | Apache-2.0 | the app downloads them | 138 MB | English | any phone |
| `snowflake-arctic-embed2@onnx-int8` | Apache-2.0 | the app downloads them | 587 MB | Spanish, English and more | the large tier: about 0.8–1.1 GB while loaded. The recommended download for multilingual libraries. |
| `embeddinggemma` | Gemma Terms of Use | the user supplies them | 330 MB | Spanish, English and more | about 0.5–0.6 GB while loaded, so it fits phones below the large tier too; the best scores of the four |

The size is the sum of the build's files. Every file comes from a pinned Hugging Face revision
(`FilesSource.repository`, `FilesSource.revision`).

### Licenses: what the app may download

The app downloads only Apache-2.0 and MIT models (`ModelLicense.appMayDownload`). embeddinggemma is under
Gemma's Terms of Use, so the user gets its files:

- The catalog links to the page of the ONNX build it pins (`FilesSource.pageUrl`), which carries Gemma's
  terms.
- The user downloads the files, then picks their folder in your app (below).
- The files are checked against the catalog's sizes and SHA-256 before they are used.
- This project never fetches or passes on Gemma's files.

### Recommending a model

`Recommender(catalog).recommend(totalMemoryBytes, lowRam, languages)` and `FirstRun.offer(...)` turn the
phone's memory and the documents' languages into the options to show: download, import, use a model already
on the phone, or keyword search only.

```kotlin
val catalog = DefaultCatalog.CATALOG
val memory = RagModels.memory(context)                       // total RAM and Android's low-RAM flag
val languages = setOf("es", "en")                            // the documents' languages (ISO 639 codes)
val installed = catalog.builds()
    .filter { ModelDirs.present(modelsRoot.path, it) }.map { it.storedName }.toSet()

val rec = Recommender(catalog).recommend(memory.totalBytes, memory.lowRam, languages)
val offer = FirstRun.offer(rec, catalog, installed, online = true, ModelCatalog.needsMultilingual(languages))

offer.recommended   // shown first; a model already on the phone comes before a download
offer.others        // the rest, keyword search only always last
```

- **`languages`:** the ISO 639 codes of your documents. The sample reads them from the books already
  indexed, and falls back to the phone's language when there are none.
- **`online`:** whether a download is possible now; the sample checks the network. An import works offline.
- **An option** is a `ModelOption.Download`, `ModelOption.Import` or `ModelOption.UseInstalled`, each carrying
  the build it is about (`build`), or `ModelOption.KeywordsOnly`.

### Downloading a model

`ModelDownloader().download(build, dir)` returns a cold `Flow<DownloadProgress>`: nothing happens until you
collect it. It resumes from `.part` files, checks each file's size and SHA-256 against the catalog, and
completes when every file is in place. Cancelling the collecting coroutine stops it; collecting again
resumes. Folders are absolute paths, so no Android API is involved:

```kotlin
val dir = ModelDirs.dirOf(modelsRoot.path, build)   // <modelsRoot>/<repository name>
ModelDownloader().download(build, dir).collect { p -> show(p.doneBytes, p.totalBytes) }
```

`dir` is where the provider looks for the model, so a finished download is ready to use. A failure throws
`DownloadException` and leaves what is already on disk; the next run resumes it.

### Importing files the user supplied

On Android the system folder picker gives a `content://` tree, not a path.
`PickedFolder(contentResolver, treeUri)` bridges it: it reads the folder, copies the matching files into the
model's folder and checks them, and returns the problems (empty when the import worked).

```kotlin
val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) lifecycleScope.launch {
        val problems = PickedFolder(contentResolver, uri).import(build, ModelDirs.dirOf(modelsRoot.path, build))
        show(problems)   // empty: every file is in place and matches the catalog
    }
}
pickFolder.launch(null)
```

`import` is a suspend function, so call it from a coroutine. From a folder you have a path for,
`ModelImport().import(build, source, dir)` copies and checks the same way. Files are found in the
repository's layout or saved flat, as a browser leaves them.

### Using the choice

Save the choice (`ModelChoice.choose(context, build)`, or `ModelChoice.chooseKeywordsOnly(context)`), and
build the engine with `ChosenModelPolicy(chosenBuild)` and `RagModels.provider(context, modelsRoot)`, as the
sample's `RagLibrary.create` does:

```kotlin
SentencePiece.install()   // once per process, for the SentencePiece builds
val choice = ModelChoice.get(context)
val provider = if (choice == ModelChoice.Choice.KeywordsOnly) FixedModelProvider(null)
               else RagModels.provider(context, modelsRoot)
val policy = ChosenModelPolicy((choice as? ModelChoice.Choice.Model)?.build, ModelPolicies.current)
val engine = RagEngine(context, File(context.filesDir, "library.db"), policy, provider,
    defaultLanguage = Locale.getDefault().language)
```

The model opens on first use, not when the engine is created. Files the app doesn't have yet — a download
that hasn't run, an import that hasn't happened — leave the engine indexing and searching by keywords.

### A library built on the desktop

`RagEngine.modelStatus()` lists the models a library's vectors come from, whether each one is on the phone,
and how to get a missing one:

```kotlin
for (m in engine.modelStatus()) {
    m.storedName   // the name recorded with the vectors, e.g. "embeddinggemma"
    m.bookIds      // the books that have its vectors
    m.complete     // whether all of those books' vectors from it are complete
    m.available    // whether this phone can embed queries with it
    m.hint         // what to do when it isn't available: "Download snowflake-arctic-embed2 (587 MB)", …
}
```

### Getting the files onto the phone by hand

- **While developing:** push them with adb into the app's external files folder, which needs no
  permissions. Models go in `models/<repository name>/`, the repository's own name
  (`mxbai-embed-large-v1`, `nomic-embed-text-v1.5`, `snowflake-arctic-embed-l-v2.0`,
  `embeddinggemma-300m-ONNX`), and inside it each file keeps its path in the repository:

  ```bash
  adb push model_quantized.onnx /sdcard/Android/data/<your.app>/files/models/mxbai-embed-large-v1/onnx/
  ```
  ```bash
  adb push vocab.txt /sdcard/Android/data/<your.app>/files/models/mxbai-embed-large-v1/
  ```

- **In production:** don't ship models in the APK (Google Play's base APK limit is 200 MB). Download them
  or let the user import them, as above.

### Measured on phones

int8, per paragraph while indexing, one model per process (SPEC §20.8):

| Phone | Model | Per paragraph | Memory while indexing |
|---|---|---|---|
| Pixel 8a | embeddinggemma | 421 ms | 499 MB |
| Pixel 8a | snowflake-arctic-embed2@onnx-int8 | 281 ms | 783 MB |
| Lenovo TB321FU | embeddinggemma | 306 ms | 527 MB |
| Lenovo TB321FU | snowflake-arctic-embed2@onnx-int8 | 205 ms | 1,078 MB |

Indexing a whole book in the app with embeddinggemma on the Pixel 8a ran at about 500 ms per paragraph, so a
long book takes many minutes (§6).

## 5. One engine per process

`RagEngine` holds the SQLite connection and runs one call at a time on `Dispatchers.IO`. Create one
per database and share it, from your DI graph or an object like this:

```kotlin
object RagLibrary {
    @Volatile private var engine: RagEngine? = null

    fun engine(context: Context): RagEngine = engine ?: synchronized(this) {
        engine ?: create(context.applicationContext).also { engine = it }
    }

    private fun create(context: Context): RagEngine {
        // The policy picks the models; the provider opens them from models/<name>/ when their files are there.
        // Without model files the engine still indexes and searches by keywords.
        val provider = RagModels.provider(context, File(context.getExternalFilesDir(null), "models"))
        return RagEngine(context, File(context.filesDir, "library.db"), ModelPolicies.current, provider,
            defaultLanguage = Locale.getDefault().language)   // queries are in the phone's language unless a search says
    }
}
```

- **Closing:** `RagEngine.close()` closes the database but not the provider or its models; close the provider
  yourself (`provider.close()`). An engine that lives as long as the process needs neither.
- **One embedder of your own:** `RagEngine(context, dbFile, embedder)` still works, with that one model for
  everything.
- **Models and memory (SPEC §19):** a `ModelPolicy` decides which model a device uses and how many it may keep
  loaded: two on the large tier, one on the small. The provider follows it, unloading the least recently used model
  before loading another. To change the rules for the whole app, call `ModelPolicies.force(policy)` before creating
  the engine, e.g. `ModelPolicies.force(ForcedModelPolicy(maxLoadedModels = 1))` to load one model at a time even on
  a phone that could hold two; `ModelPolicies.reset()` restores the default. Measured on a Pixel 8a: loading
  `mxbai-embed-large` takes 1.4–2 s and about 320 MB, `nomic-embed-text` 0.7–1 s and about 140 MB; both together
  about 600 MB.
- **Languages:** each document's language is detected when indexed (or given: `index(file, language = "es")`).
  `search(…, languages = listOf("es"))` keeps those languages (code always matches); hits carry `hit.language`. A
  policy can name an expert model per language and a shared model for searches across languages
  (`ModelPolicy.expert`, `ModelPolicy.shared`); by default both are the tier's model, as before.
- **Two engines on the same file** (e.g. in different processes) wait up to 10 seconds for each
  other's writes instead of failing.

## 6. Index books in the background

Indexing takes minutes, and a long book can take tens of minutes: one book with embeddinggemma took over
13 minutes on a Pixel 8a. WorkManager stops ordinary work after 10 minutes, so run indexing as a foreground
job.

### The work: plain suspend functions

Write the work as suspend functions over `RagEngine` and files, with no Android types, and it runs in any
coroutine, in a test, or in a worker. The sample's `LibraryJobs.indexFiles`, shortened:

```kotlin
suspend fun indexFiles(engine: RagEngine, files: List<File>, step: (JobStep) -> Unit): String {
    var indexed = 0
    val failed = ArrayList<String>()
    files.forEachIndexed { i, file ->
        val label = "Indexing ${i + 1} of ${files.size}: ${file.name}"
        step(JobStep(label, 0, 0))
        try {
            val result = engine.index(file) { done, total -> step(JobStep(label, done.toLong(), total.toLong())) }
            if (result.skipped) {
                // Same file already indexed: finish its vectors if an earlier run was stopped.
                val book = engine.books().first { it.id == result.bookId }
                if (book.embedStatus != "complete") {
                    engine.embed(result.bookId) { done, total -> step(JobStep(label, done.toLong(), total.toLong())) }
                }
            } else indexed++
        } catch (e: RagException) {
            failed += "${file.name}: ${e.message}" // not a PDF/EPUB, no text layer, DRM...
        }
    }
    return "$indexed indexed, ${failed.size} failed" + failed.joinToString("") { "; $it" }
}
```

The engine and the files come in, and progress goes out through `step`. `LibraryJobs` also has
`embedLibrary` (embed the whole library with the chosen model) and `download` (a model, §4). Each is
resumable: run it again after a stop and it goes on where it was.

- **Input is a `File`.** Copy books picked with the system file picker (`ACTION_OPEN_DOCUMENT`) into
  app storage first, as the sample does.
- **Don't rely on file names.** A content provider's URI doesn't carry the file name, and its display
  name may have no extension. The library recognizes PDFs and EPUBs by content, and so should the
  app wherever it branches on the format. The sample:
  - names the copy from `OpenableColumns.DISPLAY_NAME`;
  - adds the extension `BookFormats.sniff(file)` reports;
  - also allows `application/octet-stream` in the picker, since a file without an extension has that
    type and would otherwise be greyed out.
- **Stopping:** cancelling the work stops it between chunks of 32 paragraphs; a later call resumes it. The
  book stays searchable by keywords, and its embedding status stays `partial` until a later `embed()`
  finishes it.
- **Re-adding a book:** a file with the same content is detected by its SHA-256 and not indexed again
  (`result.skipped`). Pass `reindex = true` to rebuild it.
- **Lower memory:** `index(file, embed = false)` stores only the structure, and keyword search works
  right away. Calling `embed(bookId)` later adds the vectors. This keeps reading a PDF and running the
  model from needing memory at the same time.
- **Failures:** `RagException` subclasses say what went wrong. A scanned PDF without text needs OCR,
  which is out of scope.

### The runner: a thin foreground worker

The sample runs its jobs from one `CoroutineWorker` (`JobWorker`). It takes a job by name, runs it in the
foreground (`setForeground`, type `dataSync`, a notification with the progress) and keeps only its one-line
result. Jobs run one after another in a single queue, so a download and the embedding that follows it
(Switching models, below) don't overlap.

Its manifest needs these permissions:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

and, inside `<application>`, WorkManager's foreground service with the type the worker asks for:

```xml
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```

- **Android 12 and later** refuse to start a foreground service from the background, which is where
  WorkManager may start or restart a job. The job then runs as ordinary work: if the system stops it after
  10 minutes, WorkManager runs it again, and since every job is resumable it goes on where it stopped.
- **The runner costs nothing.** Measured on a Pixel 8a with embeddinggemma: 476 ms per paragraph through
  the worker, and 517 ms per paragraph calling `RagEngine.index` directly on the same paragraphs.

### Switching models

After the user chooses another model (§4), `RagEngine.embedLibrary()` gives every book the new model's
vectors, in chunks of 32 paragraphs (`RagEngine.EMBED_CHUNK`):

- Searches keep using the old model's vectors until every book has the new ones, and never mix two models.
  `engine.searchModelFor()` says which model searches use now.
- A search waits at most one chunk: 7–16 s with embeddinggemma on the Pixel 8a.
- Cancelling stops it between chunks; calling it again later resumes.
- Afterwards, `engine.droppableModels()` lists the old models whose vectors can go, and
  `engine.dropModel(name)` removes them. It refuses a model a search may still use.

The sample queues `embed-library` after a download or an import (§11), so the switch runs on its own.

## 7. Search

```kotlin
val hits: List<Hit> = RagLibrary.engine(context).search(
    query = "what is the slot table",
    k = 5,                    // passages; up to 2 summary hits may be added
    subject = "android",      // optional: only books about this (§8)
    // mode = Mode.LEXICAL    // keywords only: no model needed
)
for (hit in hits) {
    hit.bookTitle                 // "Jetpack Compose internals"
    hit.chapter.title             // "3. The Compose runtime"
    hit.paragraph.text            // the passage
    hit.phrase.text               // the sentence in it that matches best
    hit.paragraph.pageStartLabel  // "59", "xii", or "loc 38" (EPUBs without page numbers)
    hit.matchType                 // EXACT_*, LEXICAL, VECTOR, HYBRID or SUMMARY
}
```

- **Timing:** search takes about 50 ms on the S25 once the model is loaded; the first search after
  launch takes about 600 ms, mostly loading the model.
- **Giving results to an LLM:** `Hit` is `@Serializable`, so `Json.encodeToString(hits)` produces the
  same JSON the desktop CLI prints.
- **Books embedded with another model** than the phone's are searched by keywords only, with a
  warning in logcat. §9 explains how one database can carry both tiers' vectors.
- **Several kinds side by side:** `searchByKind(query, kPerKind = 3)` returns the best hits of each kind
  ("book", "paper", "contract", "code"), in that order, kinds without hits left out. A search for
  "coroutines" then shows a book's passages and a project's functions in their own sections; the query
  is embedded once. `search(..., kind = "code")` searches one kind.

### Show a result without the file

`sectionText(hit)` returns the stored text of the hit's section with the paragraph's offsets in it, so an
app can show any hit (a document, a source file, a book whose file isn't on the phone) with no file at all:

```kotlin
val section: SectionText? = engine.sectionText(hit)   // null if the hit isn't in this index
section?.text                                         // the section, or 100,000 characters around the paragraph
section?.text?.substring(section.highlightStart, section.highlightEnd)  // the paragraph
section?.cutBefore; section?.cutAfter                 // text left out before / after a window
```

The sample's `TextViewerActivity` shows it with the paragraph highlighted and scrolled into view, in a
monospace font for code; PDF and EPUB books on the phone open in their pages instead (below).

### Open a result in its book

`HitLocator` finds a hit in the book file, so the app can open the book there:

```kotlin
val locator = HitLocator(context)

// PDF: the paragraph's lines on its page, as fractions of the page (0..1 from the top left).
// Render the page with android.graphics.pdf.PdfRenderer and draw the rectangles over it.
val rects: List<RectF> = locator.pdfHighlights(file, hit.paragraph.pageStart, hit.paragraph.text)

// EPUB: the XHTML document (path inside the zip) that holds the passage. Show it in a WebView
// that serves the zip's files, then highlight the passage with WebView.findAllAsync(...).
val document: String? = locator.epubDocument(file, hit.paragraph.text)
```

- **Matching:** both match letters and digits only, so hyphenation, ligatures and spacing
  differences between the stored text and the file don't break them.
- **Threads:** both read the file, so call them off the main thread.
- **Finding the file:** the database stores each book's SHA-256 (`BookRow.fileSha256`), not a path.
  The sample finds the file by hashing the books it keeps (`RagLibrary.fileFor`).
- **Full viewer:** `samples/android-app`'s `BookViewerActivity` is a complete one, in about 200
  lines:
  - **PDF:** the page rendered with the paragraph highlighted, and previous/next buttons.
  - **EPUB:** the chapter's own XHTML, with CSS and images served from the zip, scrolled to the
    passage and highlighted.

## 8. Subjects

`engine.subjects(bookId)` lists what a book is about, each subject with a weight (main 1.0,
tangential 0.5, broad 0.25). The `subject` filter keeps a search to matching books, by name
("compose" matches "Jetpack Compose") or by meaning ("software" matches the programming books).

- **EPUBs** bring their own subjects, stored when indexing: *The Art of War* has "War" and "Military
  art and science".
- **Subjects from a language model** need Ollama, so they're made on the desktop with `rag subjects`.
  For *Jetpack Compose internals* they are Jetpack Compose (main), Kotlin and Android (tangential),
  and UI Development (broad). They reach the phone inside a desktop-built database (§9).

## 9. Ship a database built on the desktop

Indexing on the phone is optional. A database built with the desktop CLI works on the phone as is,
and can carry vectors for both tiers and the model-made subjects:

```bash
rag index --db books.db --file book.pdf --embed-model mxbai-embed-large
```
```bash
rag embed --db books.db --book 1 --embed-model nomic-embed-text --onnx-dir models/nomic-embed-text-v1.5 --add
```
```bash
rag subjects --db books.db --book 1
```

1. `rag index --embed-model mxbai-embed-large` stores the book and embeds it with mxbai through Ollama (the
   large tier). Phones don't run `embeddinggemma`, the desktop default, yet (SPEC §19.4, Phase 12).
2. `rag embed … --add` adds nomic int8 vectors through ONNX (the small tier). On Apple silicon this
   step needs an arm64 JDK.
3. `rag subjects` adds the model-made subjects.

Copy `books.db` into `filesDir` before creating the engine, from your assets or a download. A file
from an older version of the library is upgraded automatically when opened. The full CLI is in the
[README](../README.md).

## 10. Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `Module was compiled with an incompatible version of Kotlin … expected version is 2.0/2.1` | The app's Kotlin is older than 2.2. Update Kotlin (or AGP 9, which brings 2.2). |
| `2 files found with path 'META-INF/services/…'` | Add `packaging.resources.merges += "META-INF/services/**"` (§3). |
| `UnsatisfiedLinkError` for `onnxruntime` or SQLite on an emulator | `abiFilters` lacks the emulator's ABI. Add `"x86_64"`. |
| `Dependency 'androidx.…' requires … compileSdk 36` | That comes from AndroidX, not this library. Use `compileSdk = 37`. |
| `Dependency 'com.squareup.okhttp3:okhttp-android:…' requires … compileSdk 37` | OkHttp 5 comes with Ktor's OkHttp engine (§3). Use `compileSdk = 37` (§1). |
| Search gives only `LEXICAL` hits | No model files (check the model's folder in `models/`, §4), or the books were embedded with another model (look for the warning in logcat). |
| Search gives only `LEXICAL` hits while switching models | Normal until every book has the new model's vectors; `searchModelFor()` says which model searches use now. See §6, Switching models. |
| `BookUnreadable` / `PdfUnreadable` / `NoTextLayer` | Not a PDF or EPUB, DRM-protected, needs a password, or a scan without text. |

## 11. The sample app

[`samples/android-app`](../samples/android-app) is a standalone build that uses the library only
through `rag:android:0.1.0`, as an app would. The steps below assume you're in the repository root.

1. Publish the library and build the sample:

   ```bash
   ./gradlew publishToMavenLocal
   ```
   ```bash
   ./gradlew -p samples/android-app :app:installRelease
   ```

2. Push a book (the model goes in `models/<repository name>/`, as in §4):

   ```bash
   adb push book.pdf /sdcard/Android/data/rag.sample/files/books/
   ```

3. Choose a search model. The first screen offers the recommended one, the others and keyword search, each
   with its size, its languages and its license; afterwards the screen shows the model in use and a button to
   choose again. Scripts drive the choice with `--es model
   offer|download:<stored name>|import:<stored name>:<folder on the device>|use:<stored name>|keywords|reset|drop`
   (`MainActivity.scriptModel`). Download a model the app may fetch (§4):

   ```bash
   adb shell "am start -S -n rag.sample/.MainActivity --es model 'download:snowflake-arctic-embed2@onnx-int8'"
   ```

   Or import one you got yourself: push its files to a folder, then point the app at it.

   ```bash
   adb push model_quantized.onnx model_quantized.onnx_data tokenizer.json /sdcard/Android/data/rag.sample/files/embeddinggemma/
   ```
   ```bash
   adb shell "am start -S -n rag.sample/.MainActivity --es model 'import:embeddinggemma:/sdcard/Android/data/rag.sample/files/embeddinggemma'"
   ```

4. Index the books folder, then search. Indexing and downloads run in the job queue (`JobWorker`) with a
   notification; the progress shows on screen and in logcat with the tag `RagJob`. Search results also go to
   logcat, with the tag `RagSample`:

   ```bash
   adb shell am start -S -n rag.sample/.MainActivity --ez indexFolder true
   ```
   ```bash
   adb shell "am start -S -n rag.sample/.MainActivity --es query 'what is the slot table' --es subject android"
   ```

You can do the same from the screen:
- **Add a book** opens the system file picker.
- **Index the books folder** indexes what you pushed.
- **Search** runs a query with an optional subject.
- **Choose another search model** shows the offer again; a new model is embedded in the background (§6).
- **Tapping a result** opens the book there: a PDF at its page with the paragraph highlighted, an
  EPUB at the passage.

Add `--ei openResult 0` to the search command to open the first result directly.

### How the sample is built

The screens sit behind three interfaces: `MainUi` (it renders a `MainState` and reports the user's actions as
events), `TextViewerUi` and `BookViewerUi`. Each has an Android-views and a Compose implementation (`MainViews` /
`MainCompose`, `TextViewerViews` / `TextViewerCompose`, `BookViewerViews` / `BookViewerCompose`); `--es ui
views|compose` on any start picks one, and the choice is kept (`UiChoice`), so the viewers opened later use the
same one.

The main screen's logic is `MainModel`: plain Kotlin, events in, a `StateFlow<MainState>` out; everything
Android-bound goes through `MainPorts`, which `MainActivity` implements. The jobs are plain suspend functions in
`LibraryJobs`, run by name through `JobWorker` (WorkManager). The engine is leased: `RagLibrary.withEngine` hands
it out, and a model change retires it, so it closes only when the last search or job is done (SPEC.md §23).

To run its tests, publish the library first, then run the unit tests and the device tests:

```bash
./gradlew publishToMavenLocal
```
```bash
./gradlew -p samples/android-app :app:testDebugUnitTest
```
```bash
./gradlew -p samples/android-app :app:connectedDebugAndroidTest   # a phone attached
```
